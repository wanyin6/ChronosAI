# Chronos AI

Android 个人课表与日程助手，支持课表导入、待办流转、截止提醒、桌面小组件和 AI 排期。

## 本地构建

使用 JDK 17 和 Android SDK 35。通过 Android Studio 打开项目，或配置 ANDROID_HOME 后在项目根目录运行以下命令。

    ./gradlew testDebugUnitTest assembleDebug

Windows PowerShell 使用 `.\gradlew.bat testDebugUnitTest assembleDebug`。调试包生成在 `app/build/outputs/apk/debug/`。最低支持 Android 8.0。

## 使用说明

- 云端模式需在应用内配置兼容 OpenAI 的服务和 API Key。本地模式需先下载模型。
- 云端排期可读取工作区文件片段。设置页可以删除本机副本，历史聊天和导出备份可能仍含片段。
- 教务自动续期仅支持项目配置的学校 HTTPS 域名。请勿提交账号、Cookie、签名密钥或个人备份。
- 在设置页检查通知、精确闹钟、全屏提醒和电池权限。不同设备的后台限制可能影响响铃。

## 版本

v1.1（versionCode 16）包含后台闹钟守护、今日时间轴排序、文件工作区和备份恢复改进。此版本为 Git 历史的起点。

## 下载安装

前往 [GitHub Releases](https://github.com/wanyin6/ChronosAI/releases) 下载名称以 `-release.apk` 结尾的文件。请勿下载 Source code 作为安装包。首次安装时，Android 可能提示为下载所用的浏览器或文件管理器授予安装权限。

1. 打开应用，在「课表与设置」添加课程或导入课表。教务自动登录目前只适配 zfjw.fjlzy.com，其他学校可尝试 ICS 导入。
2. 按需选择本地模型或自备 API Key 的云端模式。使用云端服务可能产生费用。
3. 开启提醒权限，使用测试闹钟检查锁屏表现。无需 Root 即可使用普通提醒。

**从开发版迁移**　公开版使用独立发布签名，无法直接覆盖不同签名的调试版。卸载前请导出并核实 JSON 备份，另行保留原始文档。备份不包含工作区原件、模型、API Key、Cookie 或教务凭据，卸载会清除应用私有数据。

## 反馈问题

请在 [Issues](https://github.com/wanyin6/ChronosAI/issues) 提供手机型号、Android 版本、应用版本和复现步骤。请先移除学号、课表、API Key 和 Cookie 等个人信息。
