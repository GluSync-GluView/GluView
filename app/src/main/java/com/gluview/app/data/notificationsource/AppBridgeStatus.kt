package com.gluview.app.data.notificationsource

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** Por que a última notificação do app não virou leitura (diagnóstico, sem dado pessoal). */
enum class AppBridgeProblem { NO_VALUE, JAMMED }

/**
 * Estado das fontes "pelo app oficial" (plano 27, bloco A): o leitor de notificações está ligado
 * pelo sistema? Quando chegou a última notificação do app e a última leitura gravada?
 * Lido pela Home e pelo card "Sensor atual" para avisar quando o leitor some.
 */
data class AppBridgeStatus(
    /** O Android ligou o leitor de notificações do GluView (onListenerConnected). */
    val listenerConnected: Boolean = false,
    val lastPackage: String? = null,
    val lastNotificationMs: Long = 0L,
    val lastReadingMs: Long = 0L,
    val lastProblem: AppBridgeProblem? = null,
    /** IOB/COB que o app mostra (CamAPS, Omnipod…) — só informativos. */
    val iobUnits: Double? = null,
    val cobGrams: Double? = null,
    /** Apps da lista que já postaram notificação desde que o leitor ligou (inclui os por prefixo). */
    val seenPackages: Set<String> = emptySet()
)

@Singleton
class AppBridgeStatusHolder @Inject constructor() {
    private val _status = MutableStateFlow(AppBridgeStatus())
    val status: StateFlow<AppBridgeStatus> = _status.asStateFlow()

    fun setListenerConnected(connected: Boolean) = _status.update { it.copy(listenerConnected = connected) }

    fun onNotification(pkg: String, atMs: Long) =
        _status.update { it.copy(lastPackage = pkg, lastNotificationMs = atMs) }

    fun onKnownPackageSeen(pkg: String) {
        if (pkg !in _status.value.seenPackages) _status.update { it.copy(seenPackages = it.seenPackages + pkg) }
    }

    fun onProblem(problem: AppBridgeProblem) = _status.update { it.copy(lastProblem = problem) }

    fun onReading(atMs: Long, iob: Double?, cob: Double?) =
        _status.update { it.copy(lastReadingMs = maxOf(it.lastReadingMs, atMs), lastProblem = null, iobUnits = iob, cobGrams = cob) }
}
