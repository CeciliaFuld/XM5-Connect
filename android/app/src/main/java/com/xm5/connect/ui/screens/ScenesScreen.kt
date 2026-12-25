package com.xm5.connect.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xm5.connect.data.SceneRuleEntity
import com.xm5.connect.model.AmbientSoundMode
import com.xm5.connect.model.EqPreset
import com.xm5.connect.rules.UserActivityState
import com.xm5.connect.ui.components.SoundConnectCard
import com.xm5.connect.ui.components.StatusPill
import com.xm5.connect.ui.model.EqLibrary
import com.xm5.connect.ui.model.Preset
import com.xm5.connect.ui.model.labelZh
import com.xm5.connect.ui.theme.Xm5Colors

@Composable
fun ScenesScreen(
    engineEnabled: Boolean,
    isPaused: Boolean,
    adaptiveActivity: UserActivityState,
    isManualOverride: Boolean,
    rules: List<SceneRuleEntity>,
    recentTriggers: List<String>,
    onSetEngineEnabled: (Boolean) -> Unit,
    onSetPaused: (Boolean) -> Unit,
    onSetActivityOverride: (UserActivityState?) -> Unit,
    onToggleRule: (String, Boolean) -> Unit,
    onTriggerScene: (String) -> Unit,
    onAddCustomRule: (
        name: String,
        triggerType: String,
        triggerParam: String,
        targetAmbientMode: AmbientSoundMode,
        targetAmbientLevel: Int,
        targetFocusOnVoice: Boolean,
        targetEqPreset: String
    ) -> Unit,
    onChangeRuleEq: (String, String) -> Unit,
    onMoveRule: (String, Int) -> Unit,
    onDeleteRule: (String) -> Unit,
    onExportRulesJson: () -> String,
    onResetDefaultRules: () -> Unit
) {
    val adaptiveRules = remember(rules) { rules.filter { it.category == "ADAPTIVE" } }
    val sceneRules = remember(rules) { rules.filter { it.category != "ADAPTIVE" } }
    val matchedAdaptiveRule = remember(adaptiveRules, adaptiveActivity) {
        adaptiveRules.firstOrNull { it.enabled && it.triggerValue == adaptiveActivity.name }
    }

    var exportedJson by remember { mutableStateOf<String?>(null) }
    var copiedNotice by remember { mutableStateOf(false) }
    var showCreateRuleDialog by remember { mutableStateOf(false) }
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Xm5Colors.Background)
    ) {
        StudioHeader("场景", when {
            !engineEnabled -> "规则已停用"
            isPaused -> "规则已暂停"
            else -> "规则运行中"
        })

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Adaptive Sound Control Live Card
            item(key = "adaptive_live_card") {
                SoundConnectCard {
                    ToggleLine("自适应声音控制", engineEnabled, onSetEngineEnabled)
                    StudioNote("${adaptiveActivity.labelZh} · ${if (isManualOverride) "手动模拟" else "自动检测"}")
                    StudioSegments(UserActivityState.entries, adaptiveActivity, { it.shortTitleZh }) {
                        onSetActivityOverride(it)
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(matchedAdaptiveRule?.title ?: "${adaptiveActivity.shortTitleZh}动作映射",
                        style = MaterialTheme.typography.titleSmall)
                    StudioNote(if (matchedAdaptiveRule != null) sceneSummary(matchedAdaptiveRule) else "当前活动未启用规则")
                    if (isManualOverride) {
                        TextButton(onClick = { onSetActivityOverride(null) }) { Text("恢复自动检测") }
                    }
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = Xm5Colors.CardBorder)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { onSetPaused(!isPaused) }) {
                            Text(if (isPaused) "恢复规则" else "暂停规则")
                        }
                        TextButton(onClick = { copiedNotice = false; exportedJson = onExportRulesJson() }) {
                            Text("导出 JSON")
                        }
                    }
                }
            }

            item(key = "scene_rules_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, start = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "共享场景",
                        style = MaterialTheme.typography.labelLarge,
                        color = Xm5Colors.TextSecondary
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { showCreateRuleDialog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp), tint = Xm5Colors.SonyBlue)
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("新建规则", style = MaterialTheme.typography.labelSmall, color = Xm5Colors.SonyBlue)
                        }
                        TextButton(
                            onClick = onResetDefaultRules,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(14.dp), tint = Xm5Colors.TextSecondary)
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("重置默认", style = MaterialTheme.typography.labelSmall, color = Xm5Colors.TextSecondary)
                        }
                    }
                }
            }

            items(sceneRules, key = { it.id }) { rule ->
                SceneRuleCard(
                    rule = rule,
                    canDelete = rule.id.startsWith("custom_"),
                    onToggle = { onToggleRule(rule.id, it) },
                    onTriggerNow = { onTriggerScene(rule.id) },
                    onChangeEq = { onChangeRuleEq(rule.id, it) },
                    onMove = { onMoveRule(rule.id, it) },
                    onDelete = { onDeleteRule(rule.id) }
                )
            }

            // Adaptive rules list
            if (adaptiveRules.isNotEmpty()) {
                item(key = "adaptive_rules_header") {
                    Text(
                        text = "活动状态映射",
                        style = MaterialTheme.typography.labelLarge,
                        color = Xm5Colors.TextSecondary,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                    )
                }
                items(adaptiveRules, key = { it.id }) { rule ->
                    SceneRuleCard(
                        rule = rule,
                        canDelete = rule.id.startsWith("custom_"),
                        onToggle = { onToggleRule(rule.id, it) },
                        onTriggerNow = { onTriggerScene(rule.id) },
                        onChangeEq = { onChangeRuleEq(rule.id, it) },
                        onMove = { onMoveRule(rule.id, it) },
                        onDelete = { onDeleteRule(rule.id) }
                    )
                }
            }

            // Recent trigger execution history
            if (recentTriggers.isNotEmpty()) {
                item(key = "recent_triggers_card") {
                    SoundConnectCard(contentPadding = 0.dp) {
                        SettingFold("最近触发", "${recentTriggers.size} 条") {
                            recentTriggers.take(5).forEach { StudioNote(it) }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }

    // Export Rules JSON Dialog
    val jsonToShow = exportedJson
    if (jsonToShow != null) {
        AlertDialog(
            onDismissRequest = { exportedJson = null },
            containerColor = Xm5Colors.CardSurface,
            title = {
                Text("本地规则配置 JSON", style = MaterialTheme.typography.titleLarge, color = Xm5Colors.TextPrimary)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (copiedNotice) {
                        StatusPill(text = "已复制到剪贴板", accentColor = Xm5Colors.HealthyGreen)
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Xm5Colors.Background,
                        border = BorderStroke(1.dp, Xm5Colors.Divider)
                    ) {
                        Text(
                            text = jsonToShow,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            ),
                            color = Xm5Colors.TextPrimary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(260.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        clipboard.setText(AnnotatedString(jsonToShow))
                        copiedNotice = true
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Xm5Colors.SonyBlue)
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("复制 JSON", color = Xm5Colors.Background)
                }
            },
            dismissButton = {
                TextButton(onClick = { exportedJson = null }) {
                    Text("关闭", color = Xm5Colors.TextSecondary)
                }
            }
        )
    }
    // Create Custom Rule Dialog
    if (showCreateRuleDialog) {
        CreateCustomRuleDialog(
            onDismiss = { showCreateRuleDialog = false },
            onConfirm = { name, triggerType, triggerParam, mode, level, focusVoice, eq ->
                onAddCustomRule(name, triggerType, triggerParam, mode, level, focusVoice, eq)
                showCreateRuleDialog = false
            }
        )
    }
}

@Composable
private fun CreateCustomRuleDialog(
    onDismiss: () -> Unit,
    onConfirm: (
        name: String,
        triggerType: String,
        triggerParam: String,
        mode: AmbientSoundMode,
        level: Int,
        focusVoice: Boolean,
        eq: String
    ) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var triggerType by remember { mutableStateOf("MANUAL") }
    var activity by remember { mutableStateOf(UserActivityState.STILL) }
    var targetMode by remember { mutableStateOf(AmbientSoundMode.NOISE_CANCELING) }
    val choices = EqLibrary.get(LocalContext.current).entries.filterNot { it.hidden }
    var targetEq by remember { mutableStateOf(
        (choices.find { it.builtin == EqPreset.RELAXED } ?: choices.firstOrNull())?.id.orEmpty()
    ) }
    val triggerOptions = listOf("MANUAL" to "手动应用", "ACTIVITY" to "活动状态")

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Xm5Colors.CardSurface,
        title = {
            Text("新建自定义场景规则", style = MaterialTheme.typography.titleLarge, color = Xm5Colors.TextPrimary)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("规则名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("触发类型", style = MaterialTheme.typography.labelMedium, color = Xm5Colors.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    triggerOptions.forEach { (code, label) ->
                        FilterChip(
                            selected = triggerType == code,
                            onClick = { triggerType = code },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Xm5Colors.SonyBlue,
                                selectedLabelColor = Xm5Colors.Background,
                                containerColor = Xm5Colors.InactiveCircle,
                                labelColor = Xm5Colors.TextSecondary
                            ),
                            border = null
                        )
                    }
                }
                if (triggerType == "ACTIVITY") {
                    StudioSegments(UserActivityState.entries, activity, { it.shortTitleZh }) { activity = it }
                    StudioNote("同一活动只执行优先级最高的已启用规则")
                }
                Text("目标降噪模式", style = MaterialTheme.typography.labelMedium, color = Xm5Colors.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AmbientSoundMode.entries.forEach { mode ->
                        FilterChip(
                            selected = targetMode == mode,
                            onClick = { targetMode = mode },
                            label = { Text(mode.labelZh()) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Xm5Colors.SonyBlue,
                                selectedLabelColor = Xm5Colors.Background,
                                containerColor = Xm5Colors.InactiveCircle,
                                labelColor = Xm5Colors.TextSecondary
                            ),
                            border = null
                        )
                    }
                }
                Text("目标 EQ 预设", style = MaterialTheme.typography.labelMedium, color = Xm5Colors.TextSecondary)
                SceneEqPicker(choices, targetEq) { targetEq = it }
            }
        },
        confirmButton = {
            Button(
                enabled = choices.any { it.id == targetEq },
                onClick = {
                    val trimmedName = name.trim().ifBlank { "自定义场景" }
                    val lvl = if (targetMode == AmbientSoundMode.AMBIENT_SOUND) 12 else 0
                    val condition = if (triggerType == "ACTIVITY") activity.name else ""
                    onConfirm(trimmedName, triggerType, condition, targetMode, lvl, false, targetEq)
                },
                colors = ButtonDefaults.buttonColors(containerColor = Xm5Colors.SonyBlue)
            ) {
                Text("保存规则", color = Xm5Colors.Background)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = Xm5Colors.TextSecondary)
            }
        }
    )
}

