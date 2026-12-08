# 青理校园助手（QutCampusAssistant）系统架构与安全设计文档

> 本文档基于 `audit-refactor` 审计重构后的代码实现编写，系统梳理应用分层拓扑、纯 Kotlin 领域层（`domain/`）、HTTPS-Only 教务/SSO 认证与会话隔离、Room/Keystore 持久化、系统日历同步以及高度自适应多实例桌面小组件管线。

---

## 1. 整体分层架构

应用采用 **单 Activity Compose + ViewModel + Repository + 纯 Kotlin Domain 层** 架构。所有核心历法、周次、成绩、课表冲突、考试时间与小组件排布算法均已下沉至零 Android 依赖的 `domain/` 包，实现 100% JVM 可测性与跨 UI/Widget/Calendar 的单一事实源（Single Source of Truth）。

```mermaid
flowchart TD
    subgraph UI["UI Layer (Jetpack Compose · Material 3 · AMOLED)"]
        MA["MainActivity\n(动态 Edge-to-Edge · 登出清理 ViewModelStore)"]
        MN["MainNavigation (5-Tab 导航 + 日历页切换)"]
        SCREENS["Screens: Login / Schedule / Exams / Grades / Academic / Profile / Calendar"]
        COMP["ui/components (StateViews · ErrorMessage · CampusPickerDialog)"]
        VMS["ViewModels (SavedStateHandle + 单次 Snackbar 事件)\nScheduleViewModel · GradesViewModel · ExamsViewModel"]
    end

    subgraph DOMAIN["Pure-Kotlin Domain Layer (零 Android 依赖 · 49 JVM Tests)"]
        TC["TermCalendar\n(周一对齐 · 春季 xnm-1 · 假期 rawWeek ≤ 0)"]
        WP["WeekParser\n(全角/单双周/第N周解析 · 畸形输入不伪造第1周)"]
        GC["GradeCalculator\n(数值优先防 0.00 误判 · 精确 F · 同名多学期区分)"]
        SGB["ScheduleGridBuilder\n(真实区间重叠冲突 · 非本周不误报冲突)"]
        ETP["ExamTimeParser\n(Asia/Shanghai 弹性日期时间解析与排序)"]
        WLC["WidgetLayoutCalculator\n(纯 dp 档位判定 · 精确槽位分配使第 3 行可达)"]
    end

    subgraph SYS["Android 系统集成"]
        WIDGET["ScheduleWidgetProvider\n(goAsync + 8s 超时 · 按 widgetId 隔离偏移 · 跨零点自动归零)"]
        CAL["CalendarSyncManager\n(Mutex 串行 · CALLER_IS_SYNCADAPTER 物理删除 · 共享 Prefs)"]
    end

    subgraph DATA["Data & Security Layer"]
        REPO["ScheduleRepository\n(sessionGeneration 防登出回写 · sessionEpoch 自动续签)"]
        ZF["ZhengFangClient\n(HTTPS+域名白名单跳转 · 可取消 Call · 4MB 有界读取 · 可清空 CookieJar)"]
        ZFP["ZhengFangParser\n(JsonNull 安全解析 · 通用毕业学分节点 · (?<!未)通过)"]
        DB[("AppDatabase (Room v2)\ncourses · exams · grades")]
        PREFS[("AppPreferences\n(同步锁密码迁移 · 校区规范化 · 按 widgetId 存储偏移)")]
        CIPHER["CredentialCipher\n(AndroidKeyStore AES-256-GCM · 同步重试与损坏自愈)"]
    end

    MA --> MN --> SCREENS
    SCREENS --> VMS & COMP
    VMS --> REPO & DOMAIN
    SCREENS --> DOMAIN
    SCREENS --> CAL
    CAL --> TC & PREFS
    WIDGET --> WLC & TC & DB & PREFS
    REPO --> ZF & ZFP & DB & PREFS & TC
    ZF --> ZFP
    PREFS --> CIPHER
```

---

## 2. 加固后的教务直连 / SSO 登录与会话隔离时序

