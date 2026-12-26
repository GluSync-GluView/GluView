package com.gluview.app.service

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.gluview.app.notification.NotificationHelper
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Tempo para o `onDestroy` do serviço desligar Bluetooth, consulta e SignalR antes de ele subir de novo. */
private const val SETTLE_MS = 800L

private val restarting = Mutex()
private var startedAtMs = 0L

/**
 * Reinicia o serviço de leitura para valer a configuração nova.
 *
 * Vai até o fim mesmo que quem chamou seja cancelado: as telas chamam isto de uma corrotina que morre quando
 * a pessoa sai, e parar entre desligar e religar deixava o app sem leitura e sem alarme, em silêncio. Se o
 * Android recusar o serviço, o vigia tenta de novo e a pessoa é avisada (sem som), como no próprio vigia.
 *
 * Um por vez: parar o serviço que o outro acabou de pedir, antes de ele aparecer, faz o Android derrubar o app.
 *
 * [whileStopped] grava a configuração nova com a leitura parada: assim o sensor antigo não escreve por cima dela, nem
 * lê metade da de um e metade da do outro. Se a gravação falhar, o serviço volta como estava e o erro é devolvido.
 */
suspend fun restartReadingService(context: Context, whileStopped: suspend () -> Unit = {}): Result<Unit> =
    withContext(NonCancellable) { restarting.withLock {
    delay(startedAtMs + SETTLE_MS - SystemClock.elapsedRealtime())
    ServiceWatchdogWorker.cancel(context)
    context.stopService(Intent(context, GluSyncService::class.java))
    delay(SETTLE_MS)
    val saved = runCatching { whileStopped() }
    val started = runCatching {
        context.startForegroundService(Intent(context, GluSyncService::class.java))
        Unit
    }.onFailure {
        Log.w("ServiceRestart", "Serviço não iniciado: ${it.javaClass.simpleName}")
        if (!GluSyncService.alive) runCatching { NotificationHelper(context).showServiceStopped() }
    }
    startedAtMs = SystemClock.elapsedRealtime()
    ServiceWatchdogWorker.schedule(context)
    if (saved.isFailure) saved else started
} }
