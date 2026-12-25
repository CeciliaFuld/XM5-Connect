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

`./gradlew :app:assembleRelease` 可构建启用 R8 的版本。仓库里的本地 Release 配置仍使用开发机调试签名，不包含签名密钥。公开分发前需要配置自己的正式签名。覆盖旧版要求签名匹配，若不匹配，请先保留原安装和应用数据，避免直接卸载造成历史记录丢失。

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

首次公开的源码快照通过 Android 100 项单元测试及 Debug、Release 构建，Windows 通过 61 项单元测试。验证使用已有的本机依赖缓存与 Windows 虚拟环境，未在全新 Windows 系统上安装便携版。测试无法代替不同固件、蓝牙驱动和 Android 后台策略下的实机验证。