@Composable
private fun SceneEqPicker(choices: List<Preset>, selected: String, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = choices.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(), border = BorderStroke(1.dp, Xm5Colors.CardBorder)) {
            Text(choices.find { it.id == selected }?.name ?: "请选择 EQ 预设", color = Xm5Colors.TextPrimary)
            Spacer(Modifier.weight(1f))
            Icon(Icons.Rounded.ExpandMore, "选择预设", tint = Xm5Colors.TextSecondary)
        }
        StudioMenu(expanded, { expanded = false }) {
            choices.forEach { item ->
                DropdownMenuItem(
                    text = {
                        Text(item.name, color = if (item.id == selected) Xm5Colors.SonyBlue else Xm5Colors.TextPrimary)
                    },
                    onClick = { expanded = false; select(item.id) }
                )
            }
        }
    }
}

@Composable
private fun sceneSummary(rule: SceneRuleEntity): String {
    val entries = EqLibrary.get(LocalContext.current).entries
    val preset = entries.find { it.id == rule.targetEqPreset } ?: return "EQ 预设不可用，请重新选择"
    val mode = AmbientSoundMode.entries.find { it.name == rule.targetAmbientMode }
    return buildList {
        if (mode == AmbientSoundMode.AMBIENT_SOUND) {
            add("环境声 ${rule.targetAmbientLevel.coerceIn(1, 20)}")
            if (rule.targetFocusOnVoice) add("人声聚焦")
        } else if (mode != null) {
            add(mode.labelZh())
        }
        add("EQ ${preset.name}")
        rule.enableSpeakToChat?.let { add(if (it) "开启智能免摘" else "关闭智能免摘") }
        if (rule.autoPlayMedia) add("自动播放")
    }.joinToString(" · ")
}

