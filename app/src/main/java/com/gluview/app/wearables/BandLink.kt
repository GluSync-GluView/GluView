package com.gluview.app.wearables

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A pulseira aceita uma conexão por vez, e mandar um visor leva de segundos a alguns minutos. Aqui o alerta
 * passa na frente: espera [graceMs] para o visor terminar sozinho, depois o interrompe. O visor interrompido
 * recomeça quando o alerta acaba, com o prazo inteiro ([attemptMs]) de novo.
 */
open class BandLink(private val graceMs: Long = GRACE_MS, private val attemptMs: Long = ATTEMPT_MS) {
    private val mutex = Mutex()
    private val alerts = MutableStateFlow(0)
    @Volatile private var face: Job? = null

    suspend fun <T> alert(block: suspend () -> T): T {
        alerts.update { it + 1 }
        try {
            face?.let { running -> withTimeoutOrNull(graceMs) { running.join() } ?: running.cancel() }
            return mutex.withLock { block() }
        } finally {
            alerts.update { it - 1 }
        }
    }

    /**
     * null = os alertas não deixaram terminar em [FACE_ATTEMPTS] tentativas; [late] = passou do prazo. O prazo
     * conta só com a pulseira na mão: a espera pela vez e o alerta no meio não gastam o tempo do visor.
     */
    suspend fun <T : Any> face(late: T, block: suspend () -> T): T? {
        repeat(FACE_ATTEMPTS) {
            withTimeoutOrNull(attemptMs) { alerts.first { it == 0 } } ?: return null
            attempt(late, block)?.let { return it }
        }
        return null
    }

    private suspend fun <T : Any> attempt(late: T, block: suspend () -> T): T? = coroutineScope {
        val work = async {
            mutex.withLock {
                face = currentCoroutineContext().job
                try {
                    // O alerta que chegou enquanto este esperava a vez ainda não conhecia este visor.
                    if (alerts.value > 0) null else withTimeoutOrNull(attemptMs) { block() } ?: late
                } finally { face = null }
            }
        }
        try {
            work.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive() // cancelado de fora: quem pediu o visor desistiu
            null
        }
    }

    private companion object {
        const val GRACE_MS = 15_000L
        const val ATTEMPT_MS = 180_000L
        const val FACE_ATTEMPTS = 2
    }
}

/** Mi Band 4 a 7 e Amazfit: o visor e o alerta usam conexões de classes diferentes, e antes se atropelavam. */
@Singleton
class HuamiBandLink @Inject constructor() : BandLink()
