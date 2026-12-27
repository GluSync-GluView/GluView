package com.gluview.app.data.aaps.clientcontrol

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.diary.InsulinKind
import com.gluview.app.data.local.dao.EventLogDao
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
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
 *
 * Cada registro entra numa fila gravada ([AapsOutbox]) e é perguntado um a um: refeição e insulina seguidas, ou
 * vindas do relógio com o app fechado, não se perdem.
 */
@Singleton
class AapsSendCoordinator @Inject constructor(
    private val service: AapsRecordChannel,
    private val preferences: AppPreferences,
    private val dao: EventLogDao,
    private val notifications: NotificationHelper,
    private val logger: AppLogger
) {
    sealed interface State {
        /** O registro de que a janela trata. */
        val entry: EventLogEntity? get() = null

        data object Idle : State
        /** [more]: quantos ainda serão perguntados depois deste. */
        data class Ask(override val entry: EventLogEntity, val more: Int = 0) : State
        data class Working(override val entry: EventLogEntity) : State
        data class Confirm(override val entry: EventLogEntity, val bolusId: Long, val lines: List<String>) : State
        /** [maybeThere]: a falta de resposta veio DEPOIS da confirmação — o AAPS pode ter gravado. */
        data class Finished(override val entry: EventLogEntity, val result: AapsClientService.SendResult, val maybeThere: Boolean = false) : State
        /** Confirmado antes e nunca respondido: só a pessoa pode ver se está no AAPS. */
        data class Check(override val entry: EventLogEntity) : State
        data object ChangedAfterSent : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Uma decisão por vez: salvar, receber do AAPS e tocar na janela mexem na mesma fila. */
    private val lock = Mutex()
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** "Depois": estes só voltam quando o app abrir de novo ou a pessoa tocar na chamada do diário. */
    private val later: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    @Volatile private var visible = false
    private var changedWaiting = false

    /** O que o diário marca: só os registros da conta aberta, e nada sem a integração e o pareamento. */
    val outbox: Flow<AapsOutbox> = combine(preferences.aapsIntegration, preferences.aapsOutbox, preferences.userEmail) { _, box, owner ->
        if (!enabled()) AapsOutbox()
        else AapsOutbox(box.pending.filter { dose(it)?.ownerEmail == owner }, box.unsure.filter { dose(it)?.ownerEmail == owner })
    }

    /**
     * Chamado depois de salvar no diário. [before]: como o registro era, ou null se é novo. [doseChanged]: a mudança
     * alterou o que o AAPS conta (dose, tipo ou hora).
     */
    suspend fun onSaved(entry: EventLogEntity, before: EventLogEntity?, doseChanged: Boolean): Unit = lock.withLock {
        val there = before != null && maybeThere(before)
        if (before != null && before.id != entry.id) {
            preferences.updateAapsOutbox { it.moved(before.id, entry.id) }
            if (there && service.wasSent(before.uuid)) service.markSent(entry.uuid)
        }
        if (!enabled()) return@withLock
        when {
            there -> if (doseChanged) changedWaiting = true
            // Nova, ou que só agora virou dose (a refeição salva sem carboidrato, a insulina com o tipo corrigido).
            (before == null || doseOf(before) == null) && doseOf(entry) != null && entry.source != EventLogEntity.SOURCE_AAPS -> {
                preferences.updateAapsOutbox { it.asking(entry.id) }
                logger.usage(LOG, "Registro na fila do AndroidAPS", about(entry))
            }
        }
        // A pergunta aberta mostraria o valor de antes.
        if (before != null) closeQuestion(before.id)
        offer()
    }

    /** Chamado ao apagar do diário. */
    suspend fun onDeleted(entry: EventLogEntity) = lock.withLock {
        if (enabled() && maybeThere(entry)) changedWaiting = true
        preferences.updateAapsOutbox { it - entry.id }
        closeQuestion(entry.id)
        offer()
    }

    /** O AAPS mostrou que já tem [entry] (chegou pela nuvem, ou a resposta se perdeu): enviar contaria duas vezes. */
    suspend fun onEcho(entry: EventLogEntity) = lock.withLock {
        service.markSent(entry.uuid)
        preferences.updateAapsOutbox { it - entry.id }
        logger.usage(LOG, "O AndroidAPS já tem o registro: saiu da fila", about(entry))
        closeQuestion(entry.id)
        offer()
    }

    /** O app apareceu na tela (ou saiu dela). Ao abrir, pergunta o que ficou na fila, também depois de reiniciar o celular. */
    fun onScreen(on: Boolean) {
        visible = on
        if (on) askAgain()
    }

    /** Pergunta de novo também os deixados para depois. */
    fun askAgain() {
        later.clear()
        scope.launch { lock.withLock { offer() } }
    }

    fun send() {
        val ask = _state.value as? State.Ask ?: return
        if (!_state.compareAndSet(ask, State.Working(ask.entry))) return
        scope.launch {
            val e = unchanged(ask.entry) ?: return@launch next()
            val (insulin, carbs) = doseOf(e) ?: return@launch next()
            val r = answer { service.prepareRecord(insulin, carbs, e.occurredAt, e.notes.take(200)) }
            logger.usage(LOG, "AndroidAPS preparou o registro", about(e) + ("resposta" to "$r"))
            _state.value = if (r is AapsClientService.SendResult.Prepared) State.Confirm(e, r.bolusId, r.lines) else State.Finished(e, r)
        }
    }

    fun confirm() {
        val c = _state.value as? State.Confirm ?: return
        if (!_state.compareAndSet(c, State.Working(c.entry))) return
        scope.launch {
            val e = unchanged(c.entry) ?: return@launch next()
            // Gravado antes de mandar: se o app morrer no meio, o registro volta como "confira", nunca como "enviar".
            preferences.updateAapsOutbox { it.sending(e.id) }
            val r = answer { service.commit(c.bolusId) }
            logger.usage(LOG, "Registro confirmado no AndroidAPS", about(e) + ("resposta" to "$r"))
            val nothingThere = r is AapsClientService.SendResult.Refused || r is AapsClientService.SendResult.NotPaired
            _state.value = when {
                r is AapsClientService.SendResult.Done || service.wasSent(e.uuid) -> {
                    service.markSent(e.uuid)
                    preferences.updateAapsOutbox { it - e.id }
                    State.Finished(e, AapsClientService.SendResult.Done)
                }
                nothingThere -> { preferences.updateAapsOutbox { it.asking(e.id) }; State.Finished(e, r) }
                else -> State.Finished(e, r, maybeThere = true)
            }
        }
    }

    /** "Não enviar": sai da fila de vez. */
    fun discard() = decide<State.Ask> { s ->
        preferences.updateAapsOutbox { it - s.entry.id }
        logger.usage(LOG, "A pessoa escolheu não enviar ao AndroidAPS", about(s.entry))
    }

    /** A pessoa olhou no AAPS: o registro está lá, ou não está (e volta a ser oferecido). */
    fun checked(there: Boolean) = decide<State.Check> { s ->
        if (there) service.markSent(s.entry.uuid)
        preferences.updateAapsOutbox { if (there) it - s.entry.id else it.asking(s.entry.id) }
        logger.usage(LOG, "A pessoa conferiu no AndroidAPS", about(s.entry) + ("está lá" to "$there"))
    }

    /** Fecha a janela. O que não foi decidido continua na fila; o que o AAPS preparou vence sozinho. */
    fun dismiss() = decide<State> { s -> s.entry?.let { later += it.id } }

    private inline fun <reified S : State> decide(crossinline act: suspend (S) -> Unit) {
        val shown = _state.value as? S ?: return
        if (shown is State.Working || shown is State.Idle) return
        scope.launch {
            lock.withLock {
                // O segundo toque chega com a janela já trocada: não decide pelo registro seguinte.
                if (_state.value !== shown) return@withLock
                act(shown)
                _state.compareAndSet(shown, State.Idle)
                offer()
            }
        }
    }

    private suspend fun next() = lock.withLock { _state.value = State.Idle; offer() }

    /** Mostra o próximo que falta decidir; com o app fora da tela, avisa numa notificação. */
    private suspend fun offer() {
        val on = enabled()
        if (!visible) {
            val n = if (on && preferences.aapsQueueNotify.first()) waiting(preferences.aapsOutbox.first().pending).size else 0
            if (n > 0) notifications.showAapsQueue(n) else notifications.cancelAapsQueue()
            return
        }
        notifications.cancelAapsQueue()
        if (!on || _state.value !is State.Idle) return
        if (changedWaiting) { changedWaiting = false; _state.value = State.ChangedAfterSent; return }
        val box = preferences.aapsOutbox.first()
        val ask = waiting(box.pending)
        _state.value = ask.firstOrNull()?.let { State.Ask(it, ask.size - 1) }
            ?: waiting(box.unsure).firstOrNull()?.let { State.Check(it) } ?: return
    }

    /** Os registros de [ids] a perguntar agora; o que saiu do diário ou deixou de ser dose sai da fila. */
    private suspend fun waiting(ids: List<Long>): List<EventLogEntity> {
        val owner = preferences.userEmail.first()
        return ids.mapNotNull { id ->
            dose(id) ?: run { preferences.updateAapsOutbox { it - id }; null }
        }.filter { it.ownerEmail == owner && it.id !in later }
    }

    private suspend fun dose(id: Long): EventLogEntity? = dao.getById(id)?.takeIf { doseOf(it) != null }

    /** O registro como está agora, ou null se mudou ou saiu da fila desde a pergunta: a pessoa confirmaria outra coisa. */
    private suspend fun unchanged(shown: EventLogEntity): EventLogEntity? = dose(shown.id)?.takeIf {
        doseOf(it) == doseOf(shown) && it.occurredAt == shown.occurredAt && shown.id in preferences.aapsOutbox.first().pending
    }

    private suspend fun maybeThere(e: EventLogEntity) = service.wasSent(e.uuid) || e.id in preferences.aapsOutbox.first().unsure

    private fun closeQuestion(id: Long) {
        val s = _state.value
        if (s.entry?.id == id && (s is State.Ask || s is State.Confirm || s is State.Check)) _state.compareAndSet(s, State.Idle)
    }

    private suspend fun answer(call: suspend () -> AapsClientService.SendResult): AapsClientService.SendResult =
        runCatching { call() }.getOrElse { AapsClientService.SendResult.NoAnswer }

    private fun about(e: EventLogEntity) = mapOf("tipo" to e.type, "valor" to "${e.value}", "hora" to "${e.occurredAt}", "uuid" to e.uuid)

    private suspend fun enabled(): Boolean =
        AapsClientControl.available && preferences.aapsIntegration.first() && service.pairing() != null

    companion object {
        private const val LOG = "AAPS_CLIENT"

        /** (insulina, carbo) do registro, ou null quando não é dose para o AAPS. */
        fun doseOf(e: EventLogEntity): Pair<Double, Int>? = when {
            e.deleted -> null
            e.type == DiaryType.MEAL.key && e.value >= 1.0 -> 0.0 to e.value.roundToInt()
            e.type == DiaryType.INSULIN.key && InsulinKind.of(e.subtype) == InsulinKind.RAPID && e.value > 0.0 -> e.value to 0
            else -> null
        }
    }
}
