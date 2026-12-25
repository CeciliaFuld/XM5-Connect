# 从源码构建 XM5 Connect

[项目首页](../README.md) · [Windows 操作说明](../desktop/WINDOWS.md) · [流体云实验](FLUID_CLOUD.md)

以下命令使用 PowerShell，每个小节都从仓库根目录开始。两端共用 `design/assets`。请保留完整目录结构，不要单独移走客户端子目录。模型资源已包含在仓库中，构建客户端无需安装 Node.js 或重新生成模型。

## Android

工程使用 Gradle Wrapper、JVM 17 编译目标和 Android SDK 36。已在 JDK 19 上验证。安装 Android SDK Platform 36，使用 Android Studio 打开 `android` 目录，或在命令行设置 `JAVA_HOME` 和 `ANDROID_HOME`。首次运行需要下载 Gradle 和项目依赖。

```powershell
Set-Location android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

调试包位于 `android/app/build/outputs/apk/debug/app-debug.apk`。工程的最低 API 为 29，原生库只打包 `arm64-v8a`。Android 16 的实时通知还受厂商和系统权限限制。

```powershell
# 仍在 android 目录。手机已开启 USB 调试并授权时可执行
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

### 校验公开版

Android 0.7.7 沿用 0.7.6 公开版的签名证书，版本代码升至 7。两个版本的运行时依赖相同，APK 中的 `assets/third-party/NOTICE.txt` 沿用 0.7.6 的依赖清单。应用版本以 Android 包信息为准。

下载 [Android 0.7.7 APK](https://github.com/Qsualified/XM5-Connect/releases/download/v0.7.7/XM5-Connect-0.7.7-arm64-v8a.apk) 与 [SHA256SUMS.txt](https://github.com/Qsualified/XM5-Connect/releases/download/v0.7.7/SHA256SUMS.txt) 后，在下载目录运行以下命令。第一条命令的结果应与校验文件中的 SHA-256 一致。第二条需要 Android SDK Build Tools 的 `apksigner` 在 PATH 中。

```powershell
Get-FileHash -Algorithm SHA256 .\XM5-Connect-0.7.7-arm64-v8a.apk
apksigner verify --verbose --print-certs .\XM5-Connect-0.7.7-arm64-v8a.apk
```

公开版的签名证书 SHA-256 指纹如下，核对 `Signer #1 certificate SHA-256 digest` 时可忽略大小写。

```text
c47a504756b730eb9031110e7d5e6b523ccf67583d3dbe8a59d69d8e2fe66377
```

APK 文件的 SHA-256 随版本变化。签名证书用于识别发布者。公开版和调试版包名相同、签名不同，不能直接互相覆盖。卸载会清除本机应用数据。

### 自行构建 Release

在 `android` 目录执行 `.\gradlew.bat :app:testReleaseUnitTest :app:assembleRelease`。Release 启用 R8，输出 `app/build/outputs/apk/release/app-release-unsigned.apk`。安装前请使用自己的密钥签名。下面的示例假设密钥库在仓库外，`apksigner` 会交互式提示输入密码。

```powershell
apksigner sign --ks "$HOME\.android\my-release.p12" --out .\xm5-local.apk .\app\build\outputs\apk\release\app-release-unsigned.apk
apksigner verify --verbose --print-certs .\xm5-local.apk
```

请妥善备份自己的密钥，后续更新须使用匹配的签名。仓库和公开安装包均不包含发布私钥。

## Windows

推荐 64 位 Python 3.13。桌面端使用 PySide6、Windows Runtime 和系统音频接口。推荐从临时虚拟环境或新建的项目虚拟环境开始。

```powershell
Set-Location desktop
py -3.13 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements-window.txt
.\.venv\Scripts\python.exe -m unittest discover -s tests
.\.venv\Scripts\python.exe run_window.py
```

首次启动后在「连接」选中系统已配对的耳机。若希望从手机转接，请参考[双端配对](../desktop/WINDOWS.md#首次连接)。普通使用不需要运行开发用的 Web 控制台。

### 生成本地便携目录

```powershell
# 仍在 desktop 目录
.\.venv\Scripts\python.exe -m pip install pyinstaller==6.22.3
.\.venv\Scripts\python.exe -m PyInstaller "XM5 Connect.spec"
```

保留 `desktop/dist/XM5 Connect` 整个目录，包括 `_internal`。其中 `XM5 Connect.exe` 是入口。批处理脚本优先查找这个目录，其次使用项目虚拟环境。

## 设计原型

- [流体云布局](../design/mockup/fluid-cloud/index.html)可以从本地文件直接打开，四种配色与电量均为模拟状态。不会连接耳机。
- [双端 3D 原型](../design/mockup/index.html)需要通过本地 HTTP 服务打开，并通过 unpkg 加载 Three.js。只需提供 `design` 目录，避免把整个工作区暴露给本地服务。

```powershell
py -3.13 -m http.server 8000 --bind 127.0.0.1 --directory design
```

打开 [http://127.0.0.1:8000/mockup/](http://127.0.0.1:8000/mockup/)。按 Ctrl+C 停止服务。可选的模型对比页还需要开发者自行准备原始模型，详见[模型说明](../design/assets/CREDITS.md)。

## 验证范围

Android 0.7.7 的同一套 103 项单元测试在 Debug 和 Release 配置下均通过，Release 构建和 APK 签名校验通过。Windows 0.7.3 通过 62 项单元测试。另在 realme GT6 上验证了流体云返回应用、EQ 切换与回读，在 Windows 上验证了托盘唤出窗口和双端自动重连。其他系统、固件和蓝牙驱动的表现可能不同。