`network_security_config.xml` 已全面移除 `*.qut.edu.cn` 明文 HTTP 例外（全局 HTTPS + 仅信任系统根证书）。每次登录与重定向跳转均强制校验 `isAllowedQutHttpsUrl`（HTTPS + `qut.edu.cn` 白名单），并剥离 `Referer` 查询参数防止 SSO Ticket 泄露。

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant UI as LoginScreen / ProfileScreen
    participant Repo as ScheduleRepository
    participant ZF as ZhengFangClient (OkHttp + ClearableCookieJar)
    participant SSO as https://sso.qut.edu.cn
    participant JW as https://jxgl.qut.edu.cn/jwglxt
    participant DB as Room + AppPreferences

    User->>UI: 输入学号与密码 (SSO / 教务直连)
    UI->>Repo: loginAndSyncAll() [持 loginMutex]
    Repo->>ZF: clearCookies() 清空旧会话 Cookie

    alt 统一身份认证 (SSO)
        ZF->>JW: GET /sso/ktiotlogin (followRedirects=false)
        loop 每跳重定向 (≤8 跳)
            Note over ZF: 强制校验 HTTPS + qut.edu.cn 白名单<br/>剥离 Referer 中的 query/fragment
            ZF->>SSO: GET nextUrl
        end
        Note over ZF: 在检查 publicKey 之前先校验 loginPageUrl 必须为 HTTPS + 白名单<br/>提供公钥时使用 RSA/ECB/PKCS1Padding 加密，失败即中止
        ZF->>SSO: POST username, encryptedPassword, pid
        SSO-->>ZF: 302 重定向回教务（逐跳白名单校验）
    else 教务直连
        ZF->>JW: GET login_slogin.html (csrftoken) + login_getPublicKey.html
        Note over ZF: RSA/ECB/PKCS1Padding 加密密码（绝不降级明文）
        ZF->>JW: POST login_slogin.html
    end

    ZF->>JW: GET /xtgl/index_initMenu.html
    Note over ZF: 严格校验返回 HTTP 200 且未重定向回登录页，才判定登录成功!
    ZF-->>Repo: Result.success(User)
    Repo->>Repo: 递增 sessionEpoch，记录当前 sessionGeneration
    Repo->>DB: CredentialCipher AES-256-GCM 加密写入凭据 + 同步课表/考试/成绩/学业
    Note over Repo: 若并发发生退出登录，sessionGeneration 变更将拦截旧协程回写 Room/Prefs

    opt 退出登录
        UI->>Repo: clearAllLocalData() → 递增 sessionGeneration + clearCookies() + 清空 Room/Prefs
        UI->>UI: MainActivity 清理 ViewModelStore + 广播刷新桌面小组件
    end
```

---

## 3. 学期历法与系统日历同步管线

`TermCalendar` 统一托管所有周次与学期代码计算，消除了此前跨 4 处实现不一致、非周一开学偏移及春季学期 `xnm` 少减 1 年的问题：

- **周一对齐**：`week1Monday = termStartDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))`
- **正方学年/学期推导**：秋季（8–12 月）→ `xnm = year, xqm = 3`；春季（1–7 月）→ `xnm = year - 1, xqm = 12`
- **假期识别**：`rawWeekNumber(date) <= 0` 标识未开学/假期中，小组件不误渲染第 1 周课程。

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant CS as CalendarScreen
    participant CSM as CalendarSyncManager (Mutex)
    participant TC as TermCalendar
    participant CP as Android CalendarProvider

    User->>CS: 点击「同步」或「清空」（均先校验 READ/WRITE_CALENDAR 权限）
    alt 同步课表
        CS->>CSM: syncCoursesToCalendar(courses, reminderMinutes, campus, termStartDate = prefs.termStartDate)
        CSM->>CP: getOrCreateCalendarId()（校区切换时同步更新 CALENDAR_DISPLAY_NAME）
        CSM->>TC: 按周次与星期展开精确起止时间戳 (Asia/Shanghai)
        CSM->>CP: DELETE Events (携带 CALLER_IS_SYNCADAPTER=true 物理删除，无墓碑残留)
        CSM->>CP: 写入全学期课程事件与提醒 (支持 reminderMinutes == 0 关闭提醒)
        CSM-->>CS: Result<Int>
    else 清空课表
        CS->>CSM: clearCalendar()
        CSM->>CP: findCalendarId() 只读查找（不存在时不误建新日历）
        CSM->>CP: DELETE Events (CALLER_IS_SYNCADAPTER=true)
        CSM-->>CS: Boolean（UI 真实反馈成功或失败）
    end
```

