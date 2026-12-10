package com.example.autodiagnostic.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.example.autodiagnostic.data.local.entity.CarEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CarDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(car: CarEntity)

    @Update
    suspend fun update(car: CarEntity): Int

    @Upsert
    suspend fun upsertAll(cars: List<CarEntity>)

    @Query("SELECT * FROM cars WHERE id = :id")
    suspend fun getById(id: String): CarEntity?

    @Query("SELECT * FROM cars ORDER BY make COLLATE NOCASE, model COLLATE NOCASE, year")
    suspend fun getAll(): List<CarEntity>

    @Query("SELECT * FROM cars ORDER BY make COLLATE NOCASE, model COLLATE NOCASE, year")
    fun observeAll(): Flow<List<CarEntity>>

    @Query("SELECT COUNT(*) FROM cars")
    suspend fun count(): Int

    @Query("DELETE FROM cars WHERE id = :id")
    suspend fun deleteById(id: String): Int
}
