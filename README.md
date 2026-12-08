<div align="center">

# 青理校园助手（QUT Campus Assistant）

**专为青岛理工大学学生定制的现代化校园综合服务 App**

原生教务直连 · 双视图智能课表 · 系统日历同步 · 极简透明桌面小组件 · AMOLED 纯黑深色模式

[![Android CI](https://github.com/wq050510-svg/QutCampusAssistant/actions/workflows/ci.yml/badge.svg)](https://github.com/wq050510-svg/QutCampusAssistant/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/wq050510-svg/QutCampusAssistant?style=flat-square&color=1565C0)](https://github.com/wq050510-svg/QutCampusAssistant/releases/latest)
[![Platform](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![License: MIT](https://img.shields.io/badge/License-MIT-green?style=flat-square)](LICENSE)

[下载最新 APK](https://github.com/wq050510-svg/QutCampusAssistant/releases/latest) · [系统架构文档](ARCHITECTURE.md) · [v1.4.0 更新日志](docs/releases/RELEASE_NOTES_v1.4.0.md) · [真机手测清单](docs/MANUAL_TEST_CHECKLIST.md) · [反馈问题](https://github.com/wq050510-svg/QutCampusAssistant/issues)

</div>

---

## 📦 快速下载与安装

当前最新版本：**v1.4.0**（`versionCode 7`，R8 代码与资源裁剪后安装包仅 **1.40 MB**）。

1. 前往 [**GitHub Releases**](https://github.com/wq050510-svg/QutCampusAssistant/releases/latest) 下载 `QutCampusAssistant-v1.4.0.apk` 并安装。
2. 历史版本发布说明详见 [`docs/releases/`](docs/releases/)。
3. 安装后如需添加桌面小组件：长按桌面（或双指捏合）→ **小部件 / 微件** → 找到 **青理校园助手** → 添加 **今日课表（极简透明）**。

---

## ✨ 项目特色与核心功能清单

### 1. 教务极速直连（纯原生，无需跳转网页）
- **原生 RSA/ECB/PKCS1Padding 密码加密**：直接调用教务公钥接口加密后登录；拿不到公钥或加密失败时**会中止登录并提示**，绝不降级为明文提交。
- **全链路 HTTPS-Only 与重定向白名单**：全局禁用明文 HTTP、仅信任系统根证书；SSO 与教务直连每跳重定向均强制校验 `https` 与 `*.qut.edu.cn` 白名单，登录前严格验证跳转目标与菜单页 200 响应。
- **密码本地加密存储与会话隔离**：学号 / 密码经 Android Keystore 的 AES-256-GCM 密钥加密落盘（具备并发锁与密钥异常自愈）；登出立即清空内存 CookieJar、销毁 ViewModel 会话状态并阻断在途旧协程回写，同步刷新桌面小组件。
- **离线秒开机制**：同步后数据由 Jetpack Room 本地持久化，无网状态可查看课表、成绩与考试安排。

### 2. 双视图智能课表
- **周课表网格视图**：支持 1~20 周横向切周，进入页面自动定位当前周；
- **按周次精确匹配**：非本周课程弱化显示，单双周、多段周次的课程按各自周次判定；
- **多小节连上合并**：1-2 节、3-4 节、5-6 节、9-10 节自动合并为大卡片展示；
- **实践 / 短学期课程独立分区**：不再被过滤掉，单独展示课程名、周次与教师；
- **同课同色柔和莫兰迪**：按课程名称哈希分配护眼莫兰迪色系，并按底色亮度自动选择文字颜色；
- 点击卡片弹出 BottomSheet，详细显示教室、教师、学分、周次范围及重修标识；
- **每日时间轴视图**：聚焦当天课程，展示精确上课起止时间；
- **学期与开学日期自定义**：在「我的」页面支持配置开学日期与学年学期（自动周一对齐，正确推导春季 `xnm - 1` 与假期状态），课表、日历同步与桌面小组件共享同一份 `TermCalendar`。

### 3. 手机系统日历智能联动（带闹钟提醒）
- **独立日历账户隔离**：在系统日历中注册独立的 `青岛理工大学课表` 账户，一键同步或一键清空，不污染个人日程；
- **精准映射校区作息**：适配嘉陵江东路 / 抚顺路双校区作息，将全学期各周课程展开为精确到分钟的公历事件；
- **统一的提前提醒设置**：提醒时长在「我的」与「日历」两处共用同一份设置（10 / 15 / 20 / 30 分钟）。

### 4. 桌面小组件（极简透明样式）
- **昨日 / 今日 / 明日多实例独立切换**：按 `appWidgetId` 独立持久化偏移量与日期戳，多小组件互不干扰，跨零点自动归零回「今日」；
- **精准高度自适应排版**：纯 `dp` 档位计算（消除 `px/dp` 混用），完整支持 1~3 行展示且超额时优雅合并「还有 N 门课」，无课或假期采用纯文字居中极简提示；
- **真实错误反馈**：数据读取失败时明确提示「课表读取失败，点击刷新」，绝不误报「今天没有课」。

### 5. 考试安排与座位号直通车
- 抓取期末 / 补考安排，展示科目、起止时间、考场地点与**座位号**；
- **按考试时间排序**，未结束的最近一场置顶，页面内可直接下拉刷新。

### 6. 历年成绩单与学业画像
- 成绩栏目展示历年考试成绩（重修后成绩自动替换更新）；
- 学业画像呈现学院官方审定的平均学分绩点（GPA）、修读总学分、模块达成与未通过课程预警；
- **只展示教务真实返回的数据**：字段缺失时显示 `—` 与刷新提示，绝不用编造默认值填充。

### 7. 深色模式（AMOLED 纯黑优化）
- 深度适配系统深色主题，深色采用纯黑背景，护眼且省电；
- 界面颜色统一走 Material 3 语义色，无深色下刺眼的硬编码浅色块。

---

## 🏗️ 工程目录结构

```text
QutCampusAssistant/
├── app/
│   ├── src/main/
│   │   ├── AndroidManifest.xml              # 权限、组件与备份规则（allowBackup=false）
│   │   ├── java/cn/edu/qut/campus/
│   │   │   ├── QutApplication.kt            # 全局 Application（数据库/偏好/仓库单例 + 启动预热）
│   │   │   ├── domain/                      # 纯 Kotlin 领域层（TermCalendar / WeekParser / GradeCalculator / ScheduleGridBuilder / ExamTimeParser / WidgetLayoutCalculator）
│   │   │   ├── data/
│   │   │   │   ├── error/                   # 统一错误类型化建模 (AppError)
│   │   │   │   ├── model/                   # 数据实体 (Course, Exam, Grade, User, CampusPeriod, AcademicProgress)
│   │   │   │   ├── network/                 # HTTPS-Only 教务客户端 (ZhengFangClient) 与 JsonNull 安全解析器 (ZhengFangParser)
│   │   │   │   ├── local/                   # Room (AppDatabase/DAO) + 偏好 (AppPreferences) + 凭据加密 (CredentialCipher)
│   │   │   │   └── repository/              # 数据仓库层 (ScheduleRepository，含 sessionGeneration / sessionEpoch)
│   │   │   ├── service/                     # 系统日历写入服务 (CalendarSyncManager，SyncAdapter 物理删除)
│   │   │   ├── widget/                      # 多实例高度自适应桌面小组件 (ScheduleWidgetProvider)
│   │   │   └── ui/
│   │   │       ├── components/              # 公共组件 (StateViews 三态、ErrorMessage、CampusPickerDialog)
│   │   │       ├── theme/                   # Material 3 主题、莫兰迪配色与 AMOLED 深色模式
│   │   │       ├── viewmodel/               # 页面状态持有者 (Schedule/Grades/Exams ViewModel + SavedStateHandle)
│   │   │       ├── screens/                 # 登录、课表、日历、考试、成绩、学业、我的（含学期配置）
│   │   │       └── MainActivity.kt          # 入口 Activity（动态 Edge-to-Edge 与登出清理）
│   │   └── res/                             # 自适应图标、小组件布局、主题、中英文字符串资源
│   ├── src/test/                            # 9 套 49 项 JVM 单元测试（领域算法、解析器、ViewModel 回归、MockWebServer）
│   ├── build.gradle.kts                     # App 模块构建脚本（R8 混淆/资源压缩/签名配置）
│   └── proguard-rules.pro                   # R8 keep 规则（Gson/Room/AppWidget）
├── ARCHITECTURE.md                          # 系统架构图、Mermaid 时序图与安全设计清单
├── docs/
│   ├── MANUAL_TEST_CHECKLIST.md             # 小组件 / 系统日历联动的真机手测清单
│   └── releases/                            # 各版本发布日志
├── gradle/libs.versions.toml                # 统一依赖版本库
├── keystore.properties                      # 正式签名凭据（可选，已在 .gitignore 中忽略）
├── LICENSE                                  # MIT 开源协议
├── build.gradle.kts / settings.gradle.kts
└── gradle.properties                        # Gradle 性能与构建配置
```

---

## 🛠️ 构建与开发

### 1. 命令行构建（推荐）

环境要求：JDK 17+、Android SDK Platform 35（`minSdk = 26`，`targetSdk = 35`）。

```powershell
# 运行 49 项 JVM 单元测试 + Android Lint
.\gradlew :app:testDebugUnitTest :app:lintDebug

# Debug 包（包名带 .debug 后缀，可与正式包共存）
.\gradlew :app:assembleDebug

# Release 包（开启 R8 混淆与资源压缩，产物在 app\build\outputs\apk\release\）
.\gradlew :app:assembleRelease
```

未提供 `keystore.properties` 时，release 会回退使用本机 debug 密钥签名——这是为了让已经安装 v1.2.0 的老用户能**直接覆盖安装**。
若要使用正式密钥，在工程根目录新建 `keystore.properties`（该文件已被 `.gitignore` 忽略）：

```properties
storeFile=D:\\keys\\qut-release.jks
storePassword=你的store密码
keyAlias=qut-release
keyPassword=你的key密码
```

生成正式密钥（**务必离线备份，丢失后无法再覆盖更新已发布的包**）：

```powershell
& "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -v -keystore qut-release.jks `
  -alias qut-release -keyalg RSA -keysize 4096 -validity 10000 -storetype PKCS12 `
  -dname "CN=QutCampusAssistant, O=QUT Campus, L=Qingdao, ST=Shandong, C=CN"
```

### 2. Android Studio

1. 用 Android Studio 打开本目录；
2. 手机开启「USB 调试」并连接；
3. 点击 **Run** 即可安装（`debug` 变体包名为 `cn.edu.qut.campus.debug`，与正式包互不影响）。

---

## ⚠️ 免责声明

- 本应用为**非官方**第三方工具，仅用于个人便捷查询课表、成绩与考试信息；所有数据均实时来自学校教务系统，最终请以官方教务系统为准。
- 账号密码仅用于本机直连学校系统，经 Android Keystore 加密存储，绝不上传至任何第三方服务器；退出登录即清除本地全部缓存与凭据。

---

## 📄 开源协议

本项目基于 [MIT License](LICENSE) 开源。
