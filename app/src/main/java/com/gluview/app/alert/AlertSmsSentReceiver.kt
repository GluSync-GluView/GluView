package com.gluview.app.alert

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** O resultado do SMS de alerta. Não exportado: só o PendingIntent do próprio app chega aqui. */
@AndroidEntryPoint
class AlertSmsSentReceiver : BroadcastReceiver() {
    @Inject lateinit var alerts: AlertManager

    override fun onReceive(context: Context, intent: Intent) =
        alerts.onSmsResult(sent = resultCode == Activity.RESULT_OK, code = resultCode)

    companion object {
        private const val REQUEST = 41

        fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(context, REQUEST,
            Intent(context, AlertSmsSentReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
