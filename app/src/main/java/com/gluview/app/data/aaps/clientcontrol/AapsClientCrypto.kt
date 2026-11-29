package com.gluview.app.data.aaps.clientcontrol

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Plano 25, L1.10c — a criptografia do canal de clientes do AndroidAPS 4.0, igual byte a byte
 * (`core/nssdk/.../utils/ClientControlCrypto.kt`, `ClientControlPairingCrypto.kt`,
 * `ClientControlKeyExchangeCrypto.kt`; vetores em `ClientControlCryptoVectorsTest.kt`):
 * - assinatura: HMAC-SHA256 do texto canônico (UTF-8), em hex minúsculo;
 * - oferta do PIN: PBKDF2-HMAC-SHA256 (200 000 iterações, 256 bits) → AES-256-GCM (IV de 12 bytes à
 *   parte, etiqueta de 128 bits COLADA no fim do texto cifrado);
 * - troca de chave: ECDH P-256 (chave pública "RAW" = ponto não comprimido 0x04‖X‖Y, em Base64) →
 *   HKDF-SHA256 (sal = segredo antigo, info = "aaps-clientcontrol-key-v1|clientId|pubCliente|pubMestre")
 *   → 64 bytes: os 32 primeiros são o segredo novo, os 32 seguintes a chave do token.
 *
 * Só classes padrão do Java/Android: sem biblioteca nova no APK.
 */
object AapsClientCrypto {
    private const val KDF_ITERATIONS = 200_000
    private const val KEY_BYTES = 32
    private const val GCM_TAG_BITS = 128
    private const val CURVE = "secp256r1"
    private const val HKDF_INFO_PREFIX = "aaps-clientcontrol-key-v1"
    private const val MAX_SKEW_MS = 5L * 60L * 1000L
    private const val HEX = "0123456789abcdef"

    // ── HMAC ──

    fun sign(secret: ByteArray, canonical: String): String = bytesToHex(hmac(secret, canonical.toByteArray(Charsets.UTF_8)))

    /** Comparação em tempo constante (a assinatura esperada tem sempre 64 caracteres). */
    fun verify(secret: ByteArray, canonical: String, signature: String): Boolean =
        MessageDigest.isEqual(sign(secret, canonical).toByteArray(), signature.toByteArray())

    fun timestampWithinSkew(timestamp: Long, now: Long): Boolean = kotlin.math.abs(now - timestamp) <= MAX_SKEW_MS

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    fun bytesToHex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) { val v = b.toInt() and 0xFF; out.append(HEX[v ushr 4]).append(HEX[v and 0x0F]) }
        return out.toString()
    }

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "hex de tamanho ímpar" }
        return ByteArray(hex.length / 2) { i ->
            val hi = Character.digit(hex[i * 2], 16); val lo = Character.digit(hex[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "caractere não hex" }
            ((hi shl 4) or lo).toByte()
        }
    }

    // ── Oferta do PIN (PBKDF2 + AES-GCM) ──

    fun wrap(plaintext: ByteArray, pin: String, salt: ByteArray, iv: ByteArray): ByteArray =
        aesGcm(Cipher.ENCRYPT_MODE, pinKey(pin, salt), iv).doFinal(plaintext)

    /** null = PIN errado (ou oferta adulterada): a etiqueta do GCM não confere. */
    fun unwrap(ciphertext: ByteArray, pin: String, salt: ByteArray, iv: ByteArray): ByteArray? =
        runCatching { aesGcm(Cipher.DECRYPT_MODE, pinKey(pin, salt), iv).doFinal(ciphertext) }.getOrNull()

    private fun pinKey(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, KDF_ITERATIONS, KEY_BYTES * 8)
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }

    private fun aesGcm(mode: Int, key: ByteArray, iv: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv)) }

    // ── Troca de chave (ECDH P-256 + HKDF) ──

    class KeyPair(val publicKey: String, val privateKey: ByteArray) {
        override fun toString(): String = "KeyPair(publicKey=$publicKey, privateKey=****)"
    }

    class Keys(val secret: ByteArray, val tokenKey: ByteArray) {
        override fun toString(): String = "Keys(****)"
    }

    fun newKeyPair(): KeyPair {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(CURVE)) }.generateKeyPair()
        return KeyPair(b64(rawPublicKey(pair.public as ECPublicKey)), pair.private.encoded)
    }

    fun deriveKeys(
        privateKey: ByteArray,
        otherPublicKey: String,
        oldSecret: ByteArray,
        clientId: String,
        clientPublicKey: String,
        masterPublicKey: String
    ): Keys {
        val kf = KeyFactory.getInstance("EC")
        val own = kf.generatePrivate(PKCS8EncodedKeySpec(privateKey))
        val other = kf.generatePublic(ECPublicKeySpec(decodeRawPoint(unb64(otherPublicKey)), curveParams()))
        val shared = KeyAgreement.getInstance("ECDH").apply { init(own); doPhase(other, true) }.generateSecret()
        val info = "$HKDF_INFO_PREFIX|$clientId|$clientPublicKey|$masterPublicKey".toByteArray(Charsets.UTF_8)
        val okm = hkdf(salt = oldSecret, ikm = shared, info = info, length = 2 * KEY_BYTES)
        return Keys(okm.copyOfRange(0, KEY_BYTES), okm.copyOfRange(KEY_BYTES, 2 * KEY_BYTES))
    }

    /** O token que o AAPS manda cifrado na resposta da troca de chave; null se não abrir. */
    fun decryptToken(tokenKey: ByteArray, iv: String, sealed: String): String? =
        runCatching { String(aesGcm(Cipher.DECRYPT_MODE, tokenKey, unb64(iv)).doFinal(unb64(sealed)), Charsets.UTF_8) }.getOrNull()

    /** HKDF-SHA256 (RFC 5869). */
    internal fun hkdf(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var counter = 1
        while (out.size() < length) {
            t = hmac(prk, t + info + byteArrayOf(counter.toByte()))
            out.write(t)
            counter++
        }
        return out.toByteArray().copyOf(length)
    }

    private fun curveParams(): ECParameterSpec =
        AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec(CURVE)) }.getParameterSpec(ECParameterSpec::class.java)

    /** Ponto não comprimido 0x04‖X‖Y, 65 bytes (o formato RAW do AAPS). */
    internal fun rawPublicKey(key: ECPublicKey): ByteArray =
        byteArrayOf(0x04) + fixed32(key.w.affineX) + fixed32(key.w.affineY)

    private fun decodeRawPoint(raw: ByteArray): ECPoint {
        require(raw.size == 65 && raw[0] == 0x04.toByte()) { "chave pública EC inválida" }
        return ECPoint(BigInteger(1, raw.copyOfRange(1, 33)), BigInteger(1, raw.copyOfRange(33, 65)))
    }

    private fun fixed32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)   // sinal a mais
            else -> ByteArray(32 - b.size) + b
        }
    }

    fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    fun unb64(text: String): ByteArray = Base64.getDecoder().decode(text)
}
