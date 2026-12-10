package com.example.autodiagnostic.data.account

import android.content.Context
import android.util.AtomicFile
import com.example.autodiagnostic.data.VehicleAppearanceStore
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.data.local.entity.DiagnosticSessionEntity
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal class AccountSync(
    context: Context,
    accountId: String,
    private val repository: AutoDiagnosticRepository,
    private val appearance: VehicleAppearanceStore
) {
    private val baseFile = AtomicFile(File(context.noBackupFilesDir, "account-history-$accountId"))
    private val mutex = Mutex()

    suspend fun update(api: AccountApi, account: AccountSession): Boolean = mutex.withLock {
        val before = repository.history(appearance.appearances.value) ?: return false
        val base = readBase()
        val remote = api.history(account)
        val merged = HistorySnapshot.merge(base, before, remote.history)
        if (merged != remote.history) api.save(account, remote.revision, merged)
        if (merged != before && !repository.applyHistory(before, merged, appearance.appearances.value)) return false
        updateAppearance(before, merged)
        if (base != merged) writeBase(merged)
        true
    }

    suspend fun adoptGuest(history: HistorySnapshot, localAudio: List<DiagnosticSessionEntity>): Boolean = mutex.withLock {
        val before = repository.history(appearance.appearances.value) ?: return false
        val merged = HistorySnapshot.merge(HistorySnapshot(), before, history)
        val sources = localAudio.associateBy { it.id }
        if (!repository.applyHistory(before, merged, appearance.appearances.value, sources)) return false
        updateAppearance(before, merged)
        true
    }

    private fun updateAppearance(before: HistorySnapshot, merged: HistorySnapshot) {
        for (id in before.cars.keys + merged.cars.keys) {
            val previous = before.cars[id]?.appearance()
            val next = merged.cars[id]?.appearance()
            if (previous != next && appearance.appearances.value[id] == previous) {
                if (next != null) appearance.save(id, next) else appearance.clear(id)
            }
        }
    }

    private fun readBase(): HistorySnapshot =
        try {
            HistorySnapshot.read(JSONObject(baseFile.readFully().decodeToString()))
        } catch (_: FileNotFoundException) {
            HistorySnapshot()
        }

    private fun writeBase(history: HistorySnapshot) {
        val output = baseFile.startWrite()
        try {
            output.write(history.toJson().toString().encodeToByteArray())
            baseFile.finishWrite(output)
        } catch (error: Exception) {
            baseFile.failWrite(output)
            throw error
        }
    }
}
