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

## 从哪里开始

源码位于 [app/src/main/java/com/chronos/ai](app/src/main/java/com/chronos/ai)。

| 改动范围 | 主要入口 |
| --- | --- |
| 课表解析与预览 | `ai/UniversityTable.kt`、`ui/schedule/UniversityImport.kt` |
| 云端与本地模型 | `ai/AiOrchestrator.kt`、`ai/local/` |
| 日程、存储与备份 | `data/repository/`、`data/local/` |
| 闹钟与后台任务 | `system/alarm/`、`system/worker/` |

## 提交变更

1. 从最新的 `main` 创建分支，每个 Pull Request 聚焦一个问题。说明改动前后的行为，关联已有 Issue。
2. 添加或更新[回归测试](app/src/test/java/com/chronos/ai)。课表样例请用虚构课程与地点。界面变更可附脱敏截图，闹钟和网页登录请注明实测设备或尚未验证的部分。
3. 运行上面的构建命令，检查 `git diff --cached`。不要提交本机路径、账号、签名文件、模型、私有备份或安装包。
4. 仅提交有权贡献且可按[项目许可](LICENSE)分发的内容。引入第三方依赖或素材时，请注明来源及许可。

Android CI 在应用源码、构建配置或工作流变动时执行单元测试并构建调试包。单独修改文档可跳过构建。CI 不读取发布密钥，也不会自动发布安装包。
