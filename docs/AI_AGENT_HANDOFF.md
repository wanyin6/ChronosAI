# Chronos AI 项目交接手册

本文供首次接手此仓库的 Agent、维护者和体验审查者使用。以 v1.6.0 正式版源码及已检查的仓库记录为基线。每次开工先核实实际 branch、HEAD、status、远端和版本。本文件公开随源码发布。**不要新建仓库根 AGENTS.md。**本机的 CHRONOS-PLAN.md 用于追踪敏感性较高的本机状态和当前工作。

## 项目目标

Chronos AI 是 Android 优先的个人 AI 学校。用户用自然对话说明想学会什么，软件结合现实课表、普通待办、截止日期、优先级、每日可用容量和真实学习表现，安排每天可执行的定量学习任务。课堂通过分步讲解、主动回忆、迁移作答、评分、错因补救、复习来帮助真正掌握。用户每天任何时间做完当天内容即可。普通待办和课表必须保留。

学习目标可以是学生的四级考试、编程、专业能力、求职面试或个人兴趣。软件帮助学习但不保证考试分数。学习附件在本机工作区保存，只向模型发送当前课程实际需要的有限脱敏摘录。不用填一堆固定时长，也不要要求权威材料作为创建目标的先决条件。系统可在用户开启联网搜索后自行调查来源并诚实报告证据。

## 本轮接手位置

正式基线为 v1.6.0。以下变更在本地开发版，具体结果见文末。不要自动发邮件。用户已用实际接口遇到连接重置，界面首要任务是让人打开就知道学什么、怎样继续、怎样退出错误计划。

1. 整体删除由 LearningSchoolScreen 顶栏发起，LearningSchoolViewModel → LearningSchoolEngine → LearningDao.removeGoal。弹窗明确不可撤销。事务返回材料列表，级联删除目标记录后由应用清理工作区副本。文件系统和 SQLite 不共享事务，清理失败需检查残留。个人原文件、备份和普通待办不随目标删除。
2. 单次移除只处理未开课、没有已完成量的新课。cancelNewItem 直接按状态更新，CANCELLED 留在数据库，不参与当天负荷。进行中、已完成和复习不可移除。恢复入口在当前目标的已移除安排，已掌握单元不重新排课。恢复依赖 rebalanceSchedule 快照校验，重排不许覆盖答题进度。
3. 云端通过 LearningModelGateway → AiOrchestrator → CloudResponseReader 请求。OpenAiClientFactory 禁用连接失败自动回放。连接重置、EOF、读取超时提示手动重试，未完成的结构化结果不得执行工具或评分。明确的 HTTP 错误及参数不支持另有重试策略。不要声称已确认服务商是否扣费。兼容开关保存在 AppPreferences，对共用这条调用链的课堂和聊天生效，使用 HTTP/1.1、无空闲连接池、不要求流式。开关不触发新请求。真实服务器故障仍需在用户环境复现，记录阶段、网络类型、状态码和服务商请求编号即可，不记录原始请求和凭据。
4. 学习页和七日计划已调整。空白目标样例只预填，学习首页突出下一课。后续体验审查重点是小屏、输入法、切换目标、字号放大和配置失败恢复。以下产品目标是验收方向，具体实现以代码与验证记录为准。

## 产品流程及页面目标

### 首次打开

- 直接说清楚 Chronos 帮用户从目标持续学到会，主按钮是“告诉学校你想学什么”。
- 例子可以预填自然语言，不得在用户确认前创建目标。
- 目标创建是聊天式对话，不是表单。只追问实际计划所需但还不知道的信息。利用既有课表和事项计算容量，推断的信息应标明并请用户确认。
- 确认学习计划之前显示每日任务量、预计负荷、已有课程和待办的影响、期限来源及风险，可调整也可取消。不能排进具体几点。
- 首屏不让用户先读教程、检查底部权限按钮或配置一堆模型字段。未配置模型时给短解释和分步入口并保留原输入。
- 用户确认后直接进入第一课。

### 学习首页

将首页重新设计为学校与今天学习为中心。突出当前目标、最近进展、下一堂课、复习到期、每日总量、易处理漏课及学习风险。解释本日容量和任务为什么这么排。普通跑腿事项仍可见但不能盖过主任务。无需为了有趣而显示假数据或复杂图表。

