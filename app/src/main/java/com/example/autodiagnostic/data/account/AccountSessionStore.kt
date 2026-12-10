package com.example.autodiagnostic.data.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

internal class AccountSessionStore(context: Context, server: String) {
    private val serverKey = MessageDigest.getInstance("SHA-256").digest(server.encodeToByteArray())
        .joinToString("") { "%02x".format(it) }
    private val directory = context.noBackupFilesDir
    private val file = AtomicFile(File(directory, "account-session-$serverKey"))

    fun load(): AccountSession? = runCatching { AccountSession.read(read(file)) }.getOrNull()

    fun save(account: AccountSession) = write(file, account.toJson())

    fun localName(accountId: String): String? =
        runCatching { read(nameFile(accountId)).getString("name") }.getOrNull()

    fun rememberName(accountId: String, name: String?) {
        val saved = nameFile(accountId)
        if (name == null) saved.delete()
        else write(saved, JSONObject().put("name", name))
    }

    private fun nameFile(accountId: String) = AtomicFile(File(directory, "account-profile-$serverKey-$accountId"))

    private fun read(file: AtomicFile): JSONObject {
        val encoded = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, encoded.copyOfRange(0, NONCE_BYTES)))
        return JSONObject(cipher.doFinal(encoded, NONCE_BYTES, encoded.size - NONCE_BYTES).decodeToString())
    }

    private fun write(file: AtomicFile, data: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == NONCE_BYTES)
        val bytes = cipher.iv + cipher.doFinal(data.toString().encodeToByteArray())
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    fun clear() = file.delete()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val saved = store.getKey(KEY_ALIAS, null) as? SecretKey
        if (saved != null) return saved
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }

    private companion object {
        const val KEY_ALIAS = "cardiagnostics.account.v1"
        const val NONCE_BYTES = 12
    }
}
