package com.xm5.connect.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.HeadphoneColorway
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.model.PairedBluetoothDevice
import com.xm5.connect.model.ShortcutCardId
import com.xm5.connect.model.SpeakToChatDuration
import com.xm5.connect.model.SpeakToChatSensitivity
import com.xm5.connect.ui.components.SoundConnectSwitch
import com.xm5.connect.ui.components.StatusPill
import com.xm5.connect.ui.components.HeadsetStage
import com.xm5.connect.ui.components.Shot
import com.xm5.connect.ui.model.labelZh
import com.xm5.connect.ui.theme.Xm5Colors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerDetailSheet(
    state: HeadphoneState,
    onDismiss: () -> Unit,
    onSelectPreset: (EqPreset) -> Unit,
    onUpdateCustomEq: (List<Int>, Int, Boolean) -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true),
        containerColor = Xm5Colors.Background) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            HeadsetStage(state, Shot.EQ, Modifier.fillMaxWidth().height(240.dp))
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                EqualizerPanel(state, onSelectPreset, onUpdateCustomEq)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeakToChatDetailSheet(
    state: HeadphoneState,
    onDismiss: () -> Unit,
    onUpdate: (Boolean, SpeakToChatSensitivity, SpeakToChatDuration) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Xm5Colors.CardSurface,
        contentColor = Xm5Colors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "智能免摘",
                        style = MaterialTheme.typography.titleLarge,
                        color = Xm5Colors.TextPrimary
                    )
                    Text(
                        text = "说话时暂停播放并开启环境声",
                        style = MaterialTheme.typography.bodySmall,
                        color = Xm5Colors.TextSecondary
                    )
                }
                SoundConnectSwitch(
                    checked = state.speakToChatEnabled,
                    onCheckedChange = { enabled ->
                        onUpdate(enabled, state.speakToChatSensitivity, state.speakToChatDuration)
                    }
                )
            }

            HorizontalDivider(color = Xm5Colors.Divider)

            Text(
                text = "语音检测灵敏度",
                style = MaterialTheme.typography.titleSmall,
                color = Xm5Colors.TextPrimary
            )
            StudioSegments(SpeakToChatSensitivity.entries, state.speakToChatSensitivity,
                { it.labelZh() }) { sensitivity ->
                onUpdate(state.speakToChatEnabled, sensitivity, state.speakToChatDuration)
            }

            Text(
                text = "自动结束时间",
                style = MaterialTheme.typography.titleSmall,
                color = Xm5Colors.TextPrimary
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SpeakToChatDuration.entries.forEach { duration ->
                    val selected = state.speakToChatDuration == duration
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                onUpdate(state.speakToChatEnabled, state.speakToChatSensitivity, duration)
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) Xm5Colors.SonyBlueSoft else Xm5Colors.CardSurfaceElevated,
                        border = BorderStroke(
                            1.dp,
                            if (selected) Xm5Colors.SonyBlue else Xm5Colors.CardBorder
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = duration.labelZh(),
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (selected) Xm5Colors.TextPrimary else Xm5Colors.TextSecondary
                            )
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "已选中",
                                    tint = Xm5Colors.SonyBlue,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditShortcutsSheet(
    shortcutOrder: List<ShortcutCardId>,
    hiddenShortcuts: Set<ShortcutCardId>,
    onToggleVisibility: (ShortcutCardId) -> Unit,
    onMoveUp: (ShortcutCardId) -> Unit,
    onMoveDown: (ShortcutCardId) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Xm5Colors.CardSurface,
        contentColor = Xm5Colors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "编辑快捷方式",
                        style = MaterialTheme.typography.titleLarge,
                        color = Xm5Colors.TextPrimary
                    )
                    Text(
                        text = "自定义「我的设备」首页卡片的显示与排序",
                        style = MaterialTheme.typography.bodySmall,
                        color = Xm5Colors.TextSecondary
                    )
                }
                TextButton(onClick = onReset) {
                    Text("恢复默认", color = Xm5Colors.SonyBlue)
                }
            }

            shortcutOrder.forEachIndexed { idx, cardId ->
                val visible = cardId !in hiddenShortcuts
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Xm5Colors.CardSurfaceElevated,
                    border = BorderStroke(1.dp, Xm5Colors.CardBorder)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cardId.labelZh(),
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (visible) Xm5Colors.TextPrimary else Xm5Colors.TextMuted
                            )
                            Text(
                                text = if (visible) "已显示在首页" else "已隐藏",
                                style = MaterialTheme.typography.bodySmall,
                                color = Xm5Colors.TextSecondary
                            )
                        }
                        IconButton(
                            onClick = { onMoveUp(cardId) },
                            enabled = idx > 0
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowUpward,
                                contentDescription = "上移",
                                tint = if (idx > 0) Xm5Colors.TextPrimary else Xm5Colors.TextMuted
                            )
                        }
                        IconButton(
                            onClick = { onMoveDown(cardId) },
                            enabled = idx < shortcutOrder.lastIndex
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowDownward,
                                contentDescription = "下移",
                                tint = if (idx < shortcutOrder.lastIndex) Xm5Colors.TextPrimary else Xm5Colors.TextMuted
                            )
                        }
                        SoundConnectSwitch(
                            checked = visible,
                            onCheckedChange = { onToggleVisibility(cardId) }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairedDevicePickerSheet(
    pairedDevices: List<PairedBluetoothDevice>,
    hasBluetoothPermission: Boolean,
    onRequestPermission: () -> Unit,
    onRefresh: () -> Unit,
    onSelectDevice: (PairedBluetoothDevice) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Xm5Colors.CardSurface,
        contentColor = Xm5Colors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "选择已配对蓝牙耳机",
                        style = MaterialTheme.typography.titleLarge,
                        color = Xm5Colors.TextPrimary
                    )
                    Text(
                        text = "请先在系统蓝牙中配对 WH-1000XM5，并关闭官方 Sound Connect",
                        style = MaterialTheme.typography.bodySmall,
                        color = Xm5Colors.TextSecondary
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "刷新设备列表",
                        tint = Xm5Colors.SonyBlue
                    )
                }
            }

            if (!hasBluetoothPermission) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Xm5Colors.WarningAmberSoft,
                    border = BorderStroke(1.dp, Xm5Colors.WarningAmber.copy(alpha = 0.5f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Security,
                                contentDescription = null,
                                tint = Xm5Colors.WarningAmber
                            )
                            Text(
                                text = "需要附近设备（蓝牙连接）权限",
                                style = MaterialTheme.typography.titleSmall,
                                color = Xm5Colors.WarningAmber
                            )
                        }
                        Text(
                            text = "Android 12+ 访问已配对蓝牙设备并建立 RFCOMM 控制通道需要授予 BLUETOOTH_CONNECT 与 BLUETOOTH_SCAN 权限。",
                            style = MaterialTheme.typography.bodySmall,
                            color = Xm5Colors.TextPrimary
                        )
                        Button(
                            onClick = onRequestPermission,
                            colors = ButtonDefaults.buttonColors(containerColor = Xm5Colors.SonyBlue)
                        ) {
                            Text("立即授予蓝牙权限")
                        }
                    }
                }
            } else if (pairedDevices.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Xm5Colors.CardSurfaceElevated,
                    border = BorderStroke(1.dp, Xm5Colors.CardBorder)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bluetooth,
                            contentDescription = null,
                            tint = Xm5Colors.TextSecondary,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = "未读取到已配对蓝牙设备",
                            style = MaterialTheme.typography.titleSmall,
                            color = Xm5Colors.TextPrimary
                        )
                        Text(
                            text = "请确认手机蓝牙已开启，或点击右上角刷新列表。",
                            style = MaterialTheme.typography.bodySmall,
                            color = Xm5Colors.TextSecondary
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pairedDevices.forEach { device ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onSelectDevice(device) },
                            shape = RoundedCornerShape(14.dp),
                            color = if (device.isLikelyXm5) Xm5Colors.SonyBlueSoft else Xm5Colors.CardSurfaceElevated,
                            border = BorderStroke(
                                1.dp,
                                if (device.isLikelyXm5) Xm5Colors.SonyBlue else Xm5Colors.CardBorder
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Headphones,
                                    contentDescription = null,
                                    tint = if (device.isLikelyXm5) Xm5Colors.SonyBlue else Xm5Colors.TextSecondary
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = device.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = Xm5Colors.TextPrimary
                                        )
                                        if (device.isLikelyXm5) {
                                            StatusPill(text = "推荐 XM5", accentColor = Xm5Colors.SonyBlue)
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = device.address,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Xm5Colors.TextSecondary
                                    )
                                }
                                Text(
                                    text = "连接",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Xm5Colors.SonyBlue
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ColorwayPickerDialog(
    currentColorway: HeadphoneColorway,
    onSelect: (HeadphoneColorway) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Xm5Colors.CardSurface,
        title = {
            Text(
                text = "切换 WH-1000XM5 配色",
                style = MaterialTheme.typography.titleLarge,
                color = Xm5Colors.TextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HeadphoneColorway.entries.forEach { colorway ->
                    val swatch = colorway.swatch()
                    val selected = colorway == currentColorway
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                onSelect(colorway)
                                onDismiss()
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) Xm5Colors.SonyBlueSoft else Xm5Colors.CardSurfaceElevated,
                        border = BorderStroke(
                            1.dp,
                            if (selected) Xm5Colors.SonyBlue else Xm5Colors.CardBorder
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = colorway.labelZh(),
                                style = MaterialTheme.typography.bodyLarge,
                                color = Xm5Colors.TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "当前配色",
                                    tint = Xm5Colors.SonyBlue
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = Xm5Colors.SonyBlue)
            }
        }
    )
}

@Composable
fun PowerOffConfirmDialog(
    deviceName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Xm5Colors.CardSurface,
        icon = {
            Icon(
                imageVector = Icons.Rounded.PowerSettingsNew,
                contentDescription = null,
                tint = Xm5Colors.DangerRed,
                modifier = Modifier.size(28.dp)
            )
        },
        title = {
            Text(
                text = "关闭耳机电源？",
                style = MaterialTheme.typography.titleLarge,
                color = Xm5Colors.TextPrimary
            )
        },
        text = {
            Text(
                text = "将向 $deviceName 发送安全 V2 关机指令，耳机随后会断开蓝牙连接。",
                style = MaterialTheme.typography.bodyMedium,
                color = Xm5Colors.TextSecondary
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = Xm5Colors.DangerRed)
            ) {
                Text("确认关机", color = Color.White)
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                border = BorderStroke(1.dp, Xm5Colors.CardBorder)
            ) {
                Text("取消", color = Xm5Colors.TextPrimary)
            }
        }
    )
}
