# XM5 Connect

一副 Sony WH-1000XM5，一台电脑，一部手机。用任意一端切换降噪、调整 EQ、查看听歌报告，另一端也能看到耳机确认过的设置。

**[下载 Android 0.7.10 APK](https://github.com/Qsualified/XM5-Connect/releases/download/v0.7.10/XM5-Connect-0.7.10-arm64-v8a.apk)** · [安装说明](#下载与安装) · [发行说明与校验](https://github.com/Qsualified/XM5-Connect/releases/tag/v0.7.10) · [Windows 0.7.6 源码运行](docs/BUILD.md#windows) · [流体云研究](docs/FLUID_CLOUD.md)

Android 10 及以上 · ARM64 · 15.2 MiB。已安装 GitHub 公开版 0.7.6 或 0.7.7 的用户可以直接更新，无需卸载或重新配对。Windows 0.7.6 仅提供源码。

> [!IMPORTANT]
> **已装调试版的用户请保留旧版，先确认数据。** 公开版沿用 `com.xm5.connect`，使用独立签名，无法覆盖调试版或与其共存。卸载旧版会清除本地应用数据，听歌记录、电量历史和协同配对可能丢失。

<p align="center">
  <img src="docs/images/android.png" width="22%" alt="Android 我的设备页，耳机模型下方是降噪、电池、均衡器与媒体播放">
  &nbsp;
  <img src="docs/images/windows.png" width="72%" alt="Windows 均衡器页，中间展示耳罩特写，右边调节五段 EQ 与 Clear Bass">
</p>

<p align="center"><sub>界面设计示例，取自早期实机与桌面版本。当前系统胶囊实拍见下文。</sub></p>

XM5 Connect 是独立开发的非官方伴侣应用，面向 **WH-1000XM5**。两个客户端都可以独立使用。需要协同时，通过局域网配对，原有蓝牙音频连接继续由操作系统管理。

## 本次更新

- **双端连接**　切换音质后自动恢复设置连接。协同离线时，手机延长重试间隔，电脑在两次短连接掉线后让位。
- **听歌报告**　合并短暂中断的同曲记录和可确认的设备别名，增加手机封面来源，过滤 PotPlayer 视频。
- **Windows 0.7.6**　统一本机历史和配对目录。播报只临时降低识别到的音乐音量，保留游戏和通话音量。

## 能做什么

| 场景 | 操作 |
| --- | --- |
| 通勤时需要听清周围声音 | 在降噪、环境声和关闭之间切换，调节环境声等级与人声聚焦。电脑上也可以使用[全局快捷键](desktop/WINDOWS.md#快捷键)。 |
| 手机与电脑来回切换 | 已连接的一端负责和耳机通信。另一端可以读取状态、转发设置，必要时手动接管。 |
| 给不同音乐保存音色 | 调整五段均衡器和 Clear Bass，保存、重命名并同步自建预设。 |
| 电脑正在放音乐，手机收到通知 | 手机按规则筛选，电脑本地合成语音。播报期间暂时压低其他发声应用的音量，结束后恢复，保留手动调整。 |
| 回顾最近的收听 | 查看歌曲封面、播放时长、常听歌手和设备来源。按日期查看电量曲线和不同模式的耗电情况。 |
| 进会议、上班或回家 | 保存常用设置组合，用应用或时间条件触发场景。可用条件和执行时机取决于所在平台。 |

### 两端如何避免争抢耳机

蓝牙双连允许两台设备同时保持音频连接。耳机设置则尽量由一端负责。举例来说，电脑先连上并读到降噪状态后，解锁手机打开应用，手机会优先沿用电脑已有的控制连接。

- **电脑直连**时，手机发出设置请求，电脑向耳机写入并把回读同步回来。手机直连时方向相反。
- 切换网络后会重新发现已配对的设备。收到旧连接的延迟数据时，不把它当成新操作的成功确认。
- 两端无法通过局域网联系时，协同暂时不可用。此时可保留当前直连的一端，或手动接管。重新核对配对码前先检查网络和防火墙。

详见 [Windows 使用与双端协同](desktop/WINDOWS.md) 和 [Android 协同服务](android/app/src/main/java/com/xm5/connect/sync/LanSyncServer.kt)。

### 歌名与封面从哪里来

以 QQ 音乐为例。Android 从系统媒体会话获取曲目信息，Windows 将系统媒体会话与耳机上的音频播放进程匹配。播放器提供封面时优先使用。Windows 还可以根据本机 QQ 音乐缓存中的文件名建立索引，用歌名、歌手、专辑和曲长减少同名误配。无法确定时显示音符。

已配对的两端可以同步曲目记录和缩略图。切歌、蓝牙歌词、独占输出或缺失媒体信息都可能影响统计。**听歌报告**统计能识别的曲目，**耳机确认的播放时长**依据耳机播放状态，两者可能不同。详见[匹配与统计规则](desktop/WINDOWS.md#听歌报告)。

## 设计风格

两端共用一套耳机模型和四种配色。近黑色背景衬出耳罩轮廓，浅色标出当前选择，电量和可调整的数值留在视线容易找到的位置。

<p align="center">
  <img src="design/assets/BLACK.webp" width="20%" alt="黑色 WH-1000XM5">
  <img src="design/assets/PLATINUM_SILVER.webp" width="20%" alt="铂金银 WH-1000XM5">
  <img src="design/assets/MIDNIGHT_BLUE.webp" width="20%" alt="午夜蓝 WH-1000XM5">
  <img src="design/assets/SMOKY_PINK.webp" width="20%" alt="烟粉 WH-1000XM5">
</p>

手机把常用控件排在模型下方，方便单手操作。电脑把导航、模型、设置分成三栏，切换页面时镜头转向相应部位。关闭 3D 或设备无法正常渲染时，界面可使用同配色的静态图。机身配色由用户选择。

[设计规范](design/DESIGN.md) · [模型处理与署名](design/assets/CREDITS.md) · [原型与开发工具](docs/BUILD.md#设计原型)

## 实况胶囊与流体云

<p align="center">
  <img src="docs/images/chip.png" width="27%" alt="收起状态，左侧耳机和电量环，右侧降噪">
  &nbsp;&nbsp;
  <img src="docs/images/panel.png" width="56%" alt="第一次展开后的系统面板，带电量百分比、模式、EQ、编码和两个操作按钮">
</p>

在 realme GT6 的 Android 16 系统上，收起时用电量环给出大致余量，右边只显示模式。展开后显示准确百分比、EQ 和当前编码。**一次展开就能切换降噪或 EQ**。点标题或正文会回到原应用页面。若当前预设已隐藏，EQ 按钮会从它后面继续查找下一项。没有其他可见预设时，耳机保持原设置。

我们在同一台手机上分别替换小图标、进度标记和通知样式，检查系统是否真正把通知提升为实时通知。自定义普通布局和大布局均未通过这台设备的资格检查。现有版本使用 Android 标准模板，OPPO 专用卡片保留为仓库里的独立设计预览。其他系统可能只显示普通通知。

**[阅读完整实验记录、截图对比与 OPPO 接入条件](docs/FLUID_CLOUD.md)**

## 下载与安装

1. 在 Android 10 或更高版本的 ARM64 手机下载 [XM5 Connect 0.7.10](https://github.com/Qsualified/XM5-Connect/releases/download/v0.7.10/XM5-Connect-0.7.10-arm64-v8a.apk)。在 GitHub Release 页面手动下载时，选择名称以 `.apk` 结尾的文件。需要校验时可对照 [SHA256SUMS.txt](https://github.com/Qsualified/XM5-Connect/releases/download/v0.7.10/SHA256SUMS.txt)，[构建指南](docs/BUILD.md#校验公开版)列出了签名证书指纹。
2. 打开 APK，按系统提示安装。若系统询问是否允许该浏览器或文件管理器安装未知应用，可临时允许，安装完成后关闭这项权限。已有公开版时选择「更新」。若系统提示签名冲突，请保留原应用，先核对安装来源和签名。
3. 在系统蓝牙设置中配对 WH-1000XM5。打开 XM5 Connect，按提示授予蓝牙相关权限，选择耳机并等待状态回读。Android 12 及以上通常显示为「附近的设备」，Android 10 和 11 扫描时可能需要位置权限。
4. 听歌报告、通知播报和实况胶囊可按需开启。系统实况胶囊需要 Android 16 和厂商支持，具体表现见[流体云研究](docs/FLUID_CLOUD.md)。

### 连接电脑（可选）

Windows 端请[从源码运行](docs/BUILD.md#windows)。将两端接入可互访的局域网，打开手机「菜单 → 电脑协同」和电脑「同步」，发现设备或扫码后，在两端核对配对码。详见[双端连接说明](desktop/WINDOWS.md#首次连接)。

## 数据与适用范围

- 收听历史、电量记录和封面保存在本地。启用协同后，配对设备可以交换相关记录、缩略图、设置和场景。启用通知播报时，筛选后的朗读文字可能交给配对电脑处理。仅与可信设备配对。
- 手机的通知使用权可让应用读取通知和媒体会话。系统实时通知、兼容悬浮窗与可选的无障碍悬浮层是不同功能。普通耳机控制不要求开启所有选项。
- 已测试的组合包括 WH-1000XM5 固件 2.5.1、realme GT6 和 Windows。不同固件、蓝牙驱动、播放器与系统后台策略都会影响实际表现。显示“音质优先”并不保证当前使用 LDAC，请以实时回读为准。
- 本项目与 Sony、OPPO、realme、腾讯没有官方关联。耳机模型由 [Angelica_Andreasson](https://sketchfab.com/3d-models/sony-wh-1000xm5-6012e71450874d7594968a607d9fffce) 制作，按 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) 署名使用，模型经过减面、贴图优化和配色调整。模型许可范围及处理记录见[素材说明](design/assets/CREDITS.md)。

## 仓库导航

| 目录 | 内容 |
| --- | --- |
| [android/](android) | Kotlin、Jetpack Compose、Room、蓝牙协议和 Android 端服务 |
| [desktop/](desktop) | Python、PySide6、Qt Quick 3D、Windows 音频与协同客户端 |
| [design/](design) | GLB 模型、配色、设计规范和交互原型 |
| [docs/](docs) | 构建流程、兼容性实验和应用截图 |

## 许可证

项目原创部分采用 [MIT + NO CLAUDE（MITNC-1.0）](LICENSE)。该版本在 MIT 基础上增加了第 2 条限制，复制、修改或再分发前请阅读[许可全文](LICENSE)。[上游存档](https://github.com/the-shop/mitnc/blob/v1.1/versions/MITNC-1.0/LICENSE)保留了这一版本的条文。

耳机模型及其衍生素材按[素材署名说明](design/assets/CREDITS.md)使用。第三方依赖保留各自的许可证，Android 包内附有[依赖清单及声明](android/app/src/main/assets/third-party/NOTICE.txt)和 [Apache 2.0 正文](android/app/src/main/assets/third-party/Apache-2.0.txt)。
