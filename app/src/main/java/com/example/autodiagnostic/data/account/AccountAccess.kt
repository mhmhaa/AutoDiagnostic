package com.example.autodiagnostic.data.account

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class AccountAccess(context: Context) {
    val api = AccountApi()
    private val store = AccountSessionStore(context, api.baseUrl)
    private val current = MutableStateFlow(store.load())
    val session = current.asStateFlow()
    private val status = MutableStateFlow("")
    val syncStatus = status.asStateFlow()
    private val sessionLock = Mutex()

    suspend fun signIn(
        username: String, password: String, register: Boolean, displayName: String? = null,
        consentVersion: String? = null
    ) =
        withContext(Dispatchers.IO) {
            val requestedName = displayName?.trim()?.ifEmpty { null }
            val accepted = api.signIn(username.trim(), password, register, requestedName, consentVersion)
            sessionLock.withLock {
                if (register && requestedName != null && accepted.displayName == null) {
                    store.rememberName(accepted.id, requestedName)
                }
                val saved = accepted.copy(displayName = accepted.displayName ?: store.localName(accepted.id))
                store.save(saved)
                status.value = "Синхронизация истории…"
                current.value = saved
            }
        }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        val active = sessionLock.withLock {
            val saved = current.value ?: return@withContext
            store.clear()
            current.value = null
            status.value = ""
            saved
        }
        try {
            api.signOut(active)
        } catch (_: IOException) {
            // The token is already removed from the device. It expires on the server.
        }
    }

    suspend fun refreshProfile(account: AccountSession) = withContext(Dispatchers.IO) {
        sessionLock.withLock {
            if (current.value?.token != account.token) return@withLock
            val pending = store.localName(account.id)
            val remote = try {
                api.profile(account)
            } catch (error: AccountApiException) {
                if (error.code != 404) throw error
                if (pending == null) store.rememberName(account.id, current.value?.displayName)
                return@withLock
            }
            val name = if (remote == null && pending != null) api.saveProfile(account, pending) else remote
            if (pending != null) store.rememberName(account.id, null)
            if (current.value?.displayName != name) saveName(account, name)
        }
    }

    suspend fun renameProfile(account: AccountSession, value: String): Boolean = withContext(Dispatchers.IO) {
        sessionLock.withLock {
            check(current.value?.token == account.token)
            val name = value.trim().ifEmpty { null }
            try {
                val updated = api.saveProfile(account, name)
                store.rememberName(account.id, null)
                saveName(account, updated)
                true
            } catch (error: AccountApiException) {
                if (error.code != 404) throw error
                store.rememberName(account.id, name)
                saveName(account, name)
                false
            }
        }
    }

    private fun saveName(account: AccountSession, name: String?) {
        val updated = account.copy(displayName = name)
        store.save(updated)
        current.value = updated
    }

    suspend fun synchronize(account: AccountSession, sync: AccountSync) = withContext(Dispatchers.IO) {
        if (current.value?.token != account.token) return@withContext
        val message = try {
            if (sync.update(api, account)) "История синхронизирована" else "Изменения ожидают синхронизации"
        } catch (error: CancellationException) {
            throw error
        } catch (error: AccountApiException) {
            when (error.code) {
                401 -> "Срок входа истёк. Войди в аккаунт снова."
                409 -> "История изменилась. Повторяем синхронизацию…"
                413 -> "История превысила размер, который принимает сервер."
                else -> "Синхронизация недоступна. Изменения сохранены на устройстве."
            }
        } catch (_: Exception) {
            "Синхронизация недоступна. Изменения сохранены на устройстве."
        }
        if (current.value?.token == account.token) status.value = message
    }
}
