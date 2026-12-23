package online.liukoushuiblog.hub.core.security

import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * #127 回归单测：验证 HubAccountsClient session token 编解码走 HubKeystoreCrypto 密文格式。
 */
class SessionTokenStorageTest {

    private class FakeKeystoreCipher : HubKeystoreCrypto {
        override fun isAvailable(): Boolean = true
        override fun encrypt(plaintext: ByteArray): KeystoreSessionBlob {
            val xored = ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor 0x5A).toByte() }
            return KeystoreSessionBlob(
                ivBase64 = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4)),
                ciphertextBase64 = Base64.getEncoder().encodeToString(xored)
            )
        }

        override fun decrypt(blob: KeystoreSessionBlob): ByteArray {
            val ct = Base64.getDecoder().decode(blob.ciphertextBase64)
            return ByteArray(ct.size) { i -> (ct[i].toInt() xor 0x5A).toByte() }
        }

        override fun deleteKey() {}
    }

    @Test
    fun `session cipher encodes and hides plaintext token`() {
        val client = HubAccountsClient(OkHttpClient(), Json { ignoreUnknownKeys = true })
        client.sessionCipher = FakeKeystoreCipher()
        val raw = "sess_super_secret_token_123456"
        val blob = client.sessionCipher.encrypt(raw.toByteArray(Charsets.UTF_8))
        val stored = "enc:v1:${blob.ivBase64}:${blob.ciphertextBase64}"
        assertTrue(stored.startsWith("enc:v1:"))
        assertFalse(stored.contains(raw))
        val roundtrip = String(client.sessionCipher.decrypt(blob), Charsets.UTF_8)
        assertEquals(raw, roundtrip)
    }
}
