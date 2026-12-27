package com.gluview.app.wearables.hub

import com.gluview.wearables.core.SendResult

/** O que se sabe agora do aparelho. Relógio só conta como pareado se deu sinal de vida. */
enum class WearablePairing {
    CHECKING, PAIRED, NOT_PAIRED,
    /** Garmin e Zepp OS: o servidor web local, de onde eles buscam, está desligado. */
    SERVER_OFF,
    /** Garmin e Zepp OS: nenhuma consulta nos últimos [RECENT_MS]. */
    NOT_SEEN,
    /** Wear OS: nenhum relógio conectado. */
    NO_WATCH,
    /** Wear OS: relógio conectado, sem o GluView nele. */
    APP_MISSING;

    companion object {
        /** O app consulta a cada minuto e o mostrador da Garmin a cada 5. */
        const val RECENT_MS = 10 * 60_000L

        fun ofPolling(serverOn: Boolean, lastSeenMs: Long, nowMs: Long): WearablePairing = when {
            !serverOn -> SERVER_OFF
            lastSeenMs > 0L && nowMs - lastSeenMs < RECENT_MS -> PAIRED
            else -> NOT_SEEN
        }
    }
}

/** Resultado do botão "Testar". */
enum class AlertTestResult {
    DELIVERED,
    /** Wear OS: a mensagem saiu e o relógio não confirmou. */
    UNCONFIRMED,
    /** A "chamada" tocou e ninguém respondeu. */
    NO_ANSWER,
    SERVER_OFF,
    /** Garmin e Zepp OS: o relógio não buscou o alerta no prazo. */
    NOT_READ,
    FAILED;

    companion object {
        fun of(r: SendResult): AlertTestResult = when (r) {
            SendResult.DELIVERED -> DELIVERED
            SendResult.UNCONFIRMED -> UNCONFIRMED
            SendResult.NO_ANSWER -> NO_ANSWER
            SendResult.WAITING -> NOT_READ
            SendResult.FAILED -> FAILED
        }
    }
}
