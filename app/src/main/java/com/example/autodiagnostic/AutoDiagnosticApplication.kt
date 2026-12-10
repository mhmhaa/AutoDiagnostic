package com.example.autodiagnostic

import android.app.Application
import android.net.Uri
import com.example.autodiagnostic.data.DatabaseProvider
import com.example.autodiagnostic.data.VehicleAppearanceStore
import com.example.autodiagnostic.data.account.AccountAccess
import com.example.autodiagnostic.data.account.AccountSync
import com.example.autodiagnostic.data.repository.AutoDiagnosticRepository
import com.example.autodiagnostic.domain.ports.SignalCapture
import com.example.autodiagnostic.ml.AnalyzeAcousticSession
import com.example.autodiagnostic.ml.LiteRtAcousticModel
import com.example.autodiagnostic.ml.PolzaDiagnosis
import com.example.autodiagnostic.sensors.AndroidSignalCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

class AutoDiagnosticApplication : Application() {
    internal val accounts by lazy { AccountAccess(this) }
    private val scopes = mutableMapOf<String?, LocalAccountData>()

    @Synchronized
    internal fun accountData(accountId: String? = accounts.session.value?.id): LocalAccountData =
        scopes.getOrPut(accountId) { LocalAccountData(this, accountId, accounts) }

    internal val vehicleAppearance: VehicleAppearanceStore get() = accountData().appearance
    val repository: AutoDiagnosticRepository get() = accountData().repository
    val signalCapture: SignalCapture get() = accountData().signalCapture
    internal suspend fun awaitRecordingRecovery() = accountData().awaitRecordingRecovery()

    internal suspend fun adoptGuestHistory(accountId: String): String = withContext(Dispatchers.IO) {
        val adoption = getSharedPreferences("history_adoption", MODE_PRIVATE)
        val adoptedBy = adoption.getString("account", null)
        if (adoptedBy != null && adoptedBy != accountId) {
            return@withContext "Прежняя история уже перенесена в другой аккаунт."
        }
        val guest = accountData(null)
        val history = guest.repository.history(guest.appearance.appearances.value)
            ?: return@withContext "Сначала заверши запись в локальной истории."
        if (history.cars.isEmpty()) return@withContext "В локальной истории нет данных для переноса."
        val target = accountData(accountId).sync
        if (target?.adoptGuest(history, guest.repository.getAllSessions()) != true) {
            return@withContext "История изменилась во время переноса. Попробуй снова."
        }
        adoption.edit().putString("account", accountId).apply()
        "История перенесена. Она появится на другом устройстве после синхронизации."
    }

    override fun onCreate() {
        super.onCreate()
        accountData().recover()
    }
}

internal class LocalAccountData(app: Application, accountId: String?, accounts: AccountAccess) {
    val repository = AutoDiagnosticRepository(DatabaseProvider.database(app, accountId))
    val appearance = VehicleAppearanceStore(app, accountId)
    private val capture by lazy { AndroidSignalCapture(app, repository) }
    val signalCapture: SignalCapture get() = capture
    suspend fun importAudio(sessionId: String, uri: Uri) = capture.importAudio(sessionId, uri)
    val analyzeAcousticSession by lazy {
        AnalyzeAcousticSession(repository, LiteRtAcousticModel(app.assets), app.filesDir, PolzaDiagnosis(accounts, accountId))
    }
    val sync = accountId?.let { AccountSync(app, it, repository, appearance) }
    private val recordingRecovery =
        CoroutineScope(Dispatchers.IO).async(start = CoroutineStart.LAZY) {
            repository.recoverInterruptedRecordings()
        }

    fun recover() = recordingRecovery.start()

    suspend fun awaitRecordingRecovery() {
        recordingRecovery.await()
    }
}