### 课堂

短小分步，使用讲解、例子、概念图、练习排序、主动回忆与新情境迁移。评分标准独立、可靠，低考官置信度时保留答案不惩罚用户。用户失败后依错因安排有针对性的再讲和新练习，换个例子和一个简短复测。过关后安排间隔复习。完成、补记、部分完成、今天没做和漏勾要可区分。

### UI 验收

大改现有布局和导航允许。清楚主次、按钮可单手触达，避免宽度过小、长屏幕最底按钮被推走、键盘遮挡。检查 320dp、屏幕放大/大字体、亮/暗色、安全区、横竖屏和进程恢复。 Compose/Robolectric tests 不能代替在真实手机上的实际阅读、手势和相机操作。没有设备时如实记录。

## 可信与隐私原则

- 用户知道当前模型/服务商、是否联网、请求发到哪里、等待或失败阶段。对费用有风险时不暗中重发。
- API Key 用 Android Keystore 加密，不能出现在日志、普通明文备份、文档、样例和源码中。服务配置不应让用户管理多把模型密钥。
- 文件原件留在本地 noBackupFilesDir workspace，不追加完整附件到聊天。一次请求的 context 最多六段、总计不超过 5500 字相关摘录。私人文件名/本机路径不得无故发出。
- 搜索关闭时禁止发起公开网页检索。搜索摘要不是核验。必须分开说明站点线索、正文引用、发表日期、多来源独立性、冲突与过期。官方考试时间没有可靠原文，不可捏造。
- 取消不等于网络失败。登录被拒、服务限额、计费不足和中间 reset 分开说明。不确定时保留用户作答、草稿和计划。
- 只有结构化回忆和迁移题过关才更新整个知识单元。lesson open 解释不等于掌握。跨目标重排不覆盖完成项、review、评分、半完成或正在做的课堂。
- Database migration 与用户备份向前兼容。备份是未加密 JSON，不能包含 API 凭据、教务 Cookie 或原始附件。

## 仓库与主要代码

