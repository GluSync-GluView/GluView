package com.gluview.app.data.sibionics

/**
 * Código de 14 letras impresso no sensor do Eco. Guarda lote, número de série e a sensibilidade de fábrica,
 * protegidos por três somas: um código digitado errado não passa.
 *
 * Porte de `SibionicsProbeSensitivity.kt` do JugglucoNG/Glucy (GPL-3.0, commit 62afd53).
 */
internal object EcoSensorCode {
    const val LENGTH = 14
    private const val ALPHABET = "123456789ACDEFGHJKLMNPQRSTUVWXYZ"
    private val IDENTITY_BITS = intArrayOf(1, 2, 3, 4, 18, 6, 7, 8, 9, 19, 11, 12, 13, 14, 16, 17, 0, 5, 10, 15)
    private val SENSITIVITY_BITS = intArrayOf(7, 8, 9, 0, 1, 2, 4, 5, 6, 3)
    /** Fora disto, os projetos de referência tratam o código como inválido. */
    private val SUPPORTED = 0.8..2.5

    /** Sensibilidade de fábrica, ou null se o código não fecha as somas (errado, ou do formato antigo). */
    fun sensitivity(code: String): Double? {
        if (code.length != LENGTH) return null
        val v = code.map(ALPHABET::indexOf)
        if (v.any { it < 0 } || (v[7] + v[11]) % 32 != 1) return null

        val batch = List(4) { (v[it] + v[it + 8]) % 32 }
        val sens = List(3) { (v[it] + v[it + 4] + v[it + 8]) % 32 }
        val tail = v.subList(8, 12)
        if ((batch.sum() + tail.sum() + sens.sum()) % 1024 != v[12] * 32 + v[13]) return null

        val batchBits = permute(batch, IDENTITY_BITS)
        val month = (batchBits shr 11) and 15
        if (month !in 1..12 || ((batchBits shr 15) + month + ((batchBits shr 4) and 127)) % 16 != batchBits and 15) return null
        val serialBits = permute(tail, IDENTITY_BITS)
        val serial = serialBits shr 4
        if ((serial / 2400 + (serial % 2400) / 100 + (serial % 100) / 10 + serial % 10) % 16 != serialBits and 15) return null

        val hundredths = permute(sens.take(2), SENSITIVITY_BITS)
        val packed = sens[0] * 32 + sens[1]
        val digits = packed / 100 + (packed / 10) % 10 + packed % 10
        if (hundredths >= 1000 || sens[2] != (hundredths % 4) * 8 + digits % 8) return null
        return (hundredths / 100.0).takeIf { it in SUPPORTED }
    }

    /** Junta grupos de 5 bits e os reordena: `order[i]` diz de onde sai o bit i, a partir do mais alto. */
    private fun permute(values: List<Int>, order: IntArray): Int {
        val packed = values.fold(0) { acc, value -> (acc shl 5) or value }
        return order.fold(0) { acc, bit -> (acc shl 1) or ((packed shr (order.size - 1 - bit)) and 1) }
    }
}
