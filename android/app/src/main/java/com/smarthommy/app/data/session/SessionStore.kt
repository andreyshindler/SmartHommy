package com.smarthommy.app.data.session

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class StoredSession(val serverUrl: String, val username: String, val refreshToken: String)

/** Where the signed-in session survives app restarts. */
interface SessionStore {
    suspend fun load(): StoredSession?
    suspend fun save(session: StoredSession)
    suspend fun clear()
}

private val Context.sessionDataStore by preferencesDataStore(name = "session")

/**
 * DataStore-backed store. The refresh token is encrypted with an AES-GCM key that
 * lives in the Android Keystore and never leaves it.
 */
class DataStoreSessionStore(private val context: Context) : SessionStore {
    private val serverKey = stringPreferencesKey("server_url")
    private val userKey = stringPreferencesKey("username")
    private val tokenKey = stringPreferencesKey("refresh_token_enc")

    override suspend fun load(): StoredSession? {
        val prefs = context.sessionDataStore.data.first()
        val server = prefs[serverKey] ?: return null
        val user = prefs[userKey] ?: return null
        val token = prefs[tokenKey]?.let { runCatching { KeystoreCipher.decrypt(it) }.getOrNull() } ?: return null
        return StoredSession(server, user, token)
    }

    override suspend fun save(session: StoredSession) {
        context.sessionDataStore.edit {
            it[serverKey] = session.serverUrl
            it[userKey] = session.username
            it[tokenKey] = KeystoreCipher.encrypt(session.refreshToken)
        }
    }

    override suspend fun clear() {
        context.sessionDataStore.edit { it.remove(tokenKey) }
    }

    /** Last server and user, to prefill the sign-in form after signing out. */
    suspend fun lastLogin(): Pair<String, String>? {
        val prefs = context.sessionDataStore.data.first()
        val server = prefs[serverKey] ?: return null
        return server to (prefs[userKey] ?: "")
    }
}

private object KeystoreCipher {
    private const val ALIAS = "smarthommy_session"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = cipher.iv + cipher.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String {
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        }
        return String(cipher.doFinal(bytes, 12, bytes.size - 12))
    }
}
