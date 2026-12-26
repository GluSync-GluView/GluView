package com.gluview.app.data.sensor

import android.content.Context
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.dexcom.G7Lifetime
import com.gluview.app.data.sibionics.SibionicsSensorStatus
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.SensorVariantCatalog
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.util.AppLogger
import com.gluview.app.util.withAppLanguage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** Confere a cada minuto (serviço) se o prazo do sensor está chegando e avisa uma vez por etapa. */
@Singleton
class SensorEndNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val statusHolder: SibionicsStatusHolder,
    private val notificationHelper: NotificationHelper,
    private val appLogger: AppLogger
) {
    suspend fun check(nowMs: Long = System.currentTimeMillis()) {
        if (preferences.isFollowerOnly.first()) return
        val source = DataSourceType.fromId(preferences.dataSource.first())
        if (!source.usesBluetooth) return
        val status = statusHolder.status.value
        val life = lifeMinutes(source, SensorVariantCatalog.resolve(preferences.sensorVariantId.first(), source.id).modelRes,
            status, preferences.sensorAgingDays.first(), preferences.libre3WearMin.first())
        val raw = preferences.sensorEndState.first()
        val result = SensorEndRules.check("${source.id}:${status.serial.orEmpty()}", status.sensorStartMs, life,
            SensorEndRecord.decode(raw), nowMs) ?: return
        val encoded = result.record.encode()
        // Grava antes de avisar: se o processo morrer no meio, falta um aviso em vez de repetir para sempre.
        if (encoded != raw) preferences.saveSensorEndState(encoded)
        val stage = result.show ?: return
        // Desligado: as etapas continuam sendo marcadas, para religar não soltar avisos velhos.
        if (!preferences.sensorEndReminder.first() || status.sessionEnded) return
        val res = context.withAppLanguage(preferences.appLanguage.first())
        val (title, body) = when (stage) {
            SensorEndStage.END -> res.getString(R.string.sensor_end_done_title) to res.getString(R.string.sensor_end_done_body)
            else -> {
                val hours = Math.round(result.minutesLeft / 60.0).toInt().coerceAtLeast(1)
                res.getString(R.string.sensor_end_soon_title) to
                    res.resources.getQuantityString(R.plurals.sensor_end_soon_body, hours, hours)
            }
        }
        notificationHelper.showSensorEnd(title, body)
        appLogger.usage("SENSOR", "Aviso de prazo do sensor", mapOf("etapa" to stage.name, "faltamMin" to result.minutesLeft))
    }

    companion object {
        private const val DAY_MIN = 24 * 60

        /** Prazo do fabricante em minutos, da melhor fonte conhecida; 0 = não se sabe, então sem aviso. */
        fun lifeMinutes(source: DataSourceType, modelRes: Int, status: SibionicsSensorStatus, sibionicsDays: Int, libre3WearMin: Int): Int = when {
            // Rótulo: Libre 2 = 14 dias; Libre 2 Plus = 15.
            source == DataSourceType.LIBRE2_PLUS -> (if (modelRes == R.string.sensor_model_libre2) 14 else 15) * DAY_MIN
            // Lido do próprio sensor na ativação por NFC (serve ao Libre 3, 3 Plus e Lingo).
            source.isLibre3 -> libre3WearMin
            // O prazo que a pessoa escolheu em Sensor › Aviso de saúde (padrão: 14 dias do rótulo).
            source.isSibionics || source.isSibionicsEco -> sibionicsDays * DAY_MIN
            // O sensor informa a duração; enquanto não informou, o status ainda traz o padrão do Sibionics.
            source == DataSourceType.ACCU_CHEK_SMARTGUIDE ->
                status.expiryMinutes.takeIf { it != SibionicsSensorStatus.EXPIRY_MINUTES } ?: (14 * DAY_MIN)
            // 10 ou 15 dias, conforme o sensor informou (o prazo dele inclui 12 h de tolerância).
            source == DataSourceType.DEXCOM_G7 ->
                (status.expiryMinutes.takeIf { it != SibionicsSensorStatus.EXPIRY_MINUTES } ?: G7Lifetime.DEFAULT.expiryMin) - G7Lifetime.GRACE_MIN
            source == DataSourceType.DEXCOM_G6 -> 10 * DAY_MIN
            // Smart 2.0 e leitores acoplados: sem prazo confiável.
            else -> 0
        }
    }
}
