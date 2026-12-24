package com.gluview.app.domain.model

enum class GlucoseZone {
    URGENT_LOW,   // < 55
    LOW,          // 55–69
    NORMAL,       // 70–180
    HIGH,         // 181–250
    URGENT_HIGH,  // > 250
    QUICK_DROP,   // seta DoubleDown com a glicemia ainda acima da baixa
    STALE;        // sensor sem sinal / dados antigos

    companion object {
        fun fromStatus(status: String, isStale: Boolean, arrow: String = ""): GlucoseZone {
            if (isStale) return STALE
            // A baixa vem antes da seta: 45 ↓↓ é baixa urgente, não "queda rápida".
            return when {
                status == "urgent_low" -> URGENT_LOW
                status == "low"        -> LOW
                arrow == "↓↓"          -> QUICK_DROP
                status == "high"       -> HIGH
                status == "urgent_high" -> URGENT_HIGH
                else                   -> NORMAL
            }
        }
    }
}
