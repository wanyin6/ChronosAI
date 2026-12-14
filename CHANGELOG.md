# 版本记录

## [v1.4](https://github.com/wanyin6/ChronosAI/releases/tag/v1.4) · 本地助手提速

正式版 · versionCode 19 · [比较 v1.3 与 v1.4](https://github.com/wanyin6/ChronosAI/compare/v1.3...v1.4)

- 新增约 491 MB 的 Qwen2.5 0.5B 极速版，首次引导可直接选择极速版或均衡版。已有选择保留。
- 本地推理接入 llama.cpp，显示加载和输入处理进度，支持流式回复和停止生成。
- 问候、今明日安排直接回复。极速版对明确的单条提醒直接解析时间，重复提醒会提示，其他建议不会自动写入日程。
- 增加极速版模型下载完整性校验，改进排期格式和时间检查。

## [v1.3](https://github.com/wanyin6/ChronosAI/releases/tag/v1.3) · 每日目标规划

正式版 · versionCode 18 · [比较 v1.2 与 v1.3](https://github.com/wanyin6/ChronosAI/compare/v1.2...v1.3)

- 今日页新增周历、重点事项、项目进度和按天分组的计划预览。
- 支持四级备考、工作汇报、面试和自定义总量计划，按现有日程寻找空档。
- 未勾选的计划可补记、部分完成或预览补排。支持手动指定优先级和任务时长。
- 新用户优先使用本地模式，新增 Qwen3 1.7B 试用选项。
- 引导按钮跟随内容滚动，采用日出与时钟图标，支持 Android 13 主题图标。

## [v1.2](https://github.com/wanyin6/ChronosAI/releases/tag/v1.2) · 多校课表导入

预发布 · versionCode 17 · [比较 v1.1 与 v1.2](https://github.com/wanyin6/ChronosAI/compare/v1.1...v1.2)

- 增加 XLSX、CSV、TSV、粘贴表格和手动网页登录导入。支持明细表、周课表、单双周和分段周次。
- 可自定义节次，周课表按实际开课时间排列。
- 导入前显示课程时间、地点、周次和部分未识别行。确认通用导入后会关闭原校自动同步。
- 与公开版 v1.1 签名一致。各校网页登录和部分手机的熄屏提醒仍需实测。

## [v1.1](https://github.com/wanyin6/ChronosAI/releases/tag/v1.1) · 首个公开版本

预发布 · versionCode 16

- 加入后台闹钟守护、系统权限检查和今日时间轴排序。
- 增加云端排期文档工作区，支持分块读取、搜索和本机文件管理。
- 备份恢复使用数据库事务，教务登录校验证书及目标域名。
