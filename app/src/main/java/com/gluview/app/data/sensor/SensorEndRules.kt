package com.gluview.app.data.sensor

/** Avisos antes do fim do prazo do sensor. [minutesBefore] conta até o prazo do fabricante. */
enum class SensorEndStage(val minutesBefore: Int) { DAY(24 * 60), HOURS(2 * 60), END(0) }

/** O que já foi avisado para um sensor. Guardado como texto ("chave|início|avisos"). */
data class SensorEndRecord(val sensorKey: String, val startMs: Long, val shown: Set<SensorEndStage>) {
    fun encode(): String = "${sensorKey.replace('|', '_')}|$startMs|${shown.joinToString(",") { it.name }}"

    companion object {
        fun decode(raw: String?): SensorEndRecord? {
            val p = raw?.split('|') ?: return null
            if (p.size != 3) return null
            val start = p[1].toLongOrNull() ?: return null
            return SensorEndRecord(p[0], start, p[2].split(',').mapNotNull { n -> SensorEndStage.entries.firstOrNull { it.name == n } }.toSet())
        }
    }
}

/**
 * Quando avisar que o prazo do sensor está acabando. Regra pura: não bloqueia nada e não diz que o
 * sensor vai parar — o prazo é o do fabricante, e o GluView continua lendo enquanto houver sinal.
 */
object SensorEndRules {
    /** O início recalculado pelo app balança alguns minutos; diferença maior que isto é outro sensor. */
    const val SAME_SENSOR_TOLERANCE_MS = 6 * 3_600_000L
    /** Prazo que acabou há mais que isto não vira aviso (celular ficou dias desligado). */
    const val LATE_LIMIT_MS = 12 * 3_600_000L

    /** [show] = aviso a mostrar agora (null = nenhum); [record] = o que guardar. */
    data class Result(val show: SensorEndStage?, val minutesLeft: Int, val record: SensorEndRecord)

    /** null = sem início ou sem prazo conhecido: não há o que afirmar. */
    fun check(sensorKey: String, startMs: Long, lifeMinutes: Int, saved: SensorEndRecord?, nowMs: Long): Result? {
        if (startMs <= 0L || lifeMinutes <= 0 || startMs > nowMs + SAME_SENSOR_TOLERANCE_MS) return null
        val endMs = startMs + lifeMinutes * 60_000L
        val leftMs = endMs - nowMs
        val left = Math.floorDiv(leftMs, 60_000L).toInt()
        val passed = SensorEndStage.entries.filter { leftMs <= it.minutesBefore * 60_000L }.toSet()
        val key = sensorKey.replace('|', '_')
        val same = saved != null && saved.sensorKey == key && kotlin.math.abs(saved.startMs - startMs) < SAME_SENSOR_TOLERANCE_MS
        // Primeira vez que o app vê este sensor: o que já passou não vira aviso atrasado.
        if (!same) return Result(null, left, SensorEndRecord(key, startMs, passed))
        val pending = passed - saved!!.shown
        // O início fica o da primeira vez, para pequenas correções somadas não virarem “outro sensor”.
        val record = saved.copy(shown = saved.shown + passed)
        // Com vários pendentes (celular desligado), só o mais recente interessa.
        val show = pending.maxByOrNull { it.ordinal }?.takeIf { it != SensorEndStage.END || -leftMs <= LATE_LIMIT_MS }
        return Result(show, left, record)
    }
}
