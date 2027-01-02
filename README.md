<div align="center">

<img src="docs/chronos.svg" width="112" alt="Chronos AI 日出图标">

# Chronos AI

**把目标拆进每天的空闲时间，统一管理学习、工作和日常待办。**

[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-287a59)](#第一次使用)
[![Android CI](https://github.com/wanyin6/ChronosAI/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/wanyin6/ChronosAI/actions/workflows/android.yml)
[![非商业使用](https://img.shields.io/badge/License-Noncommercial-6751a4)](LICENSE)

### [Chronos AI v1.6.1 · 正式版](https://github.com/wanyin6/ChronosAI/releases/tag/v1.6.1)

[Android arm64 版](https://github.com/wanyin6/ChronosAI/releases/download/v1.6.1/ChronosAI-v1.6.1-arm64-release.apk)　·　[Android 通用版](https://github.com/wanyin6/ChronosAI/releases/download/v1.6.1/ChronosAI-v1.6.1-release.apk)　·　[Windows 电脑课堂 v1.6.0](https://github.com/wanyin6/ChronosAI/releases/download/v1.6.0/ChronosDesktop-v1.6.0-windows.zip)

[版本记录](CHANGELOG.md)　·　[课表模板](course-template.csv)　·　[使用指南](docs/guide.md)　·　[反馈问题](https://github.com/wanyin6/ChronosAI/issues/new/choose)

</div>

## AI 学校

> 我想在下次四级前提高听力，读文章能看懂，听到连读就跟不上。

在「学校」直接说目标。你可以上传资料，也可以打开公开搜索，让老师先查考试公告或课程资料。没有核实到考试日期时，可以选一个阶段目标日期。确认路线后，每天按清单上课、回答问题，完成时间由你决定。

大多数新手机可选 arm64 版。不确定手机架构时请下载通用版。Windows x64 电脑课堂是可选配套工具，使用前需要先在手机上打开一节课。

| 你想做的事 | 在 v1.6.1 里怎么做 |
| --- | --- |
| 看看新目标能否排下 | 在七天预览点选日期，检查各项练习。预览会说明有哪些已确认的新课需要移动 |
| 卡在一个步骤 | 点「再讲简单点」或「换个例子」，有步骤的课程还可以练习还原顺序 |
| 核对依据 | 展开「核对引用」，阅读备课时使用的本机摘录。日期、冲突和证据不足会单独提示 |
| 处理错题或漏学 | 回忆和迁移分开评分，按错因补漏。漏勾可补记，仍需通过检验。复习间隔根据表现更新，七天回顾里可查看分项成绩和还需练习的内容 |
| 用电脑写长答案 | 在同一可信网络中扫码连接 [Windows 电脑课堂](desktop/README.md)。两端草稿冲突时由你选择，提交评分留在手机上 |

在没有可用局域网时，也可以导出离线 HTML 答题页，在浏览器写完后将 JSON 传回手机。浏览器会保存本机草稿，导出文件是明文。课程资料原件留在手机工作区，云端模型可以接收相关摘录。详见[使用指南](docs/guide.md)和[学习与数据设计](docs/ai-school-design.md)。

## 第一次使用

1. **安装**　下载上方的 `-release.apk`。Android 8.0 及以上可用，普通提醒无需 Root。从 GitHub 签名版 v1.1 至 v1.6.0 可直接覆盖升级到 v1.6.1，建议先备份。独立体验版需要手动迁移数据。[开发版迁移与签名核验](docs/guide.md#安装与升级)
2. **配置模型**　使用云端时填入兼容 OpenAI 的接口地址、API Key 和模型名，测试连接。也可以选择本地模型。复杂课件和结构化评分建议使用擅长长文本与 JSON 的模型。
3. **导入课表（可选）**　在「设置 → 日程」核对开学日期，进入「课表导入 → 多校通用」，设置本校作息，选择 XLSX、CSV、TSV 或粘贴整张表。确认会替换现有课表，请先备份。
4. **检查提醒**　开启通知，检查精确闹钟和全屏提醒权限。先锁屏测试一次，再用于考试或重要截止日。

## 本地助手

首次使用可选约 491 MB 的 Qwen2.5 0.5B 极速版，或约 1.12 GB 的 1.5B 均衡版。升级后可在设置中切换。下载、加载和输入处理分别显示进度，回复边生成边显示，可随时停止。

极速版适合短问答。发送「明天下午三点提醒我取快递」可直接添加明确提醒。其他回答仅供参考，复杂目标请用「今日 → 制定目标」。[使用范围与提醒说明](docs/guide.md#本地助手)

## 你可以这样用

| 想做的事 | 在应用里怎么做 |
| --- | --- |
| 看今天先做什么 | 打开「今日」，按时间查看课程和固定日程，全天任务排在后面 |
| 判断社团活动是否撞课 | 在「对话」选活动评估，先看冲突，再决定是否加入日程 |
| 把项目拆进空闲时段 | 在「今日 → 制定目标」选择四级、面试或汇报，预览后保存 |
| 忘了打卡 | 在今日的待核实入口补记完成量，决定是否补排余量 |
| 从课件中找作业要求 | 在云端排期发送文档，模型可按页、工作表或关键词读取片段 |

**数据如何处理**　多校通用表格解析在手机上完成。云端 AI 需要自备 API Key，使用时会将相关对话、日程或文件片段发给所配置的服务商，可能产生费用。云端服务默认开启发送前脱敏。它会在本机将个人信息替换成占位符，收到回复后再还原。开启时不会外发原始图片或附件，只发送本机识别出的文字。仍建议不要在聊天中输入密码、验证码或完整证件号。本地模型需先下载。[隐私与备份说明](docs/guide.md#数据与备份)

**适配范围**　通用导入支持常见明细表和按星期分列的周课表。不同学校的登录和网页布局尚未逐校验证。教务同步使用在应用内手动登录后保存的会话 Cookie。v1.6 通过「课表导入 → 网页登录」进入，切换学校或会话过期后请重新登录。[提交脱敏的课表适配需求](https://github.com/wanyin6/ChronosAI/issues/new?template=timetable.yml)

## 开发与反馈

维护者可先阅读[开发交接手册](docs/AI_AGENT_HANDOFF.md)，其中列出了学习流程、关键模块、构建方式和验证边界。

- [本地构建、测试与提交变更](CONTRIBUTING.md) · Kotlin、Jetpack Compose、Room、WorkManager
- [报告故障或提出建议](https://github.com/wanyin6/ChronosAI/issues/new/choose) · [私密报告安全问题](SECURITY.md)
- [查看全部安装包](https://github.com/wanyin6/ChronosAI/releases) · [查看自动构建](https://github.com/wanyin6/ChronosAI/actions)

## 使用许可

本项目采用[非商业使用许可](LICENSE)。允许非商业使用、修改和再分发，包括发布修改版 APK。商业用途须另获授权。第三方组件及素材按各自许可使用。
