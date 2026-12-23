package com.gluview.wear.contract

/**
 * O que o relógio precisa saber para avisar sozinho quando o celular some, descarrega ou fica longe.
 * Vem inteiro do celular: sem este pacote (ou com um que não dá para ler) o relógio não toca alarme próprio.
 */
data class WearAlarmConfig(
    /** Avisar quando a leitura parar de chegar. */
    val noSignal: Boolean,
    /** Avisar baixa e alta com a leitura buscada na nuvem. */
    val lowHigh: Boolean,
    val urgentLowMgdl: Int,
    val lowMgdl: Int,
    val highMgdl: Int,
    val urgentHighMgdl: Int,
    /** Tipo de alerta → vibração [liga, pausa, liga…] ms. Tipo ausente = desligado no celular. */
    val vibrations: Map<String, List<Long>>,
    /** Soneca do celular: nada toca até esta hora. */
    val silencedUntilMs: Long = 0L,
    /** Sensor novo aquecendo: a falta de leitura é esperada até esta hora. */
    val warmupUntilMs: Long = 0L,
    /** Repetir a cada N minutos enquanto a glicemia não sair da faixa; 0 = uma vez só. */
    val repeatMin: Int = 0,
    /** Silêncio noturno do celular (horas 0–23; -1 = desligado) e os tipos que ele cala. */
    val quietStartHour: Int = -1,
    val quietEndHour: Int = -1,
    val quietKinds: Set<String> = emptySet(),
) {
    val anyOn: Boolean get() = noSignal || lowHigh

    fun isQuiet(kind: String, hourOfDay: Int): Boolean {
        if (kind !in quietKinds || quietStartHour !in 0..23 || quietEndHour !in 0..23) return false
        return if (quietStartHour <= quietEndHour) hourOfDay in quietStartHour until quietEndHour
               else hourOfDay >= quietStartHour || hourOfDay < quietEndHour
    }

    fun toMap(): Map<String, Any> = mapOf(
        K_VERSION to VERSION, K_NO_SIGNAL to noSignal, K_LOW_HIGH to lowHigh,
        K_URGENT_LOW to urgentLowMgdl, K_LOW to lowMgdl, K_HIGH to highMgdl, K_URGENT_HIGH to urgentHighMgdl,
        K_VIBRATIONS to vibrations.entries.sortedBy { it.key }.joinToString(";") { (k, v) -> "$k=${v.joinToString(",")}" },
        K_SILENCED to silencedUntilMs, K_WARMUP to warmupUntilMs, K_REPEAT to repeatMin,
        K_QUIET_START to quietStartHour, K_QUIET_END to quietEndHour, K_QUIET_KINDS to quietKinds.sorted().joinToString(",")
    )

    companion object {
        const val VERSION = 1
        const val KIND_STALE = "STALE"
        private const val K_VERSION = "v"
        private const val K_NO_SIGNAL = "noSignal"
        private const val K_LOW_HIGH = "lowHigh"
        private const val K_URGENT_LOW = "urgentLow"
        private const val K_LOW = "low"
        private const val K_HIGH = "high"
        private const val K_URGENT_HIGH = "urgentHigh"
        private const val K_VIBRATIONS = "vibrations"
        private const val K_SILENCED = "silencedUntil"
        private const val K_WARMUP = "warmupUntil"
        private const val K_REPEAT = "repeatMin"
        private const val K_QUIET_START = "quietStart"
        private const val K_QUIET_END = "quietEnd"
        private const val K_QUIET_KINDS = "quietKinds"

        /** Faltou campo, tipo errado, limites fora de ordem ou versão mais nova → null (sem alarme próprio). */
        fun fromMap(map: Map<String, Any?>): WearAlarmConfig? {
            val version = map[K_VERSION] as? Int ?: return null
            if (version > VERSION) return null
            val ul = map[K_URGENT_LOW] as? Int ?: return null
            val lo = map[K_LOW] as? Int ?: return null
            val hi = map[K_HIGH] as? Int ?: return null
            val uh = map[K_URGENT_HIGH] as? Int ?: return null
            if (!(ul < lo && lo < hi && hi < uh)) return null
            return WearAlarmConfig(
                noSignal = map[K_NO_SIGNAL] as? Boolean ?: return null,
                lowHigh = map[K_LOW_HIGH] as? Boolean ?: return null,
                urgentLowMgdl = ul, lowMgdl = lo, highMgdl = hi, urgentHighMgdl = uh,
                vibrations = (map[K_VIBRATIONS] as? String ?: return null).split(';').filter { it.contains('=') }.associate { e ->
                    e.substringBefore('=') to e.substringAfter('=').split(',').mapNotNull { it.trim().toLongOrNull()?.takeIf { ms -> ms >= 0 } }
                },
                silencedUntilMs = (map[K_SILENCED] as? Number)?.toLong() ?: 0L,
                warmupUntilMs = (map[K_WARMUP] as? Number)?.toLong() ?: 0L,
                repeatMin = (map[K_REPEAT] as? Int)?.coerceIn(0, 120) ?: 0,
                quietStartHour = map[K_QUIET_START] as? Int ?: -1,
                quietEndHour = map[K_QUIET_END] as? Int ?: -1,
                quietKinds = (map[K_QUIET_KINDS] as? String).orEmpty().split(',').filter { it.isNotBlank() }.toSet(),
            )
        }
    }
}
