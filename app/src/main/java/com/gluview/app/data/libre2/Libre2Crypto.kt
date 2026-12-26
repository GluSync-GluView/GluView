package com.gluview.app.data.libre2

// ── Hex helpers (top-level: acessíveis em todo o pacote data.libre2 sem import) ──
fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/** Dois bytes, o menor primeiro, num número de 0 a 65535. Sem a máscara, um byte de 0x80 para cima vira negativo e apaga o outro. */
internal fun u16(low: Byte, high: Byte): Int = (low.toInt() and 0xFF) or ((high.toInt() and 0xFF) shl 8)

fun hexToBytes(hex: String): ByteArray {
    val clean = hex.trim().removePrefix("0x").filter { !it.isWhitespace() }
    require(clean.length % 2 == 0) { "Hex de comprimento ímpar: '${hex.take(16)}…'" }
    return ByteArray(clean.length / 2) {
        clean.substring(it * 2, it * 2 + 2).toInt(16).toByte()
    }
}
