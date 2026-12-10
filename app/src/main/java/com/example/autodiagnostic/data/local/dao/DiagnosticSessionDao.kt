package com.example.autodiagnostic.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DiagnosticSessionDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(session: DiagnosticSessionEntity)

    @Update
    suspend fun update(session: DiagnosticSessionEntity): Int

    @Upsert
    suspend fun upsertAll(sessions: List<DiagnosticSessionEntity>)

    @Query("SELECT * FROM diagnostic_sessions WHERE id = :id")
    suspend fun getById(id: String): DiagnosticSessionEntity?

    @Query("SELECT * FROM diagnostic_sessions WHERE car_id = :carId ORDER BY started_at_utc DESC")
    suspend fun getForCar(carId: String): List<DiagnosticSessionEntity>

    @Query("SELECT * FROM diagnostic_sessions WHERE car_id = :carId ORDER BY started_at_utc DESC")
    fun observeForCar(carId: String): Flow<List<DiagnosticSessionEntity>>

    @Query("SELECT * FROM diagnostic_sessions ORDER BY started_at_utc DESC")
    suspend fun getAll(): List<DiagnosticSessionEntity>

    @Query("SELECT * FROM diagnostic_sessions ORDER BY started_at_utc DESC")
    fun observeAll(): Flow<List<DiagnosticSessionEntity>>

    @Query("UPDATE diagnostic_sessions SET status = :interrupted WHERE status = :recording")
    suspend fun markInterruptedRecordings(recording: String, interrupted: String): Int

    @Query("SELECT COUNT(*) FROM diagnostic_sessions WHERE car_id = :carId")
    suspend fun countForCar(carId: String): Int

    @Query("SELECT id FROM diagnostic_sessions WHERE car_id = :carId")
    suspend fun getIdsForCar(carId: String): List<String>

    @Query("DELETE FROM diagnostic_sessions WHERE id = :id")
    suspend fun deleteById(id: String): Int

    @Query("DELETE FROM diagnostic_sessions WHERE car_id = :carId")
    suspend fun deleteByCarId(carId: String): Int
}
