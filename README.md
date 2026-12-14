<div align="center">

<img src="app/src/main/res/drawable/neko_idle.webp" width="112" alt="Chronos AI 猫猫挂件">

# Chronos AI

**把课表、待办和截止提醒放进同一条时间轴。**

[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-287a59)](#第一次使用)
[![Android CI](https://github.com/wanyin6/ChronosAI/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/wanyin6/ChronosAI/actions/workflows/android.yml)
[![非商业使用](https://img.shields.io/badge/License-Noncommercial-6751a4)](LICENSE)

### [下载 Android 版 v1.2 · 预发布](https://github.com/wanyin6/ChronosAI/releases/download/v1.2/ChronosAI-v1.2-release.apk)

[版本记录](CHANGELOG.md)　·　[课表模板](course-template.csv)　·　[使用指南](docs/guide.md)　·　[反馈问题](https://github.com/wanyin6/ChronosAI/issues/new/choose)

</div>

## 第一次使用

1. **安装**　下载上方的 `-release.apk`。Android 8.0 及以上可用，普通提醒无需 Root。已安装 GitHub 公开版 v1.1 的用户可直接覆盖升级。[开发版迁移与签名核验](docs/guide.md#安装与升级)
2. **导入课表**　在「课表与设置」核对开学日期，进入「课表导入 → 多校通用」，设置本校作息，选择 XLSX、CSV、TSV 或粘贴整张表。确认会替换现有课表，请先备份。
3. **检查提醒**　开启通知，检查精确闹钟和全屏提醒权限。先锁屏测试一次，再用于考试或重要截止日。

## 你可以这样用

| 想做的事 | 在应用里怎么做 |
| --- | --- |
| 看今天先做什么 | 打开「今日」，按时间查看课程和固定日程，全天任务排在后面 |
| 判断社团活动是否撞课 | 在「对话」选活动评估，先看冲突，再决定是否加入日程 |
| 把项目拆进空闲时段 | 使用智能排期，说明截止时间、预计耗时和不可用时段 |
| 从课件中找作业要求 | 在云端排期发送文档，模型可按页、工作表或关键词读取片段 |

**数据如何处理**　多校通用表格解析在手机上完成。云端 AI 需要自备 API Key，使用时会将相关对话、日程或文件片段发给所配置的服务商，可能产生费用。本地模型需先下载。[隐私与备份说明](docs/guide.md#数据与备份)

**适配范围**　通用导入支持常见明细表和按星期分列的周课表。不同学校的登录和网页布局尚未逐校验证，教务自动续期目前仅适配 `zfjw.fjlzy.com`。[提交脱敏的课表适配需求](https://github.com/wanyin6/ChronosAI/issues/new?template=timetable.yml)

## 开发与反馈

- [本地构建、测试与提交变更](CONTRIBUTING.md) · Kotlin、Jetpack Compose、Room、WorkManager
- [报告故障或提出建议](https://github.com/wanyin6/ChronosAI/issues/new/choose) · [私密报告安全问题](SECURITY.md)
- [查看全部安装包](https://github.com/wanyin6/ChronosAI/releases) · [查看自动构建](https://github.com/wanyin6/ChronosAI/actions)

## 使用许可

本项目采用[非商业使用许可](LICENSE)。允许非商业使用、修改和再分发，包括发布修改版 APK。商业用途须另获授权。第三方组件及素材按各自许可使用。
