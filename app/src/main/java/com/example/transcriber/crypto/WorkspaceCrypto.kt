package com.example.transcriber.crypto

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@OptIn(ExperimentalEncodingApi::class)
object WorkspaceCrypto {
    const val FORMAT_VERSION = "transcribber-v1"
    const val KDF_NAME = "PBKDF2WithHmacSHA256"
    const val CIPHER_NAME = "AES-256-GCM"
    const val DEFAULT_ITERATIONS = 100_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BYTES = 32
    private const val GCM_TAG_BITS = 128

    private val secureRandom = SecureRandom()

    fun encrypt(plaintext: String, passphrase: CharArray): String {
        require(passphrase.isNotEmpty()) { "Passphrase must not be empty." }

        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val keyBytes = deriveKeyPbkdf2Sha256(passphrase, salt, DEFAULT_ITERATIONS, KEY_BYTES)

        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))

            JSONObject().apply {
                put("format", FORMAT_VERSION)
                put("kdf", KDF_NAME)
                put("iterations", DEFAULT_ITERATIONS)
                put("cipher", CIPHER_NAME)
                put("salt", Base64.encode(salt))
                put("iv", Base64.encode(iv))
                put("ciphertext", Base64.encode(ciphertext))
            }.toString(2)
        } finally {
            keyBytes.fill(0)
        }
    }

    fun decrypt(encryptedJson: String, passphrase: CharArray): String {
        require(passphrase.isNotEmpty()) { "Passphrase must not be empty." }

        val json = try {
            JSONObject(encryptedJson)
        } catch (e: Exception) {
            throw GeneralSecurityException("Invalid encrypted file format.", e)
        }

        val format = json.optString("format")
        if (format != FORMAT_VERSION) {
            throw GeneralSecurityException("Unsupported encrypted file format: $format")
        }

        val iterations = json.optInt("iterations", DEFAULT_ITERATIONS)
        if (iterations <= 0) {
            throw GeneralSecurityException("Invalid KDF iteration count.")
        }

        val salt = Base64.decode(json.getString("salt"))
        val iv = Base64.decode(json.getString("iv"))
        val ciphertext = Base64.decode(json.getString("ciphertext"))
        val keyBytes = deriveKeyPbkdf2Sha256(passphrase, salt, iterations, KEY_BYTES)

        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            val plainBytes = cipher.doFinal(ciphertext)
            String(plainBytes, StandardCharsets.UTF_8)
        } finally {
            keyBytes.fill(0)
        }
    }

    /**
     * Pure RFC 2898 PBKDF2-HMAC-SHA256 using HmacSHA256 (available since Android API 1,
     * unlike SecretKeyFactory PBKDF2WithHmacSHA256 which requires API 26+).
     */
    internal fun deriveKeyPbkdf2Sha256(
        passphrase: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int
    ): ByteArray {
        val passwordBytes = StandardCharsets.UTF_8.encode(java.nio.CharBuffer.wrap(passphrase)).let { buf ->
            ByteArray(buf.remaining()).also { buf.get(it) }
        }
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(passwordBytes, "HmacSHA256"))
            val hashLen = mac.macLength
            val blockCount = (keyLengthBytes + hashLen - 1) / hashLen
            val output = ByteArray(blockCount * hashLen)
            val blockIndexBuf = ByteBuffer.allocate(4)

            for (blockIndex in 1..blockCount) {
                blockIndexBuf.clear()
                blockIndexBuf.putInt(blockIndex)

                mac.reset()
                mac.update(salt)
                mac.update(blockIndexBuf.array())
                var u = mac.doFinal()
                val t = u.copyOf()

                for (iter in 2..iterations) {
                    mac.reset()
                    u = mac.doFinal(u)
                    for (j in t.indices) {
                        t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                    }
                }
                System.arraycopy(t, 0, output, (blockIndex - 1) * hashLen, hashLen)
            }
            output.copyOf(keyLengthBytes)
        } finally {
            passwordBytes.fill(0)
        }
    }

    fun laptopPythonDecryptSnippet(): String = """
        |# Save as decrypt.py, install cryptography: pip install cryptography
        |import base64, getpass, json, sys
        |from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC
        |from cryptography.hazmat.primitives import hashes
        |from cryptography.hazmat.primitives.ciphers.aead import AESGCM
        |
        |data = json.load(open(sys.argv[1], "r", encoding="utf-8"))
        |pw = getpass.getpass("Passphrase: ").encode("utf-8")
        |kdf = PBKDF2HMAC(
        |    algorithm=hashes.SHA256(),
        |    length=32,
        |    salt=base64.b64decode(data["salt"]),
        |    iterations=data["iterations"],
        |)
        |key = kdf.derive(pw)
        |plain = AESGCM(key).decrypt(
        |    base64.b64decode(data["iv"]),
        |    base64.b64decode(data["ciphertext"]),
        |    None,
        |)
        |print(plain.decode("utf-8"))
    """.trimMargin()
}
