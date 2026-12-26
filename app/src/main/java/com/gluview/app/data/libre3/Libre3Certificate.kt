package com.gluview.app.data.libre3

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec

/**
 * Assinatura do certificado do sensor (140 bytes: 11 de cabeçalho, 65 da chave pública, 64 da assinatura ECDSA P-256 dos
 * 76 anteriores), com as chaves públicas do fabricante publicadas no DiaBLE (`patchSigningKeys`, MIT).
 *
 * Só vai para o log: nenhum certificado de sensor real passou por aqui ainda, e recusar por engano deixaria a pessoa sem
 * leitura. Com um log de sensor verdadeiro conferindo, dá para passar a recusar os outros.
 */
internal object Libre3Certificate {
    private const val SIGNED = 76
    private val KEYS = listOf(
        "04B69D1734F5E425BCC0576AD1F727C1311C90B6EA986F006E7E9F9096F6A8284F12BF7DDFE154A3F1D45A0F2734ECABCA6B9EB56EE4ECCA87853AD853B6A64180",
        "04A2D8478990945F70A9570ADE07B155BC904D2D380647587B12391701309BD10B5990C4C47C47F1F08046CB6F2DE0748D1FA7F73790EC9D8DD637212778528838"
    ).map { hex -> hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }

    /** Índice da chave que assinou, ou null se nenhuma confere. */
    fun signer(certificate: ByteArray, keys: List<ByteArray> = KEYS): Int? {
        if (certificate.size != Libre3Native.LEN_PATCH_CERTIFICATE) return null
        val signed = certificate.copyOf(SIGNED)
        val r = BigInteger(1, certificate.copyOfRange(SIGNED, SIGNED + 32)).toByteArray()
        val s = BigInteger(1, certificate.copyOfRange(SIGNED + 32, SIGNED + 64)).toByteArray()
        val der = byteArrayOf(0x30, (r.size + s.size + 4).toByte(), 2, r.size.toByte()) + r + byteArrayOf(2, s.size.toByte()) + s
        return keys.indices.firstOrNull { i -> runCatching { verify(keys[i], signed, der) }.getOrDefault(false) }
    }

    private fun verify(point: ByteArray, data: ByteArray, der: ByteArray): Boolean {
        val curve = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)
        val key = ECPublicKeySpec(ECPoint(BigInteger(1, point.copyOfRange(1, 33)), BigInteger(1, point.copyOfRange(33, 65))), curve)
        return Signature.getInstance("SHA256withECDSA").run {
            initVerify(KeyFactory.getInstance("EC").generatePublic(key)); update(data); verify(der)
        }
    }
}
