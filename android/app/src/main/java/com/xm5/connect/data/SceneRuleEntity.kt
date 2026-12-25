package com.xm5.connect.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Local Room entity representing either an Adaptive Sound Control rule
 * (category = "ADAPTIVE") or a Scene-based Listening automation rule (category = "SCENE").
 */
@Entity(tableName = "scene_rules")
data class SceneRuleEntity(
    @PrimaryKey
    val id: String,
    val title: String,
    val category: String,
    val triggerType: String,
    val triggerValue: String,
    val triggerSummary: String,
    val actionSummary: String,
    val targetAmbientMode: String,
    val targetAmbientLevel: Int,
    val targetFocusOnVoice: Boolean,
    val targetEqPreset: String,
    val enableSpeakToChat: Boolean? = null,
    val autoPlayMedia: Boolean = false,
    val targetPackageName: String? = null,
    val enabled: Boolean = true,
    val priority: Int = 10
)
