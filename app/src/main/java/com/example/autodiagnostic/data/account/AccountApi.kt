package com.example.autodiagnostic.data.account

import com.example.autodiagnostic.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import org.json.JSONObject

internal class AccountApiException(val code: Int, val serverCode: String? = null) : IOException("HTTP $code")

internal data class AccountSession(
    val id: String, val username: String, val token: String, val displayName: String? = null
) {
    override fun toString() = "AccountSession(id=$id, username=$username)"

    companion object {
        fun read(json: JSONObject): AccountSession = AccountSession(
            UUID.fromString(json.getString("account_id")).toString(),
            json.getString("username"),
            json.getString("access_token"),
            json.displayName()
        )
    }

    fun toJson(): JSONObject = JSONObject().put("account_id", id).put("username", username).put("access_token", token)
        .put("display_name", displayName ?: JSONObject.NULL)
}

private fun JSONObject.displayName(): String? = if (isNull("display_name")) null else getString("display_name")

internal class AccountApi {
    val baseUrl = BuildConfig.ACCOUNT_API_URL.trimEnd('/')
    val configured: Boolean get() = baseUrl.isNotBlank()

    fun signIn(
        username: String, password: String, register: Boolean, displayName: String? = null,
        consentVersion: String? = null
    ): AccountSession {
        val path = if (register) "/v1/register" else "/v1/login"
        val body = JSONObject().put("username", username).put("password", password)
        if (register) {
            body.put("consent_accepted", true)
            body.put("consent_version", requireNotNull(consentVersion))
            displayName?.let { body.put("display_name", it) }
        }
        return AccountSession.read(request(path, "POST", body = body))
    }

    fun signOut(account: AccountSession) {
        request("/v1/logout", "POST", account)
    }

    fun profile(account: AccountSession): String? = request("/v1/profile", "GET", account).displayName()

    fun analyzeWithPolza(account: AccountSession, summary: JSONObject): JSONObject =
        request("/v1/diagnostics/polza", "POST", account, summary, readTimeoutMs = 22_000)

    fun saveProfile(account: AccountSession, name: String?): String? =
        request("/v1/profile", "PUT", account, JSONObject().put("display_name", name ?: JSONObject.NULL)).displayName()

    fun history(account: AccountSession): RemoteHistory = RemoteHistory.read(request("/v1/history", "GET", account))

    fun save(account: AccountSession, revision: Long, history: HistorySnapshot): RemoteHistory =
        RemoteHistory.read(request(
            "/v1/history", "PUT", account, JSONObject().put("revision", revision).put("history", history.toJson())
        ))

    private fun request(
        path: String, method: String, account: AccountSession? = null, body: JSONObject? = null,
        readTimeoutMs: Int = 10_000
    ): JSONObject {
        val address = URI.create(baseUrl + path)
        val testHost = BuildConfig.DEBUG && address.host in setOf("127.0.0.1", "10.0.2.2")
        check(address.scheme == "https" || address.scheme == "http" && testHost) { "HTTPS required" }
        val connection = address.toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = readTimeoutMs
            connection.setRequestProperty("Accept", "application/json")
            account?.let { connection.setRequestProperty("Authorization", "Bearer ${it.token}") }
            if (body != null) {
                val encoded = body.toString().encodeToByteArray()
                if (encoded.size > MAX_RESPONSE_BYTES) throw AccountApiException(413)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setFixedLengthStreamingMode(encoded.size)
                connection.outputStream.use { it.write(encoded) }
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                val serverCode = if (path == "/v1/diagnostics/polza" || path == "/v1/register") {
                    readKnownErrorCode(connection)
                } else null
                throw AccountApiException(status, serverCode)
            }
            if (status == 204) return JSONObject()
            return connection.inputStream.use { input ->
                val data = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (data.size() + read > MAX_RESPONSE_BYTES) throw IOException("History response too large")
                    data.write(buffer, 0, read)
                }
                JSONObject(data.toByteArray().decodeToString())
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun readKnownErrorCode(connection: HttpURLConnection): String? = runCatching {
        connection.errorStream?.bufferedReader()?.use { reader ->
            val buffer = CharArray(512)
            val length = reader.read(buffer)
            if (length <= 0) return@use null
            when (val detail = JSONObject(String(buffer, 0, length)).optString("detail")) {
                "POLZA_INVALID_RESPONSE", "POLZA_PROVIDER_UNAVAILABLE", "POLZA_NOT_CONFIGURED",
                "REGISTRATION_CONSENT_REQUIRED", "REGISTRATION_CONSENT_VERSION_MISMATCH" -> detail
                else -> null
            }
        }
    }.getOrNull()

    private companion object {
        const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
    }
}
