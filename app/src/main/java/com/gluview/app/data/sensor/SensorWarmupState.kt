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

    /** Quanto dura o aquecimento em andamento (min); 0 = não está aquecendo. */
    suspend fun windowMin(nowMs: Long = System.currentTimeMillis()): Int =
        if (isWarmingUp(nowMs)) statusHolder.status.value.warmupMinutes.coerceAtLeast(1) else 0

    /** Hora em que o aquecimento acaba; 0 = não está aquecendo. O relógio Wear OS guarda e conta sozinho. */
    suspend fun endsAtMs(nowMs: Long = System.currentTimeMillis()): Long {
        if (preferences.isFollowerOnly.first()) return 0L
        return endsAtMs(DataSourceType.fromId(preferences.dataSource.first()), statusHolder.status.value,
            sensorHistory.observeActive().first()?.startedAt ?: 0L, nowMs)
    }

    companion object {
        /**
         * Pela idade no relógio, não pelo último índice: com o sensor mudo o índice não anda, e o fim do
         * aquecimento ficaria sempre "daqui a N min". Arredonda para cima em 5 min, para não mudar a cada minuto.
         */
        fun endsAtMs(source: DataSourceType, status: SibionicsSensorStatus, pairedAtMs: Long, nowMs: Long): Long {
            if (!isActive(source, status, pairedAtMs, nowMs)) return 0L
            val ageMin = clockAgeMin(status, nowMs) ?: status.minutesSinceStart(pairedAtMs, nowMs)?.toLong() ?: return 0L
            val end = nowMs + (status.warmupMinutes - ageMin).coerceAtLeast(1L) * 60_000L
            return (end + END_STEP_MS - 1) / END_STEP_MS * END_STEP_MS
        }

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
            val ageMin = clockAgeMin(status, nowMs) ?: return true
            return ageMin <= status.warmupMinutes + SILENCE_SLACK_MIN
        }

        /** Idade do sensor pelo relógio, mesmo sem pacote novo; null = o sensor ainda não disse nada. */
        private fun clockAgeMin(status: SibionicsSensorStatus, nowMs: Long): Long? = when {
            status.lastReadingMs > 0L -> status.lastIndex + (nowMs - status.lastReadingMs) / 60_000L
            status.sensorStartMs > 0L -> (nowMs - status.sensorStartMs) / 60_000L
            else -> null
        }

        private const val END_STEP_MS = 5 * 60_000L

        /**
         * A idade máxima da glicemia na calculadora: enquanto uma leitura feita no aquecimento ainda
         * puder entrar na conta, o aquecimento continua valendo.
         */
        private const val SILENCE_SLACK_MIN = BolusCalculator.MAX_GLUCOSE_AGE_MIN
    }
}
