package com.kumhoht.sedaecha.ai

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Claude API 키 보관: 기기 밖으로 꺼낼 수 없는 Android Keystore 열쇠로 암호화해 저장한다 */
class ApiKeyStore(private val prefs: SharedPreferences) {
    val exists: Boolean get() = prefs.contains(PREF)

    fun save(apiKey: String) {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val data = c.doFinal(apiKey.toByteArray())
        prefs.edit().putString(PREF, encode(c.iv) + ":" + encode(data)).apply()
    }

    /** 풀 수 없으면 (기기 초기화 등) 지우고 null */
    fun load(): String? {
        val (iv, data) = prefs.getString(PREF, null)?.split(":")?.takeIf { it.size == 2 } ?: return null
        return runCatching {
            val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, decode(iv))) }
            String(c.doFinal(decode(data)))
        }.onFailure { Log.w("ApiKeyStore", "키를 풀 수 없음: ${it.javaClass.simpleName}"); clear() }.getOrNull()
    }

    fun clear() { prefs.edit().remove(PREF).apply() }

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
            )
            generateKey()
        }
    }

    private fun encode(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun decode(s: String) = Base64.decode(s, Base64.NO_WRAP)

    private companion object {
        const val PREF = "claudeKey"
        const val ALIAS = "sedaecha_claude_key"
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
