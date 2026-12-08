# v1.4.0 — 全链路安全加固、领域层重构、死锁与小组件修复

## 🔒 安全与会话加固
- **全链路 HTTPS-Only 与重定向升级**：移除 `network_security_config.xml` 中 `*.qut.edu.cn` 明文 HTTP 例外（全局禁止明文、仅信任系统根证书）；针对学校教务反向代理下发的默认 80 端口 `http://jxgl.qut.edu.cn/...` 回调，在客户端自动原地升级为 `https://`，并在登录与重定向全链路强制校验 `*.qut.edu.cn` 白名单与主页 HTTP 200 状态，剥离 `Referer` 查询参数。
- **彻底会话隔离**：退出登录及新登录前清空内存 `SimpleCookieJar`；新增 `sessionGeneration` 防止登出后在途协程回写旧用户数据；登出时清理 `MainActivity` `ViewModelStore` 并同步刷新桌面小组件。
- **Keystore 加密自愈**：重构 `CredentialCipher` 消除 `by lazy` 瞬时失败永久锁死，支持同步锁重试与损坏密钥自动重建；密码迁移全程加锁并确保清除旧明文键；补全 Android 12+ `data_extraction_rules.xml` 排除规则，移除 3 个未用权限与未用 JitPack 仓库源。

## 🐛 核心功能与边界修复
- **修复成绩 / 考试页自动同步自锁死锁**：重构 `GradesViewModel` / `ExamsViewModel` 状态门控与异步查库空态判断，分离单次 Snackbar 错误事件。
- **统一学期历法与自定义配置**：抽取纯 Kotlin `TermCalendar` 修复春季学期学年 `xnm` 偏移一年（`year - 1`）、非周一开学日期错位与假期伪装第 1 周问题；在「我的」页面新增**学期与开学日期**配置弹窗，课表、日历同步与小组件全面联动。
- **桌面小组件全面修复与极简优化**：抽取 `WidgetLayoutCalculator` 修复 `AppWidgetProviderInfo.minHeight`（像素）与 `dp` 混用及第 3 行不可达问题；按 `appWidgetId` 独立持久化昨日/今日/明日偏移并跨零点自动归零；补齐缩放 `goAsync()` 与 8s 超时保护；**移除空态中间图标**，改为纯文字居中极简展示。
- **教务解析与成绩/课表算法加固**：抽取 `ZhengFangParser`、`WeekParser`、`GradeCalculator`、`ScheduleGridBuilder`、`ExamTimeParser`，全面防御 Gson `JsonNull` 与空串崩溃，移除硬编码专业名，修复 `"0.00"` 误判及格、同名多学期课程误折叠、非重叠课程误报冲突；加固系统日历同步（权限校验、只读查找、SyncAdapter 物理删除防墓碑、`Mutex` 串行）。

## 🧪 工程架构与自动化测试
- 建成 **9 套共 50 项 JVM 单元测试**（涵盖领域算法、死锁回归、`MockWebServer` 网络测试与重定向升级测试），全部接入 GitHub Actions CI（`:app:testDebugUnitTest :app:lintDebug :app:assembleDebug`），Android Lint **0 错误**。
- 新增完整系统架构与 Mermaid 时序文档 [ARCHITECTURE.md](../../ARCHITECTURE.md)。