@Composable
private fun SceneRuleCard(
    rule: SceneRuleEntity,
    canDelete: Boolean,
    onToggle: (Boolean) -> Unit,
    onTriggerNow: () -> Unit,
    onChangeEq: (String) -> Unit,
    onMove: (Int) -> Unit,
    onDelete: () -> Unit
) {
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(rule.id) { mutableStateOf(false) }
    SoundConnectCard(onClick = { expanded = !expanded }, contentPadding = 16.dp) {
        ToggleLine(rule.title, rule.enabled, onToggle)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                StudioNote(rule.triggerSummary.removePrefix("场景："))
                StudioNote(sceneSummary(rule))
            }
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                if (expanded) "收起操作" else "管理规则", tint = Xm5Colors.TextMuted)
        }
        if (!expanded) return@SoundConnectCard
        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = Xm5Colors.CardBorder)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("优先级 ${rule.priority}", Modifier.weight(1f), color = Xm5Colors.TextSecondary, fontSize = 12.sp)
            TextButton(onClick = { onMove(-1) }) { Text("上移") }
            TextButton(onClick = { onMove(1) }) { Text("下移") }
            if (canDelete) {
                IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, "删除规则", tint = Xm5Colors.DangerRed)
                }
            }
        }
        val presets = EqLibrary.get(LocalContext.current).entries
        SceneEqPicker(presets.filter { !it.hidden || it.id == rule.targetEqPreset }, rule.targetEqPreset, onChangeEq)
        OutlinedButton(onClick = onTriggerNow, enabled = presets.any { it.id == rule.targetEqPreset },
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, Xm5Colors.CardBorder)) {
            Text("立即应用")
        }
    }
}
