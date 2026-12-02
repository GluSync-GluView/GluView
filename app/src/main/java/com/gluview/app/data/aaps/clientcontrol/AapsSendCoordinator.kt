package com.gluview.app.data.aaps.clientcontrol

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.diary.InsulinKind
import com.gluview.app.data.local.entity.EventLogEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * Plano 25, L1.10e — o envio de um registro do diário ao AAPS, em passos que a pessoa vê:
 * pergunta → o AAPS prepara e escreve as linhas → a pessoa confirma → o AAPS grava.
 *
 * Só carbo e insulina RÁPIDA (a basal de caneta não entra no IOB do AAPS), só registros novos
 * feitos no GluView, só com a integração ligada e o GluView pareado. Edição ou exclusão de algo que
 * já foi ao AAPS não chega lá (o papel "Assistente de refeição" não apaga): o GluView avisa.
 */
@Singleton
class AapsSendCoordinator @Inject constructor(
    private val service: AapsClientService,
    private val preferences: AppPreferences
) {
    sealed interface State {
        data object Idle : State
        data class Ask(val entry: EventLogEntity) : State
        data class Working(val entry: EventLogEntity) : State
        data class Confirm(val entry: EventLogEntity, val bolusId: Long, val lines: List<String>) : State
        /** [afterCommit]: a falta de resposta veio DEPOIS da confirmação — o AAPS pode ter gravado. */
        data class Finished(val result: AapsClientService.SendResult, val afterCommit: Boolean = false) : State
        data object ChangedAfterSent : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Chamado depois de salvar no diário. */
    suspend fun onSaved(entry: EventLogEntity, isNew: Boolean, replacedUuid: String?) {
        if (!enabled()) return
        if (replacedUuid != null && service.wasSent(replacedUuid)) { _state.value = State.ChangedAfterSent; return }
        if (!isNew || doseOf(entry) == null || entry.source == EventLogEntity.SOURCE_AAPS) return
        if (_state.value is State.Idle) _state.value = State.Ask(entry)
    }

    /** Chamado ao apagar do diário. */
    suspend fun onDeleted(entry: EventLogEntity) {
        if (enabled() && service.wasSent(entry.uuid)) _state.value = State.ChangedAfterSent
    }

    fun send() {
        val ask = _state.value as? State.Ask ?: return
        val (insulin, carbs) = doseOf(ask.entry) ?: run { _state.value = State.Idle; return }
        _state.value = State.Working(ask.entry)
        scope.launch {
            _state.value = when (val r = service.prepareRecord(insulin, carbs, ask.entry.occurredAt, ask.entry.notes.take(200))) {
                is AapsClientService.SendResult.Prepared -> State.Confirm(ask.entry, r.bolusId, r.lines)
                else -> State.Finished(r)
            }
        }
    }

    fun confirm() {
        val c = _state.value as? State.Confirm ?: return
        _state.value = State.Working(c.entry)
        scope.launch {
            val r = service.commit(c.bolusId)
            if (r is AapsClientService.SendResult.Done) service.markSent(c.entry.uuid)
            _state.value = State.Finished(r, afterCommit = true)
        }
    }

    /** Fechar sem confirmar: o que o AAPS preparou vence sozinho, nada é gravado lá. */
    fun dismiss() { _state.value = State.Idle }

    private suspend fun enabled(): Boolean =
        AapsClientControl.available && preferences.aapsIntegration.first() && service.pairing() != null

    companion object {
        /** (insulina, carbo) do registro, ou null quando não é dose para o AAPS. */
        fun doseOf(e: EventLogEntity): Pair<Double, Int>? = when {
            e.deleted -> null
            e.type == DiaryType.MEAL.key && e.value >= 1.0 -> 0.0 to e.value.roundToInt()
            e.type == DiaryType.INSULIN.key && InsulinKind.of(e.subtype) == InsulinKind.RAPID && e.value > 0.0 -> e.value to 0
            else -> null
        }
    }
}
