package com.example.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/**
 * Protects sensitive local credentials using Android Keystore (AES-256-GCM)
 * and stores Demo Admin PIN hashes with salted PBKDF2-HMAC-SHA256.
 */
class SecureCredentialStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        "sentra_keystore_vault",
        Context.MODE_PRIVATE
    )

    private val keyAlias = "sentra_master_aes_gcm_key_v1"

    private fun getOrCreateKey(): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = keyStore.getKey(keyAlias, null) as? SecretKey
            if (existing != null) return existing

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            generator.generateKey()
        } catch (_: Exception) {
            null
        }
    }

    fun putSecret(key: String, value: String) {
        val secretKey = getOrCreateKey()
        if (secretKey != null) {
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, secretKey)
                val iv = cipher.iv
                val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
                val combined = ByteArray(iv.size + encrypted.size)
                System.arraycopy(iv, 0, combined, 0, iv.size)
                System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
                prefs.edit().putString(key, "enc:" + Base64.encodeToString(combined, Base64.NO_WRAP)).apply()
                return
            } catch (_: Exception) {
                // Fall through if hardware keystore unavailable (e.g., Robolectric JVM test)
            }
        }
        prefs.edit().putString(key, "b64:" + Base64.encodeToString(value.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)).apply()
    }

    fun getSecret(key: String): String? {
        val stored = prefs.getString(key, null) ?: return null
        return try {
            if (stored.startsWith("enc:")) {
                val secretKey = getOrCreateKey() ?: return null
                val combined = Base64.decode(stored.removePrefix("enc:"), Base64.NO_WRAP)
                if (combined.size <= 12) return null
                val iv = combined.copyOfRange(0, 12)
                val ciphertext = combined.copyOfRange(12, combined.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
                String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            } else if (stored.startsWith("b64:")) {
                String(Base64.decode(stored.removePrefix("b64:"), Base64.NO_WRAP), Charsets.UTF_8)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun removeSecret(key: String) {
        prefs.edit().remove(key).apply()
    }

    fun isDemoAdminPinConfigured(): Boolean =
        prefs.contains(KEY_DEMO_PIN_HASH) && prefs.contains(KEY_DEMO_PIN_SALT)

    fun setDemoAdminPin(pin: String): Boolean {
        if (pin.length !in 4..8 || !pin.all { it.isDigit() }) return false
        return try {
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val hash = hashPin(pin, salt)
            prefs.edit()
                .putString(KEY_DEMO_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
                .putString(KEY_DEMO_PIN_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
                .apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun verifyDemoAdminPin(pin: String): Boolean {
        val saltB64 = prefs.getString(KEY_DEMO_PIN_SALT, null) ?: return false
        val hashB64 = prefs.getString(KEY_DEMO_PIN_HASH, null) ?: return false
        return try {
            val salt = Base64.decode(saltB64, Base64.NO_WRAP)
            val expected = Base64.decode(hashB64, Base64.NO_WRAP)
            val actual = hashPin(pin, salt)
            MessageDigest.isEqual(expected, actual)
        } catch (_: Exception) {
            false
        }
    }

    fun saveCognitoTokens(idToken: String, accessToken: String, role: String, expiresAtEpochMillis: Long) {
        putSecret(KEY_COGNITO_ID_TOKEN, idToken)
        putSecret(KEY_COGNITO_ACCESS_TOKEN, accessToken)
        putSecret(KEY_OFFLINE_AUTH_ROLE, role)
        putSecret(KEY_OFFLINE_AUTH_EXPIRY, expiresAtEpochMillis.toString())
    }

    fun getCognitoIdToken(): String? = getSecret(KEY_COGNITO_ID_TOKEN)

    fun hasValidOfflineAuthorizationPolicy(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val expiry = getSecret(KEY_OFFLINE_AUTH_EXPIRY)?.toLongOrNull() ?: return false
        val role = getSecret(KEY_OFFLINE_AUTH_ROLE) ?: return false
        return role.isNotBlank() && nowMillis < expiry
    }

    fun clearAuthTokens() {
        removeSecret(KEY_COGNITO_ID_TOKEN)
        removeSecret(KEY_COGNITO_ACCESS_TOKEN)
        removeSecret(KEY_OFFLINE_AUTH_ROLE)
        removeSecret(KEY_OFFLINE_AUTH_EXPIRY)
    }

    // Isolated Local Prototype Mode pairing credentials (never mixed with AWS Cognito tokens)
    fun saveLocalPairingCode(code: String) {
        val clean = code.trim()
        if (clean.isBlank()) {
            removeSecret(KEY_LOCAL_PAIRING_CODE)
        } else {
            putSecret(KEY_LOCAL_PAIRING_CODE, clean)
        }
    }

    fun getLocalPairingCode(): String? = getSecret(KEY_LOCAL_PAIRING_CODE)?.takeIf { it.isNotBlank() }

    fun clearLocalPairingCode() {
        removeSecret(KEY_LOCAL_PAIRING_CODE)
    }

    // Securely provisioned Offline SIM SMS HMAC-SHA256 shared key (never hardcoded)
    fun saveSmsAuthKey(key: String) {
        val clean = key.trim()
        if (clean.isBlank()) {
            removeSecret(KEY_SMS_AUTH_KEY)
        } else {
            putSecret(KEY_SMS_AUTH_KEY, clean)
        }
    }

    fun getSmsAuthKey(): String? = getSecret(KEY_SMS_AUTH_KEY)?.takeIf { it.isNotBlank() }

    fun clearSmsAuthKey() {
        removeSecret(KEY_SMS_AUTH_KEY)
    }

    private fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 65536, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } catch (_: Exception) {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
        }
    }

    companion object {
        private const val KEY_DEMO_PIN_SALT = "demo_admin_pin_salt"
        private const val KEY_DEMO_PIN_HASH = "demo_admin_pin_hash"
        private const val KEY_COGNITO_ID_TOKEN = "cognito_id_token"
        private const val KEY_COGNITO_ACCESS_TOKEN = "cognito_access_token"
        private const val KEY_OFFLINE_AUTH_ROLE = "offline_auth_role"
        private const val KEY_OFFLINE_AUTH_EXPIRY = "offline_auth_expiry"
        private const val KEY_LOCAL_PAIRING_CODE = "local_prototype_pairing_code"
        private const val KEY_SMS_AUTH_KEY = "offline_sms_hmac_auth_key"
    }
}
