package com.gluview.app.data.aaps.clientcontrol

/**
 * O que falta resolver com o AndroidAPS, pelo id da linha do diário (o uuid pode trocar quando a nuvem confirma).
 * Fica nas preferências: sobrevive a fechar o app e a reiniciar o celular.
 */
data class AapsOutbox(
    /** Falta perguntar se vai, na ordem em que foram salvos. */
    val pending: List<Long> = emptyList(),
    /** A pessoa confirmou e o AAPS não respondeu: ele pode ter gravado. */
    val unsure: List<Long> = emptyList()
) {
    val size: Int get() = pending.size + unsure.size
    operator fun contains(id: Long): Boolean = id in pending || id in unsure
    operator fun minus(id: Long) = AapsOutbox(pending - id, unsure - id)
    fun asking(id: Long) = AapsOutbox(if (id in pending) pending else pending + id, unsure - id)
    fun sending(id: Long) = AapsOutbox(pending - id, if (id in unsure) unsure else unsure + id)
    fun moved(from: Long, to: Long) = AapsOutbox(pending.map { if (it == from) to else it }, unsure.map { if (it == from) to else it })

    fun encode(): String = pending.joinToString(",") + "|" + unsure.joinToString(",")

    companion object {
        fun decode(raw: String?): AapsOutbox {
            val parts = raw.orEmpty().split("|").map { part -> part.split(",").mapNotNull(String::toLongOrNull) }
            return AapsOutbox(parts.first(), parts.getOrNull(1).orEmpty())
        }
    }
}