仓库 [wanyin6/ChronosAI](https://github.com/wanyin6/ChronosAI)。以 git rev-parse --show-toplevel 确认项目根目录。下表 Kotlin 路径相对 app/src/main/java/com/chronos/ai/。

| 路径 | 职责 |
| --- | --- |
| app/src/main/java/com/chronos/ai/ui/navigation/ChronosNavHost.kt | 首页、路由和底栏 |
| ui/school/LearningSchoolScreen.kt | 课程、目标、学习视图 |
| ui/school/LearningSchoolViewModel.kt | 学校页面持久 UI state 和操作 |
| school/LearningSchoolEngine.kt | 学习目标/课堂/测评流程 |
| school/CrossGoalLearningScheduler.kt | 多目标共享排程 |
| school/AdaptiveLearningPlanner.kt | 课程量化、日可用容量 |
| school/LearningReviewSchedule.kt | FSRS-6 |
| school/LearningQualityGate.kt、LearningRemediation.kt | 课堂检查和错因补救 |
| school/LearningEvidenceReview.kt、LearningResearchService.kt、LearningRetrieval.kt | 检索证据、搜索和引用 |
| ai/AiOrchestrator.kt | 模型调用、Tool loop、网络重试 |
| ai/CloudResponseReader.kt | 常规 JSON / SSE、取消和异常 |
| ai/local/ 与 app/src/main/cpp/ | Android 本地推理和 llama.cpp JNI |
| data/local/ChronosDatabase.kt | Room 版本 7 和升级迁移 |
| data/local/datastore/AppPreferences.kt | API 配置、Keystore 和用户选项 |
| data/local/backup/ | JSON 备份及导入校验 |
| ui/today/ 与 data/repository/ | 普通任务和课程表 |
| system/worker/、system/alarm/ | 后台工作和提醒 |
| desktop/ | Windows 单节课、私网配对和跨语言 fixture |
| docs/guide.md、docs/ai-school-design.md | 用户指南与数据设计 |

API 兼容 OpenAI 供应方仍只用一台已选定模型，不要求用户同时设置多个 model key。教师、规划、考试官等角色使用隔离会话。Windows 端仅显示单节课和暂存答案草稿，冲突由用户判断，手机最终评分。此离线 HTML / JSON 答题方式是回退路径，应继续可用。Desktop EXE 未由 Windows Authenticode 签名。

## 数据、学习和数据库

Room schema v7。核心表是 goals、units、daily items、materials 和 assessments。DAO cascade 已存在，需从完整 UI 确认用户能操作。所有每日学习目标共享课表、待办、容量、优先级、deadline、复习和剩余目标的排程。超载时保留旧进度并坦诚解释。

使用 FSRS-6 持久化记忆稳定性/难度/复习记录，旧单位升级后保存已有到期日，后续评分再更新。不能把固定天数短路成掌握。回忆与迁移双条件决定学习过关。资料上传元信息与本地全文文件有不同生命周期。

Room 新版本必须提高 version 并补 MIGRATION_7_X，从所有已发历史版本迁移。不要建立数据库测试“假通过”覆盖生产 Dao 行为。用户备份导入必须完整校验规模/引用/状态，失败回滚和删除只写入的临时文件，已有同编号 goal 的进度不能被覆盖。

## Android / desktop 环境与命令

使用 JDK 17、Android SDK 35、NDK 27.3、CMake 3.22.1 和项目 Gradle Wrapper。先设置 JAVA_HOME 和 ANDROID_HOME，离线构建时将 CHRONOS_LLAMA_ARCHIVE 指向 CMakeLists.txt 指定的 b6500 源码包。首次安装依赖需要联网并去掉 --offline。

~~~~powershell
.\gradlew.bat --offline --max-workers=2 --console=plain testDebugUnitTest assembleDebug assembleDebugAndroidTest -PchronosPreview
.\gradlew.bat --offline --max-workers=2 --console=plain assembleRelease lintRelease
python -m unittest discover -s desktop -p 'test_*.py' -v
~~~~

给环境变量 CHRONOS_DESKTOP_PYTHON 指向 Python3.13 时，Android JVM test 中包含真实启动 Python 子进程和 Kotlin ↔ desktop 的 TLS/QR 联测。该变量缺失时属于 assumption skip。实际报告按 Gradle XML 区分 passed、skipped、failures、errors。Robolectric、原生 SQLite、CI 编译 instrumentation APK 不等于真机测试。

## v1.6.0 正式发布基线

- Release https://github.com/wanyin6/ChronosAI/releases/tag/v1.6.0
- Tag / origin main / release commit 079083537e79212193f269920838221988e770d5
- package com.chronos.ai，versionName1.6.0，versionCode24。本次正式版递增至 v1.6.1 / versionCode25，沿用原正式签名证书。
- GitHub main 和 tag 两个 CI 都通过，云端 test 各 172 项、0 skipped、0 failed。23 suites，含 Kotlin/desktop 互操作。
- Windows 测试12项通过，含隐藏窗口。APP 无 Windows 代码签名。
- 通用 APK 含 arm64-v8a、armeabi-v7a、x86、x86_64。16 KB 对齐、签名 v2/v3、SHA256 复核过。
- 172 JVM、真机旧版迁移等结果不代表最终 v1.6 APK 的 UI 和跨设备操作实测。此前隔离 preview app 只真机验证 Room v5 到 v7 migration，Android17 之后 ADB 断开。
- v1.6.0 lintRelease 有 0 error、11 warnings。当前 v1.6.1 lintRelease 有 0 error、11 warnings。

发布新功能时先本地测试和正式包验证，再让远端 CI 与 tag 运行，核实分支和 tag 指向同一 commit。正式附件都从 GitHub 公共链接重新下载和检查 checksum。不得删除 v1.6 历史或 force push。开发包 com.chronos.ai.preview 不得冒充 release。

## 下一位维护者的操作顺序

1. 核实当前工作树、HEAD、版本、Git 状态及文末验证记录。保留已有改动，分阶段记录测试结果。未明确要求时不要更改远端。
2. 运行 LearningRoomTest、SchoolComposeTest、CloudApiExperienceTest 和 CloudRelayTest。模拟接口须检查实际 POST 次数。手动试用目标删除的取消和确认、删除最后一个目标、移除后恢复、重启后恢复。
3. 实机分别检查普通模式和兼容模式。使用测试材料和自有测试 API，不要用完整私人材料复现。若两种都失败，先检查 HTTPS、接口路径、网络代理、服务端日志和超时。若仅流式失败，对照服务端 SSE 与 JSON 支持情况。
4. 版本变更时另行验证正式签名、旧数据库升级、隐私与备份。每阶段将本机状态记入本地交接文件，公开文档仅写通用信息。

## 验收与记录标准

- Android JVM/Room/Compose 测试、Windows test、Release 编译、lint、正式签名和 CI 都按实际结果报数，不能混为一组“全部测试通过”。
- 数据迁移用旧 schema 实际升级并核对课程、todo、课表和学习记录，backup 只恢复新增 Goal 时验证现有 ID 冲突。
- 4个 Android ABI release 资产保持、证书与 v1.6 对比、align 16K、R8 JNI callbacks preserved。
- API 取消和部分断流检查 transcript、工具副作用和重试费用。外部真实 API 没凭证时使用 MockWebServer，不虚报真实费用、模型和联网验证。
- UI 自检包含导航回退、删目标确认、删除后过渡、键盘、小屏、旋转、错误提示、发起任务及错误恢复。
- ADB 只在设备显式可见时使用 adb -d 定向唯一设备，并且仅 preview package com.chronos.ai.preview。不能访问正式版私有数据，不能尝试解锁。
- 对可能已计费的断连，不自动重发。不要把半截结果写成有效成绩。

## 相关文档和代码阅读顺序

README.md → CHANGELOG.md → docs/guide.md → docs/ai-school-design.md → 本文件 → 本机 CHRONOS-PLAN.md。随后走 ui/navigation/ChronosNavHost.kt、ui/school/LearningSchoolScreen.kt、LearningSchoolViewModel.kt、LearningSchoolEngine.kt、LearningData.kt，再走 ai/AiOrchestrator.kt、CloudResponseReader.kt 和 Cloud tests。电脑课读 Android ComputerLessonBridge.kt 与 desktop/README.md。

优先查看最新架构 owner 和同目录 tests，不要先导出成千上万行源代码。写完每阶段文档后，别的 Agent 应能在没有本轮聊天记录情况下明白**哪两个 bug、现在怎么办、哪些功能现有、真实测试局限，以及新 UI 的产品方向**。

## v1.6.1 · 本地正式发布记录

- Android 自动测试 177 项，0 failed、0 error、0 skipped，设置 CHRONOS_DESKTOP_PYTHON 后包含 Python/TLS/QR 互操作测试。
- assembleRelease 通用包包含 arm64-v8a、armeabi-v7a、x86、x86_64。正式包签名 v2/v3。通用包与 arm64 包的 16KB zipalign、package、version、hash 均在本机复核。
- lintRelease 通过，0 errors、11 warnings。Windows 电脑课堂保持 v1.6.0，不冒充为此 Android 修复包的新版。
- 学习首页突出下一课并增加可编辑的目标示例。整目标永久删除要二次确认。单次新课只有在未开始且没有完成量时能移除。通过单条条件 UPDATE 防止竞态误删。可按目标恢复未掌握单元的取消记录。
- API 调用关闭 OkHttp 连接失败自动重发。connection reset、EOF 和 socket timeout 保留已有文本或明确标记未完成，不把未完整结构化输出转换成学习计划。增加 HTTP/1.1 非流式兼容开关，共享配置对云端聊天和学校模型生效。
- SchoolComposeTest 覆盖移除、取消删除、恢复和永久删除。MockWebServer 收完 POST 后断连，测得只收到一次请求。
- 真实 API 服务商是否计费、真实接口表现、手机新版触控、通知实际响铃和局域网 Wi-Fi 配对未实测。旧版本到 v1.6.0 的设备 Room 升级验证不等于 v1.6.1 实机验收。
- 用户后续 UI 大改需求仍未整体完成，当前仅对学校首页和课堂入口做了一轮调整。新体验要继续核对首次配置、网络失败恢复、普通待办、设置页面、小屏与大字。

## 本地阶段性提交

- ee52797 学习页面操作和云端连接修复。
- 9c793e4 中文公开 Agent 交接文档与操作指南。
- 正式发布号、SHA 与远端状态在最终发布后续补。
