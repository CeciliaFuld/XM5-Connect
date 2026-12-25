# 流体云实验记录

如何让耳机控制出现在系统胶囊里，展开一次就能操作？我们在 realme GT6（realme UI 7.0、Android 16、API 36）上对照了三种系统模板、两种自定义布局和多种图标组合。下面的图片仅截取 XM5 通知区域。

## 先区分三个位置

| 位置 | 由谁绘制 | XM5 Connect 0.7.7 |
| --- | --- | --- |
| 状态栏收起的胶囊 | 系统 | 左侧耳机与电量环，右侧只显示模式 |
| 第一次展开的面板 | 系统 | 标题显示准确电量，正文显示模式、EQ 和编码，两颗按钮负责切换 |
| 点击面板正文 | 应用可以绑定打开页面的操作 | 点标题或正文直接返回 XM5 Connect，保留原应用页面 |

点收起的胶囊时，系统负责展开面板。0.7.7 把面板正文绑定到应用主入口。实机点击标题后，原任务回到前台，仍只有一个主页面。降噪和 EQ 按钮各自发送操作指令，点按钮不打开应用。

「切换 EQ」按均衡器页面的排列顺序轮换，包含自建曲线。已隐藏或删除的预设会被跳过。当前项被隐藏时，从它的下一个可见项继续。没有其他可选项时保持原状。耳机快捷操作中的「循环切换 EQ 预设」使用相同规则。

## 从进度条到电量环

| 实机表现 | 早期进度模板 | 当前文字模板 |
| --- | --- | --- |
| 收起 | ![带白底的小图标](images/chip-before.png) | ![带电量环的透明耳机图](images/chip.png) |
| 展开 | ![导航样式的进度标记和重复耳机](images/panel-before.png) | ![当前的两项快捷操作](images/panel.png) |

- **图标。** 用星形替换通知小图标时，收起状态和展开右上角一起变化。仅提供透明的深色耳机素材，在这台设备上仍可能出现白底。最终在透明位图上绘制提亮的同色耳机与电量环，并将通知强调色设为黑色。20% 及以下用暖色。这个组合在本次实测中有效，系统内部如何决定衬底仍不明确。
- **进度。** 原来使用 [ProgressStyle](https://developer.android.com/reference/android/app/Notification.ProgressStyle) 表示电量，系统把进度点画成了导航箭头。替换跟踪图可更改这个标记。改用 BigTextStyle 后可直接去掉整条进度条，保留快捷按钮。
- **交互。** 0.7.5 仍绑定了应用内第二层控制卡。0.7.6 删除了该页面和预览入口，同时移除了正文的 `contentIntent`，因此点正文也无法回到应用。0.7.7 令正文直接启动 `MainActivity`，保留两个按钮各自的广播。实机确认点击标题会复用原任务，点 EQ 按钮能在面板内切换并收到耳机回读。
- **降级。** 只有显示电量环时才隐藏短文案里的百分比。未提供环的通知继续保留数字。其他品牌或版本的系统可能改变图标、长度、按钮位置或仅显示普通通知。

## 为什么没有直接把自定义布局放进去

对同一条通知制作副本，通过 [hasPromotableCharacteristics()](https://developer.android.com/reference/android/app/Notification#hasPromotableCharacteristics()) 检查实时通知资格。自定义布局副本只做本地检查。

| 配置 | 本机资格检查 |
| --- | --- |
| 标准样式、BigTextStyle、ProgressStyle | 各自通过 |
| 加入 setCustomContentView | 未通过 |
| 加入 setCustomBigContentView | 未通过 |

[Android 实时通知要求](https://developer.android.com/develop/ui/views/notifications/live-update)限定系统样式，厂商可以增加条件。资格检查通过也不保证出现在状态栏。本次另行核实通知具有 `PROMOTED_ONGOING` 标记，并在桌面实际点按。单元测试覆盖电量边界和不同模式，不能替代这一步。

## OPPO 的另一条接入路径

[泛在服务卡片](https://open.oppomobile.com/documentation/page/info?id=12965)提供胶囊、通知大胶囊、展开面板等形态，开发者用 OML 和模板允许的组件描述内容与交互。模板可以处理图片、文字、按钮和部分动效，对任意排版与实时 3D 没有公开保证。

[接入准备](https://open.oppomobile.com/documentation/page/info?id=13572)单独列出微信小程序和到店取餐的强调信息模板。这解释了为什么取餐卡片可以显示大图和号码。仅凭一张取餐卡片截图无法确定具体使用的渠道，也无法推断耳机应用能否复用该模板。

这台手机具备相应系统服务。[端侧意图共享](https://open.oppomobile.com/documentation/page/info?id=13558)仍要验证应用权限。按照 [OPPO 接入流程](https://open.oppomobile.com/documentation/page/info?id=13573)，首次接入涉及企业认证、服务确认、厂商提供的调试环境和联调验收。项目没有取得对应的耳机服务配置。现有 APK 只采用通用 Android 接口。

[仓库设计预览](../design/mockup/fluid-cloud/README.md)保留左侧约三分之一的耳机、右侧状态与两颗按钮，可独立打开验证配色与电量。没有将该预览打进客户端，也没有把取餐或导航服务用于耳机控制。

## 对照源码

- [通知样式与按钮](../android/app/src/main/java/com/xm5/connect/capsule/NativeLiveCapsuleManager.kt)
- [耳机缩略图与电量环](../android/app/src/main/java/com/xm5/connect/capsule/CapsuleArt.kt)
- [控制动作](../android/app/src/main/java/com/xm5/connect/capsule/CapsuleActionReceiver.kt)
- [短文案回归测试](../android/app/src/test/java/com/xm5/connect/capsule/CapsuleLabelTest.kt)
