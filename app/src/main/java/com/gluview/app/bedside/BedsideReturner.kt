package com.gluview.app.bedside

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.provider.Settings
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.util.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reabre a cabeceira quando o serviço sobe de novo e ela estava aberta. Tenta algumas vezes, com espera
 * crescente; se o Android não deixar, mostra um aviso que a pessoa toca para abrir.
 */
@Singleton
class BedsideReturner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val notificationHelper: NotificationHelper,
    private val appLogger: AppLogger
) {
    suspend fun onServiceStarted() {
        val presence = BedsidePresence(context)
        if (!presence.wasOpen) return
        for (wait in BedsideRules.REOPEN_DELAYS_SEC) {
            delay(wait * 1_000L)
            if (BedsidePresence.visible) return
            // A cada volta confere tudo de novo: a pessoa pode ter saído ou tirado do carregador.
            when (BedsideRules.shouldReopen(preferences.bedsideConfig.first(), presence.wasOpen, presence.lastSeenMs,
                System.currentTimeMillis(), Settings.canDrawOverlays(context), pluggedIn())) {
                BedsideRules.Reopen.NO -> return
                BedsideRules.Reopen.NOTIFY -> break
                BedsideRules.Reopen.OPEN -> {
                    runCatching { context.startActivity(BedsideActivity.intent(context)) }
                        .onFailure { appLogger.error("BEDSIDE", "Não reabriu", mapOf("erro" to (it.message ?: ""))) }
                    delay(VISIBLE_CHECK_MS)
                    if (BedsidePresence.visible) {
                        appLogger.usage("BEDSIDE", "Reaberta depois de reiniciar", mapOf("esperaSeg" to wait))
                        return
                    }
                }
            }
        }
        appLogger.usage("BEDSIDE", "Não deu para reabrir sozinha; aviso mostrado")
        notificationHelper.showBedsideStopped()
    }

    private fun pluggedIn(): Boolean = runCatching {
        // “Sticky”: registrar sem receptor só devolve o estado atual. Carregada a 100% também conta.
        (context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    }.getOrDefault(false)

    private companion object { const val VISIBLE_CHECK_MS = 4_000L }
}