---

## 4. 高度自适应多实例桌面小组件管线

```mermaid
flowchart TD
    TRIG["刷新触发源\n• 系统 30 分钟定时 / 重启\n• onAppWidgetOptionsChanged 拖拽缩放\n• 昨日/今日/明日按钮 (携带 EXTRA_APPWIDGET_ID)\n• 登出 / 课表同步 / 切换校区 / 修改学期"]
    TRIG --> ASYNC["goAsync() + QutApplication.applicationScope (IO)\n+ withTimeout(8_000) + finally { pendingResult?.finish() }"]
    ASYNC --> OFFSET["按 appWidgetId 读取 offset 与 offsetDate\n若日期跨零点则自动归零 offset = 0"]
    OFFSET --> CALC["WidgetLayoutCalculator\n• 优先 OPTION_APPWIDGET_MIN/MAX_HEIGHT (dp)\n• 仅在选项 ≤ 0 时将 declaredMinHeightPx / density 转为 dp\n• 槽位分配：courses.size ≤ visibleRows 全部展示 (第 3 行可达)\n  仅超额且 visibleRows ≥ 2 时让出最后一行显示「还有 N 门课」"]
    CALC --> WEEK{"TermCalendar.rawWeekNumber(targetDate)"}
    WEEK -->|"≤ 0 (假期/未开学)"| EMPTY["展示空态插画与提示，不显示第 1 周假课"]
    WEEK -->|"≥ 1"| QUERY["Room 查询当天非实践且本周生效课程"]
    QUERY -->|"异常"| ERR["展示「课表读取失败，点击刷新」"]
    QUERY -->|"有课"| BIND["bindCourseRows() 绑定 layout_course1..3 与 tv_course_more"]
    QUERY -->|"无课"| EMPTY
    EMPTY & ERR & BIND --> PUSH["appWidgetManager.updateAppWidget(appWidgetId, views)"]
```

---

## 5. 安全加固与工程质量清单（`audit-refactor`）

| 维度 | 加固与重构内容 | 源码位置 |
| :--- | :--- | :--- |
| **网络安全** | 全局禁用明文 HTTP、仅信任系统 CA；重定向全链路校验 HTTPS + `*.qut.edu.cn`；剥离 `Referer` 查询串；4 MB 有界读取 | `network_security_config.xml`, `ZhengFangClient.kt` |
| **密钥与备份** | `CredentialCipher` 消除 `by lazy` 永久失败锁死、同步加锁与损坏密钥自愈；`data_extraction_rules.xml` 补充排除 `root`/`external`；移除 3 个未用权限 | `CredentialCipher.kt`, `data_extraction_rules.xml`, `AndroidManifest.xml` |
| **防死锁与协程安全** | 修复 `GradesViewModel`/`ExamsViewModel` `syncInProgress` 自锁死锁；OkHttp `executeCancellable()` 响应取消；全仓重抛 `CancellationException`；移除 `-Xno-*-assertions` | `GradesViewModel.kt`, `ExamsViewModel.kt`, `ZhengFangClient.kt`, `app/build.gradle.kts` |
| **解析健壮性** | 抽取 `ZhengFangParser` 全面防御 Gson `JsonNull`/空串；移除硬编码 `"智能建造"`；修复 `"0.00"` 误判及格、同名多学期课程误折叠、非重叠课程误报冲突 | `ZhengFangParser.kt`, `GradeCalculator.kt`, `ScheduleGridBuilder.kt`, `WeekParser.kt` |
| **自动化测试与 CI** | 从 0 建成 **9 套共 49 项 JVM 单元测试**（含死锁回归与 `MockWebServer`），CI 串联 `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug` | `app/src/test/java/cn/edu/qut/campus/`, `.github/workflows/ci.yml` |
