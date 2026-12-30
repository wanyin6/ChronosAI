# Chronos 电脑课堂

把手机当前打开的一节课带到 Windows 上。电脑端无需配置模型，也不执行答案中的代码。它只负责显示这节课和编辑两项草稿。评分仍要回手机点「提交检验」。

## 开始第一节课

1. 在同一可信的家庭网络或个人热点中打开电脑端。使用便携包时解压后双击 ChronosDesktop.exe。源码运行方式见下方。
2. 选择当前网卡的局域网 IPv4 地址。可用的地址范围为 10.x.x.x、172.16.x.x 至 172.31.x.x、192.168.x.x。没有可用地址时请检查电脑网络。点击「生成配对码」。
3. 在手机「AI 学校」进入一节课，点「扫码连接」。扫码后核对电脑窗口底部显示的地址与端口。确认无误再连接。相机不可用时可通过可信渠道复制一次性链接，点「粘贴链接」核对。不要公开二维码、链接或截图。
4. 左侧阅读讲义和题目，右侧输入答案。闭卷复习只传标题和试题。在电脑点「把草稿传回手机」，手机端会自动填入。手机上的改动也会传回电脑。双端同时改动会保留两份并要求在手机选择，可先长按复制。
5. 提交评分前请确认手机草稿完整。离开手机课堂、提交、退出电脑端都会尝试断开。电脑关闭窗口前会提醒你处理未发送的修改。手机主动断开或到达会话时限时，电脑会直接清空课堂，请及时把草稿传回手机。

本版适用于 Windows x64 和 Chronos AI v1.6.0。请从 [GitHub 正式发布页](https://github.com/wanyin6/ChronosAI/releases/tag/v1.6.0) 下载 `ChronosDesktop-v1.6.0-windows.zip`，解压到本机后打开。便携程序未使用 Windows 代码签名证书。电脑端没有自动更新或常驻服务。打开窗口后，点击生成配对码才会启动局域网服务。换网络后，展开网卡下拉框即可刷新地址。

## 连接问题和隐私

- 电脑只在选定 IPv4 和端口上提供 HTTPS，不使用云端中继。确认没有选中虚拟网卡，端口可用，设备处于同一网络，且未开启客户端隔离。若防火墙提示连接请求，仅对信任的专用网络放行。不要关闭防火墙。不能互通时，在手机答题区展开离线工具，导出 HTML 并导回答案 JSON。
- 使用扫码传递的公钥指纹验证一次性 TLS 证书和 IP 地址。配对有效期 10 分钟，使用后立即作废。会话另用随机令牌，最多 30 分钟。设备时间错误可能导致校验失败。中断时手机会短暂重试，仍不通请两端断开后重新配对。若连接已中断且断开消息没有送达，电脑上的课堂会保留到手动结束或超时。
- 仅传送本次课件和答案草稿。不会发送标准答案字段、评分标准、原始文件、资料摘录字段、其他课程、模型密钥或教务 Cookie。讲义或你填写的答案本身仍可能含有私人内容。配对链接若经过剪贴板同步或聊天应用，可能会被第三方记录，优先在手机应用内扫码。
- 运行时只在系统私有临时目录短暂写入 TLS 证书链，加载后即删除。二维码只在内存生成。结束后清空课堂界面。离线 HTML 答题页使用浏览器本地草稿存储，公用电脑上请清除草稿并妥善处理导出的文件。

## 从源码运行与验证

在本目录使用 Python 3.13，建议创建单独的虚拟环境。

    python -m pip install -r requirements.txt
    python chronos_desktop.py
    python -m unittest discover -v

Windows 图形环境下，测试前在 PowerShell 设定 `$env:CHRONOS_TEST_TK='1'` 可以多跑四个隐藏窗口测试。若要联测 Android 同一份 Kotlin 客户端和 Python 桌面端，将 `CHRONOS_DESKTOP_PYTHON` 指向该环境下的 python.exe，再从仓库根目录运行 `.\gradlew.bat testDebugUnitTest --tests '*ComputerClassTest'`。测试使用本地回环和一次性证书。

构建 Windows 便携程序可在本目录运行以下命令。产物位于 dist 目录，分发时须附依赖许可证。可选的图标步骤需要单独安装 Pillow，运行程序无需 Pillow。

    python make_icon.py chronos.ico
    python -m PyInstaller --onefile --windowed --icon chronos.ico --version-file version_info.txt --name ChronosDesktop chronos_desktop.py
    python package_windows.py dist/ChronosDesktop.exe ChronosDesktop-windows.zip

可以在解压目录的 PowerShell 中用下列命令验证便携程序。退出码 0 表示通过。它会创建隐藏窗口，生成测试二维码，仅在本机回环地址上执行一次 HTTPS 配对、作答及读取草稿，然后关闭。它不会使用你的课程和账号。

    (Start-Process -FilePath .\ChronosDesktop.exe -ArgumentList '--self-test' -WindowStyle Hidden -Wait -PassThru).ExitCode
