# 参与 Chronos AI

使用问题、功能建议或课表适配需求可直接[选择反馈模板](https://github.com/wanyin6/ChronosAI/issues/new/choose)。涉及隐私或漏洞时请看[安全报告指南](SECURITY.md)。

## 本地构建

准备 JDK 17、Android SDK Platform 35、NDK 27.3.13750724 和 CMake 3.22.1。首次构建会下载并校验 [llama.cpp b6500](https://codeload.github.com/ggml-org/llama.cpp/tar.gz/refs/tags/b6500)。离线构建可将环境变量 `CHRONOS_LLAMA_ARCHIVE` 指向提前下载的同一份 tar.gz 文件。使用 Android Studio 打开仓库根目录，或配置好 `JAVA_HOME` 与 `ANDROID_HOME` 后运行仓库自带的 Gradle Wrapper。

**Windows PowerShell**

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

**macOS / Linux**

```sh
./gradlew testDebugUnitTest assembleDebug
```

调试包在 `app/build/outputs/apk/debug/app-debug.apk`。测试报告在 `app/build/reports/tests/testDebugUnitTest/index.html`。调试包和公开版的签名不同，请使用单独的模拟器或测试设备。

## 体验版和电脑联测

调试与压缩体验包都可以通过 `-PchronosPreview` 使用独立的 `com.chronos.ai.preview` 包名。两种变体都使用本地调试证书。`-PchronosAbi=arm64-v8a` 限定手机架构，其他设备请去掉它或指定相应 ABI。Windows 上可在仓库根目录运行以下 PowerShell 命令。

    python -m venv desktop/.venv
    $env:CHRONOS_DESKTOP_PYTHON = (Resolve-Path 'desktop/.venv/Scripts/python.exe').Path
    & $env:CHRONOS_DESKTOP_PYTHON -m pip install --only-binary=:all: -r desktop/requirements.txt
    $env:CHRONOS_TEST_TK = '1'
    & $env:CHRONOS_DESKTOP_PYTHON -m unittest discover -s desktop -v
    .\gradlew.bat -PchronosPreview -PchronosAbi=arm64-v8a testDebugUnitTest assembleDebug assembleDebugAndroidTest assembleRelease lintDebug

设置 `CHRONOS_DESKTOP_PYTHON` 后，Kotlin 测试会解码 Python 生成的二维码并通过本机 HTTPS 回环验证配对、冲突和断开。不设置此变量会跳过依赖 Python 的测试。Android 测试还覆盖 Robolectric、原生 SQLite、Compose 和 MockWebServer，报告请同时核对失败与跳过数。`OfflineWorksheetTest` 会生成 `app/build/reports/worksheet-demo.html`，可用于断网测试浏览器草稿和导出。Windows 便携包构建见[电脑课堂](desktop/README.md)。

设备测试 APK 需要单独运行。仅连接已授权的隔离测试手机或模拟器后，使用 `.\gradlew.bat -PchronosPreview connectedDebugAndroidTest` 运行共享迁移和 WebView 检查。构建成功不表示这些测试已在设备上执行。请另行确认真机扫码、真实 Wi-Fi、覆盖升级、教务登录和系统通知行为。不要把二维码、模型密钥、Cookie 或个人课表写进测试数据。

## 从哪里开始

源码位于 [app/src/main/java/com/chronos/ai](app/src/main/java/com/chronos/ai)。

| 改动范围 | 主要入口 |
| --- | --- |
| 课表解析与预览 | `ai/UniversityTable.kt`、`ui/schedule/UniversityImport.kt` |
| 云端与本地模型 | `ai/AiOrchestrator.kt`、`ai/local/` |
| 日程、存储与备份 | `data/repository/`、`data/local/` |
| 闹钟与后台任务 | `system/alarm/`、`system/worker/` |
| 课堂、排程与复习 | `school/`、`ui/school/`、[学习设计](docs/ai-school-design.md) |
| 电脑配对与离线答题 | `school/ComputerLessonBridge.kt`、`ui/school/ComputerWorksheet.kt`、`desktop/` |

## 提交变更

1. 从最新的 `main` 创建分支，每个 Pull Request 聚焦一个问题。说明改动前后的行为，关联已有 Issue。
2. 添加或更新[回归测试](app/src/test/java/com/chronos/ai)。课表样例请用虚构课程与地点。界面变更可附脱敏截图，闹钟和网页登录请注明实测设备或尚未验证的部分。
3. 运行上面的构建命令，检查 `git diff --cached`。不要提交本机路径、账号、签名文件、模型、私有备份或安装包。
4. 仅提交有权贡献且可按[项目许可](LICENSE)分发的内容。引入第三方依赖或素材时，请注明来源及许可。

Android CI 在应用源码、构建配置或工作流变动时执行单元测试并构建调试包。单独修改文档可跳过构建。CI 不读取发布密钥，也不会自动发布安装包。
