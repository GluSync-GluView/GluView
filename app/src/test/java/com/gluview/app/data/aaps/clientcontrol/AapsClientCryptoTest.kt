package com.gluview.app.data.aaps.clientcontrol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plano 25, L1.10c — os vetores de ouro do próprio AAPS 4.0.0
 * (`core/nssdk/src/commonTest/.../ClientControlCryptoVectorsTest.kt`, commit `f77abd9`). Se algum
 * valor daqui mudar, o GluView deixou de falar com o AAPS: é incompatibilidade real, não teste velho.
 */
class AapsClientCryptoTest {
    private val secret = ByteArray(32) { it.toByte() }
    private val salt = ByteArray(16) { (0xa0 + it).toByte() }
    private val iv = ByteArray(12) { (0xb0 + it).toByte() }
    private val iv3 = ByteArray(12) { (0xd0 + it).toByte() }
    private fun hex(b: ByteArray) = AapsClientCrypto.bytesToHex(b)

    @Test fun hmac_vectors_from_aaps() {
        assertEquals("e2ac7455db1ee06145fe8432e115eaca1a4e81375703ad907251cbb9d223d216",
            AapsClientCrypto.sign(secret, "clientId=abc|counter=5|type=SceneStop|timestamp=1785992179555"))
        assertEquals("d38b42096d80f45f826b44a9d5607de72496a415d3f4a1a8c88e3bb9da8dc1cb", AapsClientCrypto.sign(secret, ""))
        assertEquals("fcefc8439c7d9f1d149bee6a4dfa2ec4631f8d23a8fd35bc9444c86a4a19b36d", AapsClientCrypto.sign(secret, "poznámka ěščřž"))
    }

    @Test fun wrap_vectors_from_aaps() {
        val payload = """{"clientId":"abc","secret":"00","expiresAt":1785992179555}""".toByteArray()
        assertEquals(
            "f864c764382a5e82af17fccf545a14fea3b29eae0784eb2b1630ffe179e58b31c5fc8291afde74f7a0867579b244c6213a12eb9bf1382b1b6c569d2d1f74c25b52c6b253943d87026018",
            hex(AapsClientCrypto.wrap(payload, "12345678", salt, iv))
        )
        assertEquals("f0ef78af68d41f05d7bfed02b15a252856f3620c", hex(AapsClientCrypto.wrap(byteArrayOf(1, 2, 3, 4), "00000000", salt, iv)))
    }

    @Test fun unwrap_opens_with_the_right_pin_only() {
        val wrapped = AapsClientCrypto.wrap("hello pairing".toByteArray(), "13572468", salt, iv)
        assertArrayEquals("hello pairing".toByteArray(), AapsClientCrypto.unwrap(wrapped, "13572468", salt, iv))
        assertNull(AapsClientCrypto.unwrap(wrapped, "13572469", salt, iv))
        val tampered = AapsClientCrypto.wrap("x".toByteArray(), "11111111", salt, iv3).also { it[0] = (it[0] + 1).toByte() }
        assertNull(AapsClientCrypto.unwrap(tampered, "11111111", salt, iv3))
    }

    @Test fun signatures_are_lower_case_hex_and_verify_in_constant_time() {
        val sig = AapsClientCrypto.sign(secret, "anything")
        assertEquals(64, sig.length)
        assertEquals(sig.lowercase(), sig)
        assertTrue(AapsClientCrypto.verify(secret, "anything", sig))
        assertFalse(AapsClientCrypto.verify(secret, "anything", sig.uppercase()))
        assertFalse(AapsClientCrypto.verify(ByteArray(32), "anything", sig))
    }

    @Test fun hex_round_trip() {
        assertArrayEquals(secret, AapsClientCrypto.hexToBytes(hex(secret)))
    }

    /** RFC 5869, caso de teste 1 (HKDF-SHA256). */
    @Test fun hkdf_matches_rfc5869() {
        val ikm = ByteArray(22) { 0x0b }
        val s = AapsClientCrypto.hexToBytes("000102030405060708090a0b0c")
        val info = AapsClientCrypto.hexToBytes("f0f1f2f3f4f5f6f7f8f9")
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            hex(AapsClientCrypto.hkdf(s, ikm, info, 42))
        )
    }

    /** Os dois lados derivam o mesmo segredo novo e a mesma chave do token (como o ECDH do AAPS). */
    @Test fun key_exchange_both_sides_agree_and_token_opens() {
        val client = AapsClientCrypto.newKeyPair()
        val master = AapsClientCrypto.newKeyPair()
        assertEquals(65, AapsClientCrypto.unb64(client.publicKey).size)
        assertEquals(0x04.toByte(), AapsClientCrypto.unb64(client.publicKey)[0])
        val onClient = AapsClientCrypto.deriveKeys(client.privateKey, master.publicKey, secret, "cid", client.publicKey, master.publicKey)
        val onMaster = AapsClientCrypto.deriveKeys(master.privateKey, client.publicKey, secret, "cid", client.publicKey, master.publicKey)
        assertArrayEquals(onMaster.secret, onClient.secret)
        assertArrayEquals(onMaster.tokenKey, onClient.tokenKey)
        assertEquals(32, onClient.secret.size)
        // Outro sal (segredo antigo) dá outra chave.
        val other = AapsClientCrypto.deriveKeys(client.privateKey, master.publicKey, ByteArray(32), "cid", client.publicKey, master.publicKey)
        assertFalse(other.secret.contentEquals(onClient.secret))
    }
}
