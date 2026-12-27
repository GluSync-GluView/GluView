package com.gluview.app.wearables.hub

import android.content.Context
import com.gluview.wearables.core.AlertPhase
import com.gluview.wearables.core.WearableAlertKind
import com.gluview.wearables.core.WearableCommand
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** Em que pé ficou o alerta de [alertAtMs]. */
data class AlertDelivery(val kind: WearableAlertKind, val alertAtMs: Long, val phase: AlertPhase) {
    fun encode() = "${kind.name};$alertAtMs;${phase.name}"

    companion object {
        fun decode(text: String?): AlertDelivery? = runCatching {
            val (kind, at, phase) = text!!.split(';')
            AlertDelivery(WearableAlertKind.valueOf(kind), at.toLong(), AlertPhase.valueOf(phase))
        }.getOrNull()
    }
}

/** O último alerta de um aparelho e a última falha, que continua à vista depois de uma entrega boa. */
data class DeliveryStatus(val last: AlertDelivery? = null, val failure: AlertDelivery? = null) {

    fun next(d: AlertDelivery): DeliveryStatus = arrived(d).step(d)

    /** O relógio leu agora o que já contava como falha. */
    private fun arrived(d: AlertDelivery): DeliveryStatus =
        if (d.phase == AlertPhase.DELIVERED && failure?.alertAtMs == d.alertAtMs && failure?.kind == d.kind) copy(failure = null) else this

    private fun step(d: AlertDelivery): DeliveryStatus = when (d.phase) {
        AlertPhase.GAVE_UP, AlertPhase.NO_ANSWER -> DeliveryStatus(d, d)
        // Deixou de valer antes de chegar. Se nem houve tentativa, ou se tocou, não é falha de entrega.
        AlertPhase.DROPPED -> when {
            last?.alertAtMs != d.alertAtMs -> this
            last.phase == AlertPhase.RETRYING -> DeliveryStatus(d, d)
            else -> copy(last = d)
        }
        // O relógio pode buscar antes de a espera ser anotada: já chegou.
        AlertPhase.WAITING -> if (last?.phase == AlertPhase.DELIVERED && last.alertAtMs == d.alertAtMs) this else arrivedOrMissed(d)
        else -> arrivedOrMissed(d)
    }

    /** [d] é o último; se o anterior ainda esperava o relógio, por ora não chegou. */
    private fun arrivedOrMissed(d: AlertDelivery) =
        DeliveryStatus(d, last?.takeIf { it.phase == AlertPhase.WAITING && it.alertAtMs != d.alertAtMs } ?: failure)

    /** O alerta que ainda pode chegar; a fila vive na memória, então passado o prazo ele já não existe. */
    fun pending(nowMs: Long): AlertDelivery? = last?.takeIf {
        nowMs - it.alertAtMs < when (it.phase) {
            AlertPhase.RETRYING, AlertPhase.UNANSWERED -> WearableCommand.Alert.LIFE_MS
            AlertPhase.WAITING -> WatchAlertBoard.TTL_MS
            else -> 0L
        }
    }

    /** A falha a mostrar: a guardada, o que o relógio não buscou, ou a tentativa que parou porque o app foi encerrado. */
    fun lastFailure(nowMs: Long): AlertDelivery? =
        (last?.takeIf { (it.phase == AlertPhase.RETRYING || it.phase == AlertPhase.WAITING) && pending(nowMs) == null } ?: failure)
            ?.takeIf { nowMs - it.alertAtMs < SHOW_MS }

    companion object { const val SHOW_MS = 7 * 24 * 3_600_000L }
}

/** Guarda, por tipo de aparelho, se os alertas chegaram: a tela "Alertas no pulso e no relógio" mostra. */
@Singleton
class AlertDeliveryLog @Inject constructor(@ApplicationContext context: Context) {
    private val file = context.getSharedPreferences("gluview_wearable_deliveries", Context.MODE_PRIVATE)
    private val _status = MutableStateFlow(WearableFamily.entries.associateWith { f ->
        DeliveryStatus(AlertDelivery.decode(file.getString("${f.id}_last", null)), AlertDelivery.decode(file.getString("${f.id}_failure", null)))
    })
    val status: StateFlow<Map<WearableFamily, DeliveryStatus>> = _status.asStateFlow()

    @Synchronized
    fun note(family: WearableFamily, d: AlertDelivery) {
        val next = (_status.value[family] ?: DeliveryStatus()).next(d)
        _status.update { it + (family to next) }
        file.edit().putString("${family.id}_last", next.last?.encode()).putString("${family.id}_failure", next.failure?.encode()).apply()
    }
}
