package com.example.transcriber

import com.example.transcriber.crypto.WorkspaceCrypto
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.GeneralSecurityException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class WorkspaceCryptoTest {

    @Test
    fun encryptAndDecrypt_chineseTextRoundTrip() {
        val original = "你好世界！今天是会议记录：\n第一条：本地中文语音识别正常。\n第二条：通过蓝牙传输加密文本到电脑。"
        val passphrase = "my-secret-password-中文".toCharArray()

        val encryptedJson = WorkspaceCrypto.encrypt(original, passphrase)
        val decrypted = WorkspaceCrypto.decrypt(encryptedJson, passphrase)

        assertEquals(original, decrypted)
    }

    @Test
    fun encrypt_usesFreshSaltAndIvEachTime() {
        val text = "测试文本"
        val passphrase = "password123".toCharArray()

        val first = JSONObject(WorkspaceCrypto.encrypt(text, passphrase))
        val second = JSONObject(WorkspaceCrypto.encrypt(text, passphrase))

        assertNotEquals(first.getString("salt"), second.getString("salt"))
        assertNotEquals(first.getString("iv"), second.getString("iv"))
        assertNotEquals(first.getString("ciphertext"), second.getString("ciphertext"))
    }

    @Test
    fun decrypt_wrongPassphraseThrows() {
        val encrypted = WorkspaceCrypto.encrypt("机密内容", "correct-pass".toCharArray())
        assertThrows(GeneralSecurityException::class.java) {
            WorkspaceCrypto.decrypt(encrypted, "wrong-pass".toCharArray())
        }
    }

    @Test
    fun pbkdf2Sha256_matchesJavaStandardImplementation() {
        val passphrase = "test-passphrase-中文".toCharArray()
        val salt = ByteArray(16) { idx -> (idx * 7 + 3).toByte() }
        val iterations = 1_000
        val keyLenBytes = 32

        val customKey = WorkspaceCrypto.deriveKeyPbkdf2Sha256(passphrase, salt, iterations, keyLenBytes)

        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase, salt, iterations, keyLenBytes * 8)
        val stdKey = factory.generateSecret(spec).encoded

        assertArrayEquals(stdKey, customKey)
    }
}
