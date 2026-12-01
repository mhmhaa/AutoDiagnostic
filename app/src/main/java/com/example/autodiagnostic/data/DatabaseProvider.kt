package com.example.autodiagnostic.data

import android.content.Context
import androidx.room.Room
import com.example.autodiagnostic.data.local.AutoDiagnosticDatabase
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository

object DatabaseProvider {
    @Volatile
    private var database: AutoDiagnosticDatabase? = null

    fun database(context: Context): AutoDiagnosticDatabase {
        return database ?: synchronized(this) {
            database ?: Room.databaseBuilder(
                context.applicationContext,
                AutoDiagnosticDatabase::class.java,
                AutoDiagnosticDatabase.DATABASE_NAME
            ).build().also { createdDatabase ->
                database = createdDatabase
            }
        }
    }

    fun repository(context: Context): AutoDiagnosticRepository {
        return AutoDiagnosticRepository(database(context))
    }
}
