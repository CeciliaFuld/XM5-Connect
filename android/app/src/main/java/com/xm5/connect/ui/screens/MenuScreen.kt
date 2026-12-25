package com.xm5.connect.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xm5.connect.ConnectMode
import com.xm5.connect.model.*
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.model.labelZh
import com.xm5.connect.ui.theme.Xm5Colors

@Composable
fun MenuScreen(
    state: HeadphoneState,
    protocolLogs: List<ProtocolLogEntry>,
    hasBluetoothPermission: Boolean,
    onSelectOperationMode: (OperationMode) -> Unit,
    onRequestBluetoothPermission: () -> Unit,
    onOpenDevicePicker: () -> Unit,
    onConnectQuick: () -> Unit,
    onDisconnect: () -> Unit,
    connectionMode: ConnectMode,
    onConnectionMode: (ConnectMode) -> Unit,
    onSelectColorway: (HeadphoneColorway) -> Unit,
    onOpenProtocolInspector: () -> Unit,
    onOpenGuide: () -> Unit,
    voiceEnabled: Boolean,
    capsuleRunning: Boolean,
    lanSyncRunning: Boolean,
    lanConnectedClients: Int,
    onOpenVoiceSettings: () -> Unit,
    onOpenDynamicCapsuleSettings: () -> Unit,
    onOpenLanSyncSettings: () -> Unit
) {
    val isConnected = state.connectionState == ConnectionState.CONNECTED
    val context = LocalContext.current
    val real = state.operationMode == OperationMode.REAL_BLUETOOTH
    val busy = state.connectionState == ConnectionState.CONNECTING || state.connectionState == ConnectionState.SCANNING
    Column(Modifier.fillMaxSize()) {
        StudioHeader("菜单")
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item("appearance") {
                SoundConnectCard {
                    StudioTitle("外观")
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp).selectableGroup()) {
                        HeadphoneColorway.entries.forEach { color ->
                            val active = state.colorway == color
                            Column(Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                                .selectable(active, role = Role.RadioButton) { onSelectColorway(color) }
                                .padding(vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.size(32.dp)
                                    .then(if (active) Modifier.border(1.5.dp, Xm5Colors.SonyBlue, CircleShape) else Modifier)
                                    .padding(4.dp).background(color.swatch(), CircleShape)
                                    .border(1.dp, Xm5Colors.TextPrimary.copy(.18f), CircleShape))
                                Text(color.labelZh(), Modifier.padding(top = 6.dp), fontSize = 12.sp,
                                    color = if (active) Xm5Colors.TextPrimary else Xm5Colors.TextSecondary)
                            }
                        }
                    }
                    HorizontalDivider(color = Xm5Colors.CardBorder)
                    ToggleLine("3D 模型", Xm5Colors.live) { Xm5Colors.enable3D(context, it) }
                    StudioNote("省电模式下显示静态图")
                }
            }
            item("connection") {
                SoundConnectCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        StudioTitleInline("连接")
                        StudioNote(state.connectionState.labelZh())
                    }
                    StudioSegments(OperationMode.entries, state.operationMode,
                        { if (it == OperationMode.DEMO) "模拟耳机" else "真机蓝牙" }, onSelectOperationMode)
                    if (real) {
                        Spacer(Modifier.height(14.dp))
                        StudioNote("连接方式")
                        StudioSegments(ConnectMode.entries, connectionMode,
                            { if (it == ConnectMode.OPEN) "打开时连接" else it.label }, onConnectionMode)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        if (real && !hasBluetoothPermission) {
                            Button(onClick = onRequestBluetoothPermission) { Text("允许蓝牙访问") }
                        } else {
                            TextButton(onClick = onOpenDevicePicker) { Text("选择已配对耳机") }
                            if (isConnected || busy) {
                                TextButton(onClick = onDisconnect) { Text("断开连接", color = Xm5Colors.DangerRed) }
                            } else {
                                Button(onClick = onConnectQuick) { Text("快速连接") }
                            }
                        }
                    }
                }
            }
            item("features") {
                SoundConnectCard(contentPadding = 0.dp) {
                    SettingRow("语音播报", if (voiceEnabled) "已开启" else "已关闭", onOpenVoiceSettings)
                    SettingDivider()
                    SettingRow("实况胶囊与流体云", if (capsuleRunning) "已开启" else "已关闭", onOpenDynamicCapsuleSettings)
                    SettingDivider()
                    SettingRow("电脑协同", if (lanSyncRunning) "已连接 $lanConnectedClients 台" else "未启动", onOpenLanSyncSettings)
                }
            }
            item("about") {
                SoundConnectCard(contentPadding = 0.dp) {
                    SettingRow("耳机指南", action = onOpenGuide)
                    SettingDivider()
                    SettingRow("协议调试台", "${protocolLogs.size} 条", onOpenProtocolInspector)
                }
                Text("XM5 Connect · ${context.packageManager.getPackageInfo(context.packageName, 0).versionName}",
                    Modifier.padding(top = 16.dp), color = Xm5Colors.TextSecondary, fontSize = 12.sp)
                StudioNote("模型改编自 Angelica_Andreasson 的 Sony wh 1000xm5 · CC BY 4.0")
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}
