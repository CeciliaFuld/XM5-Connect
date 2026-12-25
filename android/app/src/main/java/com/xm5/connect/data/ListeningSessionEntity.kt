package com.xm5.connect.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Local Room record of a single WH-1000XM5 listening session.
 * Stored purely on-device (no Sony cloud upload); can also be synced over LAN with the PC companion.
 */
@Entity(tableName = "listening_sessions")
data class ListeningSessionEntity(
    @PrimaryKey
    val id: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val durationMinutes: Int,
    val ambientMode: String,
    val ambientLevel: Int = 0,
    val eqPreset: String,
    val codec: String,
    val averageVolumePercent: Int,
    val sourceApp: String,
    val sourceDevice: String = "PHONE",
    val multipointUsed: Boolean = false,
    val isSample: Boolean = false,
    // Old sessions have no headset identity or observed playback evidence.
    val headsetAddress: String? = null,
    val batteryLevel: Int? = null,
    val charging: Boolean? = null,
    val playing: Boolean? = null,
    @androidx.room.ColumnInfo(defaultValue = "'PHONE'")
    val origin: String = "PHONE",
    @androidx.room.ColumnInfo(defaultValue = "0")
    val offsetMs: Long = 0
)

internal val ListeningSessionEntity.isExample: Boolean
    get() = isSample || id.startsWith("sample_") || sourceApp == "XM5 演示会话"

internal val ListeningSessionEntity.isListeningRecord: Boolean
    get() = !isExample && if (headsetAddress != null) playing == true else !id.startsWith("live_")
