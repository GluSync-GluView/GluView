package com.gluview.app.service

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.gluview.app.notification.NotificationHelper
import java.util.concurrent.TimeUnit

class ServiceWatchdogWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    companion object {
        const val WORK_NAME = "service_watchdog"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(15, TimeUnit.MINUTES)
                .setInitialDelay(15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }

    override suspend fun doWork(): Result {
        // No Android 12+, startForegroundService() de background lança
        // ForegroundServiceStartNotAllowedException se o app não estiver isento de bateria.
        // O START_STICKY e o próximo ciclo tentam de novo; se o serviço está mesmo parado, a pessoa fica
        // sabendo (aviso sem som): sem ele não chegam leituras nem alertas.
        try {
            applicationContext.startForegroundService(
                Intent(applicationContext, GluSyncService::class.java)
            )
        } catch (e: Exception) {
            Log.w("Watchdog", "Serviço não iniciado: ${e.javaClass.simpleName}")
            if (!GluSyncService.alive) NotificationHelper(applicationContext).showServiceStopped()
        }
        return Result.success()
    }
}
