package com.personal.nova.net

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps the user's Claude key encrypted. The key that unlocks it lives in Android's keystore and can't be copied off the phone. */
class KeyVault(private val prefs: SharedPreferences) {
    fun save(key: String?) {
        if (key == null) return prefs.edit().remove(PREF).apply()
        val cipher = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, lock()) }
        val sealed = cipher.iv + cipher.doFinal(key.toByteArray())
        prefs.edit().putString(PREF, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    /** Null when nothing is saved, or when Android has lost the key, for example after moving to another phone. */
    fun read(): String? = runCatching {
        val sealed = Base64.decode(prefs.getString(PREF, null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, lock(), GCMParameterSpec(128, sealed, 0, IV)) }
        String(cipher.doFinal(sealed, IV, sealed.size - IV))
    }.getOrNull()

    val exists get() = prefs.contains(PREF)

    private fun lock(): SecretKey {
        (KeyStore.getInstance(STORE).apply { load(null) }.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
    }

    private companion object {
        const val PREF = "claude_key"
        const val ALIAS = "claude"
        const val STORE = "AndroidKeyStore"
        const val AES = "AES/GCM/NoPadding"
        const val IV = 12
    }
}
