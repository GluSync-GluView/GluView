package com.gluview.wearables.core

import com.gluview.wearables.domain.GlucoseReading

/** Tipo lógico de alerta para vibrar no aparelho; independe do canal Android. */
enum class WearableAlertKind { NORMAL, LOW, URGENT_LOW, HIGH, URGENT_HIGH, QUICK_DROP, STALE, PREDICTIVE }

data class GlucosePayload(
    val reading: GlucoseReading?,
    val displayValue: String,
    val deltaText: String,
    val arrow: String,
    val minutesAgo: Int,
    val stale: Boolean
)

sealed interface WearableCommand {
    data class SendGlucose(val payload: GlucosePayload) : WearableCommand
    data class Vibrate(val kind: WearableAlertKind, val patternMs: LongArray = longArrayOf(0, 400, 200, 400)) : WearableCommand
    /**
     * F7.1: alerta do GluView no aparelho — texto + vibração no estilo configurado para este tipo.
     * [atMs] = quando o alerta aconteceu (0 = agora); [notBeforeMs] = quando tentar de novo; [unanswered] = quantas
     * vezes a "chamada" tocou sem resposta; [readingAtMs] = hora da última leitura quando o alerta saiu: só uma
     * leitura depois dela pode dizer que ele já não vale.
     */
    data class Alert(val kind: WearableAlertKind, val title: String, val body: String, val style: VibrationStyle,
                     val attempt: Int = 0, val atMs: Long = 0L, val notBeforeMs: Long = 0L, val unanswered: Int = 0,
                     val readingAtMs: Long = 0L) : WearableCommand {
        /** Até quando ainda vale avisar: o que se prevê ou muda rápido perde o sentido antes. */
        val expiresAtMs: Long get() = atMs + if (kind == WearableAlertKind.PREDICTIVE || kind == WearableAlertKind.QUICK_DROP) SHORT_LIFE_MS else LIFE_MS

        /** Um alerta novo toma o lugar do anterior; "sem sinal" e a glicemia são assuntos diferentes. */
        fun replaces(other: Alert): Boolean = (kind == WearableAlertKind.STALE) == (other.kind == WearableAlertKind.STALE)

        companion object {
            const val LIFE_MS = 30 * 60_000L
            const val SHORT_LIFE_MS = 10 * 60_000L
        }
    }
    /** F7.1: "achar a pulseira" — vibra para a pessoa encontrar. */
    data object Find : WearableCommand
    data object SnoozeAlerts : WearableCommand
    data object RequestBattery : WearableCommand
    data object Ping : WearableCommand
}

data class BatteryStatus(val percent: Int?, val charging: Boolean = false, val atMs: Long = System.currentTimeMillis())

/** Em que pé está a entrega de um alerta. */
enum class AlertPhase {
    DELIVERED, WAITING, UNCONFIRMED,
    /** Não chegou ainda; continua tentando. */
    RETRYING,
    /** Tocou sem resposta; vai tocar de novo. */
    UNANSWERED,
    /** Tocou todas as vezes sem resposta. */
    NO_ANSWER,
    /** Passou do prazo sem chegar. */
    GAVE_UP,
    /** A glicemia normalizou, a pessoa pôs soneca ou veio um alerta mais novo antes de este chegar. */
    DROPPED
}

sealed interface WearableEvent {
    data class Connected(val deviceId: String) : WearableEvent
    data class Disconnected(val deviceId: String, val reason: String? = null) : WearableEvent
    data class Battery(val deviceId: String, val status: BatteryStatus) : WearableEvent
    /** Soneca pedida no próprio aparelho (F7.1). */
    data class SnoozeRequested(val deviceId: String) : WearableEvent
    /** Andamento do alerta de [alertAtMs]. */
    data class AlertProgress(val deviceId: String, val kind: WearableAlertKind, val alertAtMs: Long, val phase: AlertPhase) : WearableEvent
    data class Error(val deviceId: String, val message: String, val recoverable: Boolean = true) : WearableEvent
}
