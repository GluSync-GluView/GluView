package com.gluview.app.service

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.remote.auth.TokenRefresher
import com.gluview.app.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Renova o acesso à conta antes de ele vencer. O access token dura 1h; se vencer sem nenhuma chamada REST no meio
 * tempo (comum com o sensor por Bluetooth), o SignalR passa a falhar com 401 para sempre (ver [TokenRefresher]).
 * Laço próprio, sem depender das leituras: com o sensor parado, a renovação continua.
 */
@Singleton
class SessionRenewal @Inject constructor(
    private val preferences: AppPreferences,
    private val refresher: TokenRefresher,
    private val logger: AppLogger
) {
    /** Não termina: roda enquanto a corrotina de quem chamou estiver viva. */
    suspend fun run() {
        while (true) {
            if (preferences.hasAccount.first() && !preferences.localOnlyMode.first()) {
                try { renewIfDue() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    logger.error("AUTH", "Falha na checagem de renovação proativa", mapOf("erro" to (e.message ?: "?")))
                }
            }
            delay(TimeUnit.MINUTES.toMillis(5))
        }
    }

    private suspend fun renewIfDue() {
        val expiresAt = preferences.accessTokenExpiresAtMs.first()
        if (expiresAt <= 0L) return // desconhecido (sessão de antes desta chave existir) — nada a antecipar
        val left = expiresAt - System.currentTimeMillis()
        if (left > MARGIN_MS) return
        if (refresher.refresh()) logger.usage("AUTH", "Token renovado proativamente", mapOf("faltavamMs" to left))
    }

    private companion object {
        /** Margem de antecedência para renovar o acesso (validade 1h) antes de vencer. */
        val MARGIN_MS = TimeUnit.MINUTES.toMillis(15)
    }
}
