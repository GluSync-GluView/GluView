package com.gluview.app.data.sensor

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.gluview.app.util.AppLogger
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Espera que também vence com o celular dormindo: lá o `delay()` para, e quem a solta é [wakeIfDue], chamada na
 * conferência da fonte (`checkLink`), que o despertador do Android faz. Cada espera tem a sua hora: a cancelada, que
 * ainda está acabando, não apaga a da que veio no lugar dela.
 */
internal class LongWait(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private class Turn(val dueMs: Long) { val wake = Channel<Unit>(Channel.CONFLATED) }
    private val turns: MutableSet<Turn> = ConcurrentHashMap.newKeySet()

    suspend fun wait(ms: Long) {
        val turn = Turn(clock() + ms)
        turns += turn
        try { withTimeoutOrNull(ms) { turn.wake.receive() } } finally { turns -= turn }
    }

    /** Solta a espera que passou da hora e dá tempo de ela agir: o despertador só segura o celular enquanto isto roda. */
    suspend fun wakeIfDue() {
        val now = clock()
        val due = turns.filter { it.dueMs <= now }
        if (due.isEmpty()) return
        due.forEach { it.wake.trySend(Unit) }
        delay(HANDOVER_MS)
    }

    private companion object { const val HANDOVER_MS = 300L }
}

/**
 * Tenta reconectar até [attempt] devolver true (conectou, ou não há mais o que procurar): primeiro nos
 * intervalos de [scheduleMs], depois a cada [steadyMs], sem desistir — o sensor continua medindo e volta a
 * ficar ao alcance horas depois. [onScheduleOver] roda uma vez, quando a primeira parte acaba (o aviso).
 */
internal suspend fun retryUntilConnected(
    scheduleMs: List<Long>, steadyMs: Long, onScheduleOver: suspend () -> Unit = {}, pause: LongWait = LongWait(),
    attempt: suspend (n: Int) -> Boolean
) {
    var n = 0
    while (true) {
        pause.wait(scheduleMs.getOrElse(n) { steadyMs })
        if (attempt(++n)) return
        if (n == scheduleMs.size) onScheduleOver()
    }
}

/**
 * Abre a conexão sem derrubar o app: sem a permissão de Bluetooth (a pessoa pode tirá-la a qualquer hora) o
 * Android lança exceção, e com o rádio desligado devolve null. Null = quem chamou tenta de novo depois.
 */
internal fun openGatt(logger: AppLogger, log: String, open: () -> BluetoothGatt?): BluetoothGatt? =
    runCatching(open)
        .onFailure { logger.error(log, "O Android recusou a conexão", mapOf("erro" to (it.message ?: it::class.simpleName.orEmpty()))) }
        .getOrNull()

/**
 * Bluetooth do celular desligado e religado. Em vários aparelhos a queda do rádio inteiro não avisa a conexão
 * aberta: sem isto o app acharia que segue conectado. Vale enquanto o processo viver (os gerentes são únicos).
 */
internal fun watchBluetoothRadio(context: Context, logger: AppLogger, log: String, onOff: () -> Unit, onOn: () -> Unit) {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> onOff()
                BluetoothAdapter.STATE_ON -> { logger.usage(log, "Bluetooth do sistema religado"); onOn() }
            }
        }
    }
    runCatching {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    }.onFailure { logger.error(log, "Falha ao acompanhar o Bluetooth do sistema", mapOf("erro" to (it::class.simpleName ?: "?"))) }
}
