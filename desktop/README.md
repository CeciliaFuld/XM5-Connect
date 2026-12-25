# Windows 客户端

主入口是 [run_window.py](run_window.py)。[安装依赖、执行测试和打包](../docs/BUILD.md#windows)后，在「连接」选择已配对的 WH-1000XM5，或在「同步」连接已获授权的手机。

- [操作指南、快捷键与媒体功能](WINDOWS.md)
- [蓝牙控制](xm5_desktop/bt_client.py) · [局域网协同](xm5_desktop/companion.py)
- [曲目与封面](xm5_desktop/artwork.py) · [播报与音量恢复](xm5_desktop/windows_audio.py)

## 开发用演示

[run_desktop.py](run_desktop.py) 保留旧的命令行与 Web 演示。它使用独立的 [requirements.txt](requirements.txt)。在 desktop 目录下创建好虚拟环境后，可运行以下命令。

```powershell
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe run_desktop.py serve --demo
```

演示使用模拟耳机数据。日常连接和配对请使用桌面图形客户端。
