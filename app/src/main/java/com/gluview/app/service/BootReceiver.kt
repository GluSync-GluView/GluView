package com.gluview.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.gluview.app.data.datastore.AppPreferences
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    @Inject lateinit var preferences: AppPreferences

    override fun onReceive(context: Context, intent: Intent) {
        // MY_PACKAGE_REPLACED: o Android mata o processo ao instalar uma versão nova (adb, Obtainium
        // ou o atualizador do próprio app). Sem isso o serviço — e com ele a leitura do sensor e os
        // alarmes — só voltava pelo ServiceWatchdogWorker, em até 15 min. As duas ações estão na
        // lista de exceções que podem iniciar serviço em primeiro plano a partir de segundo plano.
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (preferences.isConfigured.first()) context.startForegroundService(Intent(context, GluSyncService::class.java))
            } catch (e: Exception) {
                Log.e("SERVICE", "Serviço não subiu ao ligar o celular", e) // o ServiceWatchdogWorker tenta de novo
            } finally { pending.finish() }
        }
    }
}
