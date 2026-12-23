package com.gluview.app.data.sensor

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.SensorHistoryDao
import com.gluview.app.data.sibionics.SibionicsSensorStatus
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.therapy.BolusCalculator
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Regra única de "sensor em aquecimento": a contagem da tela inicial, o alerta "Sem sinal" e a
 * calculadora de bolus usam esta mesma, para nunca discordarem.
 */
@Singleton
class SensorWarmupState @Inject constructor(
    private val preferences: AppPreferences,
    private val statusHolder: SibionicsStatusHolder,
    private val sensorHistory: SensorHistoryDao
) {
    /** O sensor lido por este celular está aquecendo agora? (Conta só de seguidor não lê sensor.) */
    suspend fun isWarmingUp(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (preferences.isFollowerOnly.first()) return false
        val source = DataSourceType.fromId(preferences.dataSource.first())
        if (!source.hasWarmupWindow) return false
        return isActive(source, statusHolder.status.value, sensorHistory.observeActive().first()?.startedAt ?: 0L, nowMs)
    }

    companion object {
        /**
         * Só fontes com janela de aquecimento, sensor não expirado, idade pelo índice do pacote ou, com o
         * sensor ainda mudo, pelo pareamento ([pairedAtMs]). Sensor que já anunciou o fim da sessão não está
         * "aquecendo", mesmo dentro da 1ª hora (achado no SmartGuide virtual, plano 14_, cenário 12).
         *
         * O índice só anda quando chega pacote: um sensor que morre na 1ª hora ficaria "aquecendo" para
         * sempre e o alerta "Sem sinal" nunca tocaria. Por isso a idade pelo relógio também encerra o
         * aquecimento, com [SILENCE_SLACK_MIN] de folga.
         */
        fun isActive(source: DataSourceType, status: SibionicsSensorStatus, pairedAtMs: Long, nowMs: Long): Boolean {
            if (!source.hasWarmupWindow || status.isExpired() || !status.isWarmingUp(pairedAtMs, nowMs)) return false
            val clockAgeMin = when {
                status.lastReadingMs > 0L -> status.lastIndex + (nowMs - status.lastReadingMs) / 60_000L
                status.sensorStartMs > 0L -> (nowMs - status.sensorStartMs) / 60_000L
                else -> return true
            }
            return clockAgeMin <= SibionicsSensorStatus.WARMUP_MINUTES + SILENCE_SLACK_MIN
        }

        /**
         * A idade máxima da glicemia na calculadora: enquanto uma leitura feita no aquecimento ainda
         * puder entrar na conta, o aquecimento continua valendo.
         */
        private const val SILENCE_SLACK_MIN = BolusCalculator.MAX_GLUCOSE_AGE_MIN
    }
}
