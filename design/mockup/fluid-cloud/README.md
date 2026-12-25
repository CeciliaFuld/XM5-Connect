# XM5 Connect 流体云目标布局

[打开离线交互预览](index.html)。直接用浏览器打开文件即可。预览只读取仓库中四张耳机渲染图，初始电量和模式均为模拟值。点击胶囊收放面板，按钮切换模式与 EQ，配色与电量可调。它不会操作耳机或发送网络请求。

## 设计与发布范围

| 区域 | 目标布局 | Android 0.7.7 |
| --- | --- | --- |
| 收起 | 左边同配色耳机和电量环，右边只显示模式 | realme 原生胶囊已实现。有电量环时省略数字，其他通知保留百分比 |
| 首次展开 | 左图占约 34%，右上显示型号、编码、EQ 和电量环，右下两颗按钮 | 系统排版。左侧为小图，标题带百分比，右上角为图标环，底部为降噪和 EQ 操作 |
| 点标题或正文 | 不打开第二层 | 直接回到应用原页面。底部两个按钮在系统面板里切换降噪和 EQ |

低电量阈值为 20%。0% 仍保留底环，100% 满环。当前模拟器使用静态三维渲染图，真实平台能否显示动画需按其开放组件确定。正式版没有加入 OPPO 专用模板、调试开关、厂商 SDK 或服务凭据。Android 构建只从 design/assets 取指定资源，本目录不参与打包。

## OPPO 接入核对 · 2026-12-25

### 设备和应用

在 realme GT6 / RMX3800、realme UI 7.0、Android 16 上，只读核对到系统装有 com.oplus.pantanal.ums，且 com.coloros.sceneservice 注册了 IntelligentIntent。Android 工程中未找到 XM5 对应的 OPPO 服务配置、UPK 工程或已分配的模板标识。手机具备接收能力，应用授权仍需独立确认。未用空请求或他人场景试探授权，也未更换或清除系统服务。

### 两种接入方式

1. **泛在服务卡片开发。** [OPPO 流体云卡片](https://open.oppomobile.com/documentation/page/info?id=12965)描述了 Pantanal DevStudio 工程、UPK、OML 和组件事件。胶囊、大胶囊、展开面板分别由 notification_sm、notification_md、notification_lg 表示。可优先评估 capsule 和 graphic 模板，按模板允许的图片、文字、按钮及动效组件映射。模板不支持用 CSS 任意排版。此 HTML 用于交互评审，不是可以直接发布的 OML。
2. **厂商意图共享。** [OPPO 接入准备](https://open.oppomobile.com/documentation/page/info?id=13572)要求首次接入完成企业认证，再与 OPPO 确认服务、包名、场景和模板。耳机状态来源于本机，可优先评估端侧方案。[端侧文档](https://open.oppomobile.com/documentation/page/info?id=13558)说明了 IntelligentIntent 的 shareIntent 调用及应用权限。文档的无权限和过期代码为 10101001、10101002，这些是文档定义，不是本机调用结果。服务的业务字段、标识与生命周期均应以实际分配结果为准。该接口传递业务数据，不能直接提交任意 Android 布局。

[接入流程](https://open.oppomobile.com/documentation/page/info?id=13573)与[环境搭建](https://open.oppomobile.com/documentation/page/info?id=13590)还要求 OPPO 侧提供联调环境，双方验收并发布。公开资料未确认对个人应用开放常驻耳机控制、自由布局或在系统面板运行实时 3D。泛在卡片文档中的 IDE 调试能力也不能代替正式上架资格。

### 取餐场景和耳机的区别

接入准备中明确列出了是否使用微信小程序、到店取餐的强调信息模板以及可展示大图的模板。[OPPO 服务里程碑](https://open.oppomobile.com/documentation/page/info?id=13568)还为取餐提供了制作、待领取等状态。小程序使用厂商服务是合理解释，但单凭取餐卡截图无法确认该订单的来源。耳机不应借用取餐、导航等场景的服务标识。

### 具备接入条件后需要核对

- 请 OPPO 确认 com.xm5.connect 的本地耳机连接场景、长时更新限制、流体云模板、双按钮事件能力及 realme 机型支持。若仅支持字段填充，按实际模板确定大图区域。
- 在官方联调环境以本应用的服务配置测试。电量来源为真实回读，EQ 未回读时隐藏相应动作。断开连接时销卡，避免短时网络抖动导致两端争抢控制。
- 验收首次展开、锁屏、四配色、0/20/100% 电量和断连恢复。正式启用前，验证降级时仅保留一条 [Android 实时通知](https://developer.android.com/develop/ui/views/notifications/live-update)，避免两套面板同时出现。
