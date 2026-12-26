package com.gluview.app.data.libre3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/** A assinatura do certificado do sensor, com chaves geradas aqui: nenhum certificado de sensor real está no projeto. */
class Libre3CertificateTest {
    private val signer = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }

    private fun fixed(n: BigInteger): ByteArray = n.toByteArray().let { b -> ByteArray(32 - minOf(32, b.size)) + b.takeLast(32) }
    private fun point(key: ECPublicKey) = byteArrayOf(4) + fixed(key.w.affineX) + fixed(key.w.affineY)

    @Test fun `reconhece a chave que assinou e recusa certificado alterado`() {
        val (ours, other) = signer.generateKeyPair() to signer.generateKeyPair()
        val body = ByteArray(76) { it.toByte() }
        val der = Signature.getInstance("SHA256withECDSA").run { initSign(ours.private); update(body); sign() }
        val rLen = der[3].toInt()
        val r = BigInteger(der.copyOfRange(4, 4 + rLen)); val s = BigInteger(der.copyOfRange(6 + rLen, der.size))
        val certificate = body + fixed(r) + fixed(s)
        val keys = listOf(point(other.public as ECPublicKey), point(ours.public as ECPublicKey))
        assertEquals(1, Libre3Certificate.signer(certificate, keys))
        assertNull(Libre3Certificate.signer(certificate.copyOf().also { it[20] = 99 }, keys))
        assertNull(Libre3Certificate.signer(certificate, keys.take(1)))
        assertNull("tamanho errado", Libre3Certificate.signer(certificate.copyOf(139), keys))
    }
}
