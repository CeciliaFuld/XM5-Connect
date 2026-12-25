package com.xm5.connect.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xm5.connect.model.EqPreset
import com.xm5.connect.model.HeadphoneState
import com.xm5.connect.ui.model.EqLibrary
import com.xm5.connect.ui.model.Preset
import com.xm5.connect.ui.theme.Xm5Colors
import java.util.UUID

@Composable
internal fun eqName(state: HeadphoneState): String =
    EqLibrary.get(LocalContext.current).selected(state).name

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun PresetPicker(
    library: EqLibrary,
    selectedItem: Preset,
    curve: List<Int>,
    select: (EqPreset) -> Unit,
    applyLocal: (Preset) -> Unit
) {
    var menu by remember { mutableStateOf<Preset?>(null) }
    var editing by remember { mutableStateOf<Preset?>(null) }
    var confirmation by remember { mutableStateOf<Preset?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }

    fun edit(item: Preset? = null) {
        menu = null
        name = item?.name.orEmpty()
        editing = item ?: Preset(UUID.randomUUID().toString(), "", curve = curve)
    }

    if (selectedItem.hidden) StudioNote("当前 · ${selectedItem.name}")
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        library.entries.filterNot { it.hidden }.forEach { item ->
            val active = item == selectedItem
            Box {
                Text(item.name, Modifier.clip(CircleShape)
                    .background(if (active) Xm5Colors.SonyBlueSoft else Color.Transparent)
                    .border(1.dp, if (active) Xm5Colors.SonyBlue.copy(.4f) else Xm5Colors.CardBorder, CircleShape)
                    .semantics { selected = active }
                    .combinedClickable(role = Role.RadioButton, onLongClickLabel = "管理预设",
                        onLongClick = { menu = item }, onClick = {
                            if (item.builtin != null) {
                                library.mark(null)
                                select(item.builtin)
                            } else {
                                applyLocal(item)
                            }
                        })
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                    color = if (active) Xm5Colors.TextPrimary else Xm5Colors.TextSecondary,
                    fontSize = 12.sp, lineHeight = 17.sp)
                if (menu == item) {
                    StudioMenu(true, { menu = null }) {
                        Text(item.name, Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                            color = Xm5Colors.TextSecondary, fontSize = 13.sp, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        SettingDivider()
                        StudioAction(Icons.Rounded.Add, "另存当前曲线") { edit() }
                        StudioAction(Icons.Rounded.Edit, "重命名") { edit(item) }
                        if (item.builtin == null) {
                            StudioAction(Icons.Rounded.Sync, "用当前曲线更新") {
                                menu = null
                                deleting = false
                                confirmation = item
                            }
                            SettingDivider()
                            StudioAction(Icons.Rounded.DeleteOutline, "删除预设", danger = true) {
                                menu = null
                                deleting = true
                                confirmation = item
                            }
                        } else {
                            StudioAction(Icons.Rounded.VisibilityOff, "隐藏内置预设") {
                                menu = null
                                library.put(item.copy(hidden = true))
                            }
                        }
                        if (library.canRestore()) {
                            SettingDivider()
                            StudioAction(Icons.Rounded.Restore, "恢复内置预设和名称") {
                                menu = null
                                restoring = true
                            }
                        }
                    }
                }
            }
        }
        Text("＋ 添加", Modifier.clip(CircleShape).clickable { edit() }
            .padding(horizontal = 10.dp, vertical = 7.dp), color = Xm5Colors.SonyBlue,
            fontSize = 12.sp, lineHeight = 17.sp)
    }
    if (library.entries.none { !it.hidden }) {
        TextButton(onClick = { restoring = true }) { Text("恢复内置预设和名称") }
    }
    if (restoring) {
        AlertDialog(onDismissRequest = { restoring = false }, containerColor = Xm5Colors.CardSurface,
            title = { Text("恢复内置预设和名称？") },
            text = { Text("将显示全部内置预设并恢复原名。自建预设和耳机的 EQ 数值会保留。") },
            confirmButton = {
                TextButton(onClick = {
                    library.restore()
                    restoring = false
                }) { Text("恢复") }
            },
            dismissButton = { TextButton(onClick = { restoring = false }) { Text("取消") } })
    }

    editing?.let { item ->
        val adding = item.name.isEmpty()
        val current = if (adding) item else library.entries.find { it.id == item.id }
        val valid = current != null && library.valid(name.trim(), item.id)
        AlertDialog(onDismissRequest = { editing = null }, containerColor = Xm5Colors.CardSurface,
            title = { Text(if (adding) "添加预设" else "重命名") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text("预设名称") }, isError = name.isNotEmpty() && !valid,
                    supportingText = {
                        Text(when {
                            current == null -> "预设已从另一端删除"
                            name.isNotEmpty() && !valid -> "请填写 1–16 字且不重复的名称"
                            adding -> "调节后自动保存，应用时会更新耳机的手动槽位"
                            else -> "更改预设的显示名称"
                        })
                    })
            }, confirmButton = {
                TextButton(enabled = valid, onClick = {
                    val saved = current?.copy(name = name.trim()) ?: return@TextButton
                    library.put(saved)
                    if (adding) applyLocal(saved)
                    editing = null
                }) { Text("保存") }
            }, dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } })
    }
    confirmation?.let { item ->
        AlertDialog(onDismissRequest = { confirmation = null }, containerColor = Xm5Colors.CardSurface,
            title = { Text(if (deleting) "删除「${item.name}」？" else "用当前曲线替换「${item.name}」？") },
            confirmButton = {
                TextButton(onClick = {
                    val current = library.entries.find { it.id == item.id }
                    if (current == null) {
                        confirmation = null
                        return@TextButton
                    }
                    if (deleting) library.delete(current) else {
                        val updated = current.copy(curve = curve)
                        library.put(updated)
                        applyLocal(updated)
                    }
                    confirmation = null
                }) { Text(if (deleting) "删除" else "更新") }
            }, dismissButton = { TextButton(onClick = { confirmation = null }) { Text("取消") } })
    }
}
