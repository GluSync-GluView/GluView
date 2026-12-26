package com.gluview.app.service

import com.gluview.app.alert.AlertWakeUp
import com.gluview.app.alert.WakeUpSlot
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Confere de onde vem a glicemia (conexão do sensor, consulta da nuvem) também com o celular dormindo. Acordado, o
 * serviço confere a cada minuto; dormindo, os `delay()` dele param, e quem chama é o despertador do Android, [ASLEEP_MS]
 * depois do último sinal de vida. Com leitura chegando, o despertador é adiado e nunca toca.
 */
@Singleton
class SourceHeartbeat internal constructor(private val wakeUp: AlertWakeUp, private val clock: () -> Long) {
    @Inject constructor(wakeUp: AlertWakeUp) : this(wakeUp, System::currentTimeMillis)

    @Volatile private var check: (suspend () -> Unit)? = null

    /** O serviço está no ar: [check] confere a fonte dele. */
    fun attach(check: suspend () -> Unit) { this.check = check; alive() }

    /** O serviço parou de propósito. Se foi o Android que matou o processo, isto não roda e o despertador o religa. */
    fun detach() { check = null; wakeUp.cancel(WakeUpSlot.SOURCE) }

    /** Chegou leitura, ou a fonte acabou de ser conferida. */
    fun alive() { if (check != null) wakeUp.at(clock() + ASLEEP_MS, WakeUpSlot.SOURCE) }

    /** Confere agora; false = o serviço não está no ar. */
    suspend fun beat(): Boolean {
        val current = check ?: return false
        try { current() } finally { alive() }
        return true
    }

    internal companion object { val ASLEEP_MS = TimeUnit.MINUTES.toMillis(6) }
}
