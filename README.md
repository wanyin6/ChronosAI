<div align="center">

<img src="docs/chronos.svg" width="112" alt="Chronos AI 日出图标">

# Chronos AI

**把目标拆进每天的空闲时间，统一管理学习、工作和日常待办。**

[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-287a59)](#第一次使用)
[![Android CI](https://github.com/wanyin6/ChronosAI/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/wanyin6/ChronosAI/actions/workflows/android.yml)
[![非商业使用](https://img.shields.io/badge/License-Noncommercial-6751a4)](LICENSE)

### [下载 Android 版 v1.5.1 · 正式版](https://github.com/wanyin6/ChronosAI/releases/download/v1.5.1/ChronosAI-v1.5.1-release.apk)

[版本记录](CHANGELOG.md)　·　[课表模板](course-template.csv)　·　[使用指南](docs/guide.md)　·　[反馈问题](https://github.com/wanyin6/ChronosAI/issues/new/choose)

</div>

## AI 学校

在「学校」里直接说学习目标、基础和期限。资料可选，点回形针添加本机文件。开启全局联网搜索后，规划前会尝试查找公开资料。请核对考试日期和原文来源。

确认路线后，按当天清单进入分步课堂，完成主动回忆和迁移应用。漏做可补记或重排。电脑作答请导出 HTML，在浏览器答题并保存 JSON，传回手机后导入评分。导出的题目与答案是明文，电脑浏览器会保存草稿。JSON 备份会包含学习记录和资料提取文本，请妥善保管，不含原始附件。恢复时不会覆盖设备已有的同编号目标。

## 第一次使用

1. **安装**　下载上方的 `-release.apk`。Android 8.0 及以上可用，普通提醒无需 Root。已安装 GitHub 签名版 v1.1 至 v1.4.1 的用户可以覆盖升级。独立体验版需要手动迁移数据。[开发版迁移与签名核验](docs/guide.md#安装与升级)
2. **导入课表**　在「设置 → 日程」核对开学日期，进入「课表导入 → 多校通用」，设置本校作息，选择 XLSX、CSV、TSV 或粘贴整张表。确认会替换现有课表，请先备份。
3. **检查提醒**　开启通知，检查精确闹钟和全屏提醒权限。先锁屏测试一次，再用于考试或重要截止日。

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

**数据如何处理**　多校通用表格解析在手机上完成。云端 AI 需要自备 API Key，使用时会将相关对话、日程或文件片段发给所配置的服务商，可能产生费用。云端服务默认开启发送前脱敏：在本机将个人信息替换成占位符，收到回复后再还原；开启时不会外发原始图片或附件，只发送本机识别出的文字。仍建议不要在聊天中输入密码、验证码或完整证件号。本地模型需先下载。[隐私与备份说明](docs/guide.md#数据与备份)

**适配范围**　通用导入支持常见明细表和按星期分列的周课表。不同学校的登录和网页布局尚未逐校验证。原校定时同步仅使用在「课表导入 → 原校正方」手动登录后保存的会话 Cookie；会话过期后需要重新登录一次。[提交脱敏的课表适配需求](https://github.com/wanyin6/ChronosAI/issues/new?template=timetable.yml)

## 开发与反馈

- [本地构建、测试与提交变更](CONTRIBUTING.md) · Kotlin、Jetpack Compose、Room、WorkManager
- [报告故障或提出建议](https://github.com/wanyin6/ChronosAI/issues/new/choose) · [私密报告安全问题](SECURITY.md)
- [查看全部安装包](https://github.com/wanyin6/ChronosAI/releases) · [查看自动构建](https://github.com/wanyin6/ChronosAI/actions)

## 使用许可

本项目采用[非商业使用许可](LICENSE)。允许非商业使用、修改和再分发，包括发布修改版 APK。商业用途须另获授权。第三方组件及素材按各自许可使用。
