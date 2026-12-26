package com.gluview.app.data.accuchek

import android.content.Context
import android.widget.Toast
import com.gluview.app.R
import com.gluview.app.data.accuchek.AccuChekBleManager.CalibrationOutcome
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.util.withAppLanguage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Envio da ponta de dedo ao SmartGuide. Vive com o app, não com a janela: o sensor pode levar minutos para
 * conectar e responder, e sair da tela no meio perdia a resposta e o registro da calibração aceita.
 */
@Singleton
class SmartGuideCalibrator internal constructor(
    private val send: suspend (mgdl: Int, minute: Int, nextMinute: Int) -> CalibrationOutcome,
    private val tell: suspend (outcome: CalibrationOutcome, allowed: Boolean) -> Unit,
    private val preferences: AppPreferences,
    private val statusHolder: SibionicsStatusHolder
) {
    @Inject constructor(
        @ApplicationContext context: Context, ble: AccuChekBleManager, preferences: AppPreferences, statusHolder: SibionicsStatusHolder
    ) : this(
        send = { mgdl, minute, next -> ble.calibrate(mgdl, minute, next) },
        tell = { outcome, allowed ->
            val text = outcomeMessage(context.withAppLanguage(preferences.appLanguage.first()), outcome, allowed)
            withContext(Dispatchers.Main) { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
        },
        preferences = preferences,
        statusHolder = statusHolder
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _sending = MutableStateFlow(false)
    /** Há um valor a caminho do sensor: outro por cima confundiria as respostas. */
    val sending: StateFlow<Boolean> = _sending

    /**
     * Manda [mgdl] e avisa o resultado na tela em que a pessoa estiver; null se já há um envio em andamento.
     * Minuto do sensor = agora − início da sessão salvo pela fonte; próxima em +12 h, como o xDrip.
     */
    fun calibrate(mgdl: Int): Job? {
        if (!_sending.compareAndSet(expect = false, update = true)) return null
        return scope.launch {
            try {
                val allowed = statusHolder.status.value.calibrationAllowed
                val startMs = preferences.accuChekStartMs.first()
                val minute = ((System.currentTimeMillis() - startMs) / 60_000L).toInt()
                val outcome = if (startMs <= 0L) CalibrationOutcome.NotConnected else send(mgdl, minute, minute + 12 * 60)
                if (outcome == CalibrationOutcome.Accepted) statusHolder.onCalibrationAccepted(System.currentTimeMillis())
                tell(outcome, allowed)
            } finally {
                _sending.value = false
            }
        }
    }
}

private fun outcomeMessage(context: Context, outcome: CalibrationOutcome, allowed: Boolean): String = when (outcome) {
    CalibrationOutcome.Accepted -> context.getString(R.string.settings_smartguide_calibrate_ok)
    CalibrationOutcome.Pending -> context.getString(R.string.settings_smartguide_calibrate_pending)
    CalibrationOutcome.Unconfirmed -> context.getString(R.string.settings_smartguide_calibrate_unconfirmed)
    is CalibrationOutcome.RejectedBySensor -> context.getString(
        if (allowed) R.string.settings_smartguide_calibrate_rejected_by_sensor
        else R.string.settings_smartguide_calibrate_rejected_not_allowed
    )
    is CalibrationOutcome.Rejected -> context.getString(R.string.settings_smartguide_calibrate_rejected, outcome.code)
    CalibrationOutcome.NotConnected -> context.getString(R.string.settings_smartguide_calibrate_not_connected)
}
