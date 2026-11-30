package cz.kryptoobchod

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Úložiště nastavení. API klíče se šifrují klíčem z Android Keystore
 * (klíč nikdy neopustí bezpečný hardware telefonu).
 */
class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("krypto_obchod", Context.MODE_PRIVATE)
    private val alias = "krypto_obchod_aes"

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    fun putSecret(name: String, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString("s_$name", b64(cipher.iv) + ":" + b64(encrypted)).apply()
    }

    fun getSecret(name: String): String? {
        val raw = prefs.getString("s_$name", null) ?: return null
        return try {
            val parts = raw.split(":")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, unb64(parts[0])))
            String(cipher.doFinal(unb64(parts[1])), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    fun hasSecret(name: String) = prefs.contains("s_$name")

    fun removeSecret(name: String) {
        prefs.edit().remove("s_$name").apply()
    }

    fun getPlain(name: String): String? = prefs.getString("p_$name", null)

    fun putPlain(name: String, value: String) {
        prefs.edit().putString("p_$name", value).apply()
    }
}

/** Vytvoří klienta KuCoin podle uloženého regionu a klíčů. */
fun createApi(store: SecureStore): KucoinApi {
    val region = store.getPlain("region") ?: "EU"
    val url = if (region == "EU") "https://api.kucoin.eu" else "https://api.kucoin.com"
    val creds = if (store.hasSecret("apiKey")) Credentials(
        store.getSecret("apiKey").orEmpty(),
        store.getSecret("apiSecret").orEmpty(),
        store.getSecret("apiPass").orEmpty(),
    ) else null
    return KucoinApi(url, creds)
}
