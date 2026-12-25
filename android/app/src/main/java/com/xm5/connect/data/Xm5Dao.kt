package com.xm5.connect.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Room DAO for Phase 2 local listening analytics and Phase 3 local scene rules.
 */
@Dao
interface Xm5Dao {

    // --- Listening Sessions ---

    @Query("SELECT * FROM listening_sessions ORDER BY startTimeMs DESC")
    fun observeAllSessions(): Flow<List<ListeningSessionEntity>>

    @Query("SELECT * FROM listening_sessions ORDER BY startTimeMs DESC")
    suspend fun getAllSessions(): List<ListeningSessionEntity>

    @Query("SELECT COUNT(*) FROM listening_sessions")
    suspend fun getSessionCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: ListeningSessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSessions(sessions: List<ListeningSessionEntity>)

    @Query("SELECT id, endTimeMs FROM listening_sessions WHERE id IN (:ids)")
    suspend fun checkpointEnds(ids: List<String>): List<CheckpointEnd>

    @androidx.room.Transaction
    suspend fun mergeCheckpoints(records: List<ListeningSessionEntity>) {
        val ends = checkpointEnds(records.map { it.id }).associate { it.id to it.endTimeMs }
        val newer = records.filter { it.endTimeMs > (ends[it.id] ?: 0) }
        if (newer.isNotEmpty()) insertSessions(newer)
    }

    @Query("DELETE FROM listening_sessions")
    suspend fun clearAllSessions()

    @Query("DELETE FROM listening_sessions WHERE isSample = 1")
    suspend fun clearSampleSessions()

    // --- Scene Rules ---

    @Query("SELECT * FROM scene_rules ORDER BY priority ASC, id ASC")
    fun observeAllRules(): Flow<List<SceneRuleEntity>>

    @Query("SELECT * FROM scene_rules ORDER BY priority ASC, id ASC")
    suspend fun getAllRules(): List<SceneRuleEntity>

    @Query("SELECT COUNT(*) FROM scene_rules")
    suspend fun getRuleCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRule(rule: SceneRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRules(rules: List<SceneRuleEntity>)

    @Query("UPDATE scene_rules SET enabled = :enabled WHERE id = :ruleId")
    suspend fun updateRuleEnabled(ruleId: String, enabled: Boolean)

    @Query("DELETE FROM scene_rules WHERE id = :ruleId")
    suspend fun deleteRuleById(ruleId: String)

    @Query("DELETE FROM scene_rules")
    suspend fun clearAllRules()
}

data class CheckpointEnd(val id: String, val endTimeMs: Long)
