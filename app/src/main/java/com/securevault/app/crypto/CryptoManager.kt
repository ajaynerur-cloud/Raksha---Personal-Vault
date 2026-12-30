package com.securevault.app.crypto

import android.util.Base64
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * All cryptography used by the app, in one small file so it is easy to review.
 *
 *  - Key derivation: PBKDF2-HMAC-SHA256, 600,000 iterations (OWASP recommendation),
 *    random 16-byte salt per vault.
 *  - Encryption: AES-256-GCM (authenticated encryption), random 12-byte IV per value.
 *    GCM detects any tampering or a wrong key, so a wrong master password is
 *    reliably rejected.
 */
object CryptoManager {

    const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    const val DEFAULT_ITERATIONS = 600_000
    const val SALT_BYTES = 16
    const val KEY_BYTES = 32 // 256-bit

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    private val random = SecureRandom()

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also { random.nextBytes(it) }

    /** Derives a 256-bit key from the master password. Slow on purpose (~0.5–2 s on a phone). */
    fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BYTES * 8)
        try {
            return SecretKeyFactory.getInstance(KDF_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Returns IV || ciphertext || GCM tag. */
    fun encrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray? = null): ByteArray {
        val iv = randomBytes(IV_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        return iv + cipher.doFinal(plaintext)
    }

    /** Throws [GeneralSecurityException] if the key is wrong or the data was modified. */
    fun decrypt(key: ByteArray, blob: ByteArray, aad: ByteArray? = null): ByteArray {
        if (blob.size <= IV_BYTES) throw GeneralSecurityException("Ciphertext too short")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES)
        )
        if (aad != null) cipher.updateAAD(aad)
        return cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
    }

    fun encryptString(key: ByteArray, value: String): String =
        toBase64(encrypt(key, value.toByteArray(Charsets.UTF_8)))

    fun decryptString(key: ByteArray, value: String): String =
        String(decrypt(key, fromBase64(value)), Charsets.UTF_8)

    fun toBase64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    fun fromBase64(value: String): ByteArray = Base64.decode(value, Base64.NO_WRAP)
}
