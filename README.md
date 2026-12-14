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
