package com.example.autodiagnostic.data

import android.content.Context
import androidx.room.Room
import com.example.autodiagnostic.data.local.AutoDiagnosticDatabase
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository

object DatabaseProvider {
    private val databases = mutableMapOf<String, AutoDiagnosticDatabase>()

    @Synchronized
    fun database(context: Context, accountId: String? = null): AutoDiagnosticDatabase {
        val name = accountId?.let { "account_$it.db" } ?: AutoDiagnosticDatabase.DATABASE_NAME
        return databases.getOrPut(name) {
            Room.databaseBuilder(
                context.applicationContext,
                AutoDiagnosticDatabase::class.java,
                name
            ).build()
        }
    }

    fun repository(context: Context): AutoDiagnosticRepository {
        return AutoDiagnosticRepository(database(context))
    }
}
