package com.example.autodiagnostic.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.autodiagnostic.data.local.entity.DiagnosticResultEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DiagnosticResultDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(result: DiagnosticResultEntity)

    @Update
    suspend fun update(result: DiagnosticResultEntity): Int

    @Query("SELECT * FROM diagnostic_results WHERE id = :id")
    suspend fun getById(id: String): DiagnosticResultEntity?

    @Query("SELECT * FROM diagnostic_results WHERE session_id = :sessionId ORDER BY created_at_utc DESC")
    suspend fun getForSession(sessionId: String): List<DiagnosticResultEntity>

    @Query("SELECT * FROM diagnostic_results WHERE session_id = :sessionId ORDER BY created_at_utc DESC")
    fun observeForSession(sessionId: String): Flow<List<DiagnosticResultEntity>>

    @Query("SELECT COUNT(*) FROM diagnostic_results WHERE session_id = :sessionId")
    suspend fun countForSession(sessionId: String): Int

    @Query("DELETE FROM diagnostic_results WHERE id = :id")
    suspend fun deleteById(id: String): Int

    @Query("DELETE FROM diagnostic_results WHERE session_id = :sessionId")
    suspend fun deleteForSession(sessionId: String): Int

    @Query("DELETE FROM diagnostic_results WHERE session_id IN (:sessionIds)")
    suspend fun deleteForSessions(sessionIds: List<String>): Int
}
