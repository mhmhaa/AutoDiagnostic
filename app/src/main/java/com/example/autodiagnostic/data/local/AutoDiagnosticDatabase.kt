package com.example.autodiagnostic.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import com.example.autodiagnostic.data.local.dao.CarDao
import com.example.autodiagnostic.data.local.dao.DiagnosticResultDao
import com.example.autodiagnostic.data.local.dao.DiagnosticSessionDao
import com.example.autodiagnostic.data.local.entity.CarEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticResultEntity
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity

@Database(
    entities = [
        CarEntity::class,
        DiagnosticSessionEntity::class,
        DiagnosticResultEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class AutoDiagnosticDatabase : RoomDatabase() {
    abstract fun carDao(): CarDao
    abstract fun diagnosticSessionDao(): DiagnosticSessionDao
    abstract fun diagnosticResultDao(): DiagnosticResultDao

    companion object {
        const val DATABASE_NAME = "autodiagnostic.db"
    }
}
