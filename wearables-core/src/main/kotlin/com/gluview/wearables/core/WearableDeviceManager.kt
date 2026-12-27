package com.gluview.wearables.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Núcleo F7.1: gerencia um aparelho (fila, envio, reconexão com recuo, bateria e soneca).
 * Não conhece BLE nem protocolo: opera sobre [WearableTransport] (real ou falso nos testes).
 * Integrável sem alterar o caminho Mi Band 6 existente.
 */
class WearableDeviceManager(
    private val transport: WearableTransport,
    private val scope: CoroutineScope,
    private val backoff: ReconnectBackoff = ReconnectBackoff(),
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** Minutos de soneca quando a pessoa a pede no próprio aparelho. */
    @Volatile var snoozeMinutes: Int = 30
) {
    data class State(
        val connected: Boolean = false,
        val battery: BatteryStatus? = null,
        val snoozedUntilMs: Long = 0L,
        val lastError: String? = null
    )

    private val queue = WearableCommandQueue()
    /** Acorda o laço quando chega comando (antes ele consultava a fila a cada 50 ms, para sempre). */
    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private val _events = MutableSharedFlow<WearableEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<WearableEvent> = _events.asSharedFlow()

    private val running = AtomicBoolean(false)
    @Volatile private var lastTryMs = 0L
    /** O alerta que está sendo mandado agora, e se ele deixou de valer no meio do envio. */
    @Volatile private var sending: WearableCommand.Alert? = null
    @Volatile private var dropSending = false
    private var loopJob: Job? = null
    private var collectJob: Job? = null

    val info: WearableDeviceInfo get() = transport.info

    fun start() {
        if (!running.compareAndSet(false, true)) return
        collectJob = scope.launch {
            transport.events.collect { handleEvent(it) }
        }
        loopJob = scope.launch { loop() }
    }

    fun stop() {
        running.set(false)
        loopJob?.cancel(); loopJob = null
        collectJob?.cancel(); collectJob = null
        scope.launch { runCatching { transport.disconnect() } }
    }

    fun enqueue(command: WearableCommand) {
        if (command is WearableCommand.Alert) {
            backoff.reset() // alerta novo não paga pela espera do anterior
            val now = nowMs()
            queue.enqueue(if (command.atMs > 0L) command else command.copy(atMs = now)).forEach { progress(it, AlertPhase.DROPPED) }
        } else queue.enqueue(command)
        wake.trySend(Unit)
    }

    /** Soneca vinda de fora (ex.: a pessoa silenciou no celular). */
    fun snoozeUntil(untilMs: Long) {
        _state.value = _state.value.copy(snoozedUntilMs = maxOf(_state.value.snoozedUntilMs, untilMs))
        // O que esperava nova tentativa não pode tocar quando a soneca acabar.
        if (isSnoozed()) dropAlerts { true }
    }

    /** A pessoa desfez a soneca no celular: volta a avisar. */
    fun clearSnooze() {
        _state.value = _state.value.copy(snoozedUntilMs = 0L)
    }

    fun snoozeFor(minutes: Int) {
        applySnooze(minutes)
        _events.tryEmit(WearableEvent.SnoozeRequested(info.id))
    }

    private fun applySnooze(minutes: Int) {
        snoozeUntil(nowMs() + minutes.coerceAtLeast(1) * 60_000L)
    }

    fun isSnoozed(): Boolean = nowMs() < _state.value.snoozedUntilMs

    /**
     * Tira da fila os alertas que [isOver] diz que já não valem (a glicemia normalizou, a pessoa desligou o aparelho).
     * O que está sendo mandado agora termina, mas não é tentado de novo.
     */
    fun dropAlerts(isOver: (WearableCommand.Alert) -> Boolean) {
        sending?.let { if (isOver(it)) dropSending = true }
        queue.removeAlerts(isOver).forEach { progress(it, AlertPhase.DROPPED) }
    }

    /**
     * Há notícia do sensor (o celular está acordado): tenta já o alerta que ainda não chegou. A espera entre
     * tentativas não anda com o celular dormindo, e sem isto a pulseira que voltou ficava sem o aviso.
     */
    fun retryNow() {
        if (nowMs() - lastTryMs in 0 until MIN_RETRY_GAP_MS) return
        if (queue.hurryAlerts(nowMs())) wake.trySend(Unit)
    }

    private suspend fun loop() {
        while (running.get() && scope.isActive) {
            queue.removeAlerts { it.expiresAtMs <= nowMs() }.forEach { progress(it, AlertPhase.GAVE_UP) }
            val wait = queue.waitMs(nowMs())
            if (wait == null) { wake.receive(); continue }
            if (wait > 0L) { withTimeoutOrNull(wait) { wake.receive() }; continue }
            if (!transport.isConnected()) {
                val ok = runCatching { transport.connect() }.getOrDefault(false)
                if (!ok) { pause(); continue }
            }
            val cmd = queue.poll(nowMs()) ?: continue
            if ((cmd is WearableCommand.Vibrate || cmd is WearableCommand.Alert) && isSnoozed()) {
                if (cmd is WearableCommand.Alert) progress(cmd, AlertPhase.DROPPED)
                continue
            }
            if (!transport.info.capabilities.canVibrate && cmd is WearableCommand.Vibrate) continue
            if (!transport.info.capabilities.canReportBattery && cmd is WearableCommand.RequestBattery) continue
            lastTryMs = nowMs()
            dropSending = false
            sending = cmd as? WearableCommand.Alert
            val result = runCatching { transport.deliver(cmd) }.getOrDefault(SendResult.FAILED)
            sending = null
            if (result != SendResult.FAILED) backoff.reset()
            if (cmd is WearableCommand.Alert) { settle(cmd, result); continue }
            if (result == SendResult.FAILED) {
                // reconecta no próximo ciclo; recoloca comandos que não são glicose obsoleta
                // "achar a pulseira" é na hora; não insiste depois
                if (cmd !is WearableCommand.Find && cmd !is WearableCommand.SendGlucose) queue.enqueue(cmd)
                runCatching { transport.disconnect() }
                // Falhou: espera o recuo antes de reconectar (antes reconectava e reenviava sem pausa).
                pause()
            }
        }
    }

    /** O alerta que não chegou volta à fila, com espera cada vez maior, até chegar, vencer ou deixar de valer. */
    private suspend fun settle(alert: WearableCommand.Alert, result: SendResult) {
        when (result) {
            SendResult.DELIVERED -> progress(alert, AlertPhase.DELIVERED)
            SendResult.WAITING -> progress(alert, AlertPhase.WAITING)
            SendResult.UNCONFIRMED -> progress(alert, AlertPhase.UNCONFIRMED)
            SendResult.NO_ANSWER -> {
                val times = alert.unanswered + 1
                if (times >= MAX_CALLS) progress(alert, AlertPhase.NO_ANSWER)
                else retry(alert.copy(unanswered = times, notBeforeMs = nowMs() + CALL_GAP_MS), AlertPhase.UNANSWERED)
            }
            SendResult.FAILED -> {
                runCatching { transport.disconnect() }
                retry(alert.copy(attempt = alert.attempt + 1, notBeforeMs = nowMs() + backoff.nextDelayMs()), AlertPhase.RETRYING)
            }
        }
    }

    private fun retry(alert: WearableCommand.Alert, phase: AlertPhase) {
        progress(alert, phase)
        if (dropSending || isSnoozed() || !queue.requeue(alert)) progress(alert, AlertPhase.DROPPED)
    }

    /** Espera o recuo; comando novo na fila interrompe. */
    private suspend fun pause() { withTimeoutOrNull(backoff.nextDelayMs()) { wake.receive() } }

    private fun progress(a: WearableCommand.Alert, phase: AlertPhase) {
        _events.tryEmit(WearableEvent.AlertProgress(info.id, a.kind, a.atMs, phase))
    }

    private fun handleEvent(e: WearableEvent) {
        when (e) {
            is WearableEvent.Connected -> _state.value = _state.value.copy(connected = true, lastError = null)
            is WearableEvent.Disconnected -> _state.value = _state.value.copy(connected = false)
            is WearableEvent.Battery -> _state.value = _state.value.copy(battery = e.status)
            // Soneca pelo aparelho (ex.: recusou a "chamada" na pulseira): o evento segue adiante uma vez só.
            is WearableEvent.SnoozeRequested -> applySnooze(snoozeMinutes)
            is WearableEvent.AlertProgress -> Unit
            is WearableEvent.Error -> _state.value = _state.value.copy(lastError = e.message)
        }
        _events.tryEmit(e)
    }

    companion object {
        /** A "chamada" sem resposta toca de novo depois disto, até [MAX_CALLS] vezes no total. */
        const val CALL_GAP_MS = 60_000L
        const val MAX_CALLS = 3
        private const val MIN_RETRY_GAP_MS = 20_000L
    }
}
