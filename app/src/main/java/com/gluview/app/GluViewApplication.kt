package com.gluview.app

import android.app.Application
import android.os.Build
import android.util.Log
import com.gluview.app.data.donation.DonationTracker
import com.gluview.app.data.update.PostUpdateVerifier
import com.gluview.app.service.UpdateCheckWorker
import com.gluview.app.util.RxErrorHandlers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.gluview.app.util.RxUndeliverableClassifier
import com.gluview.app.util.inAppLanguage
import com.gluview.app.util.withAppLanguage
import dagger.hilt.android.HiltAndroidApp
import io.reactivex.plugins.RxJavaPlugins
import io.reactivex.rxjava3.plugins.RxJavaPlugins as Rx3Plugins
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@HiltAndroidApp
class GluViewApplication : Application() {

    @Inject lateinit var postUpdateVerifier: PostUpdateVerifier
    @Inject lateinit var donationTracker: DonationTracker
    // Plano 17 — lembretes (canal + remarcar alarmes) e volta periódica do diário (só age com liberação de nuvem).
    @Inject lateinit var reminderNotifier: com.gluview.app.notification.ReminderNotifier
    @Inject lateinit var reminders: com.gluview.app.data.reminder.ReminderRepository
    @Inject lateinit var diarySyncScheduler: com.gluview.app.data.diary.DiarySyncScheduler
    @Inject lateinit var healthScheduler: com.gluview.app.data.health.HealthConnectScheduler
    @Inject lateinit var wearDaySync: com.gluview.app.wear.WearDaySync
    @Inject lateinit var preferences: com.gluview.app.data.datastore.AppPreferences
    @Inject lateinit var notificationHelper: com.gluview.app.notification.NotificationHelper
    @Inject lateinit var settingsCopy: com.gluview.app.data.datastore.SettingsCopy
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Inject lateinit var demoSeeder: com.gluview.app.demo.DemoSeeder

    override fun onCreate() {
        // Plano 24, P5: o processo que só reinicia o app (DemoRestartActivity) não sobe nada.
        if (getProcessName() != packageName) { super.onCreate(); return }
        // Antes do Hilt: decide banco/preferências da demonstração (P5) para o processo inteiro.
        com.gluview.app.demo.DemoMode.init(this)
        // Instalado ANTES do super.onCreate() para capturar crash no Hilt e libs nativas.
        installCrashLogger()
        installRxJavaErrorHandler()
        super.onCreate()
        followAppLanguage()
        // Auditoria 28 (AUD-043): no Android 9 e 10 o log saiu do armazenamento externo; apaga o que ficou lá.
        appScope.launch { runCatching { com.gluview.app.util.DiagnosticDirs.purgeLegacyExternal(this@GluViewApplication) } }
        if (com.gluview.app.demo.DemoMode.isRuntime) {
            // Primeira abertura da demonstração: conta fictícia + 45 dias de curva antes da 1ª tela
            // (a MainActivity decide a tela inicial lendo essas preferências).
            kotlinx.coroutines.runBlocking(Dispatchers.IO) { runCatching { demoSeeder.seedIfNeeded() } }
            runCatching { reminderNotifier.createChannels(inAppLanguage()) }
            appScope.launch { runCatching { com.gluview.app.widget.WidgetUpdater.from(this@GluViewApplication).refreshFromLatest() } }
            return
        }
        guardSettings()
        // Plano OTA (E6/E7): a checagem de versão nova vive aqui, fora do ciclo do GluSyncService e
        // do logout (KEEP: reabrir o app não reinicia o relógio). E o processo novo, depois de uma
        // atualização, reconcilia o marcador gravado antes da instalação.
        runCatching { UpdateCheckWorker.schedule(this) }
            .onFailure { Log.w("UPDATE", "Falha ao agendar a checagem de versão", it) }
        appScope.launch { runCatching { postUpdateVerifier.reconcile() } }
        // Doação via Pix: o processo pode ter morrido com um Pix pendente — volta a acompanhar.
        donationTracker.resume()
        runCatching { reminderNotifier.createChannels(inAppLanguage()) }
        runCatching { diarySyncScheduler.schedulePeriodic() }
        runCatching { healthScheduler.schedulePeriodic() }
        runCatching { wearDaySync.request(10) }
        appScope.launch { runCatching { reminders.rescheduleAll() } }
        appScope.launch { runCatching { com.gluview.app.bedside.BedsideAlarmPlayer.restoreAfterCrash(this@GluViewApplication) } }
        // Depois de atualizar o app (ou o processo reiniciar), os widgets ficavam em branco até chegar
        // uma leitura nova — redesenha já com a última guardada (ou "Sem sinal").
        appScope.launch { runCatching { com.gluview.app.widget.WidgetUpdater.from(this@GluViewApplication).refreshFromLatest() } }
    }

    /**
     * Mantém a cópia dos ajustes e avisa se o arquivo deles estragou. Fica aqui, e não no serviço: sem sensor configurado
     * ele nem sobe. Segue o interruptor "Avisar sobre o sensor".
     */
    private fun guardSettings() {
        appScope.launch {
            // Antes da cópia: ela levaria as chaves sem cifra para o segundo arquivo.
            runCatching { preferences.moveSecretsToVault() }.onFailure { Log.w("PREFS", "As chaves seguem fora do cofre", it) }
            runCatching { preferences.keepCopy(settingsCopy) }.onFailure { Log.w("PREFS", "A cópia dos ajustes parou", it) }
        }
        appScope.launch {
            runCatching {
                combine(preferences.settingsRecovery, preferences.sensorWarnEnabled) { r, warn -> r.takeIf { warn } }
                    .distinctUntilChanged()
                    .collect {
                        if (it != null) notificationHelper.createChannels()
                        notificationHelper.showSettingsRecovery(it)
                    }
            }
        }
    }

    /**
     * Auditoria 28 (A4): no Android 9 a 12 o idioma escolhido em Ajustes só vale nas telas
     * (AppCompat); notificação, aviso de sensor e nome de canal saíam no idioma do sistema — ou em
     * português, o padrão, num aparelho em outra língua. Guarda o idioma em memória
     * ([com.gluview.app.util.AppLanguageCache]) e refaz os nomes dos canais a cada troca.
     */
    private fun followAppLanguage() {
        appScope.launch {
            runCatching {
                preferences.appLanguage.distinctUntilChanged().collect { lang ->
                    com.gluview.app.util.AppLanguageCache.current = lang
                    runCatching { notificationHelper.createChannels() }
                    runCatching { reminderNotifier.createChannels(withAppLanguage(lang)) }
                }
            }
        }
    }

    /**
     * Sem isto, um erro que chega depois que a cadeia Rx já foi descartada (ex.: BLE reporta
     * desconexão bem na hora em que MiBandUploader.connectAndUpload faz
     * disposables.clear() no fim do upload — GATT_SUCCESS, desconexão normal, não falha de
     * verdade) vira UndeliverableException sem ninguém pra tratar, sobe como exceção não
     * tratada e mata o processo (visto em crash.log de 2026-08-13, MiBandUploader.kt:167).
     * Handler recomendado pela própria doc do RxJava2 (link no texto do UndeliverableException):
     * https://github.com/ReactiveX/RxJava/wiki/What's-different-in-2.0#error-handling
     *
     * Classificação em [RxUndeliverableClassifier] (função pura, testada sem depender de
     * Application/Robolectric); aqui só sobra o efeito colateral (log ou repassar pro handler
     * padrão de crash).
     */
    private fun installRxJavaErrorHandler() {
        RxJavaPlugins.setErrorHandler(RxErrorHandlers.rx2(::handleRxError))
        // L29 — o SignalR (envio ao GluSync e seguidor ao vivo) usa RxJava 3, que tem o próprio
        // RxJavaPlugins. Sem tratador ali, qualquer erro sem destino derrubava o processo — visto
        // no S23 FE em 30/09, 11/10 e 14/10/2026 (NPE do SignalR ao parar uma conexão que nunca abriu).
        Rx3Plugins.setErrorHandler(RxErrorHandlers.rx3(::handleRxError))
    }

    private fun handleRxError(action: RxUndeliverableClassifier.Action, e: Throwable, cause: Throwable?) {
        when (action) {
            RxUndeliverableClassifier.Action.IGNORE ->
                Log.i("RxErrorHandler", "Undeliverable ignorado (${cause?.javaClass?.simpleName}): ${cause?.message}")
            RxUndeliverableClassifier.Action.CRASH ->
                Thread.currentThread().uncaughtExceptionHandler
                    ?.uncaughtException(Thread.currentThread(), cause ?: e)
            RxUndeliverableClassifier.Action.LOG_UNKNOWN ->
                Log.w("RxErrorHandler", "Undeliverable exception não categorizada", cause ?: e)
        }
    }

    private fun installCrashLogger() {
        val default = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, ex ->
            try {
                val dir = com.gluview.app.util.DiagnosticDirs.dir(this, com.gluview.app.util.DiagnosticDirs.LOGS)
                val ts = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())
                val sw = StringWriter()
                ex.printStackTrace(PrintWriter(sw))
                File(dir, "crash.log").writeText(
                    buildString {
                        appendLine("=== CRASH $ts ===")
                        appendLine("Thread  : ${thread.name}")
                        appendLine("Android : ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
                        appendLine("Device  : ${Build.MANUFACTURER} ${Build.MODEL}")
                        appendLine()
                        appendLine(sw.toString())
                    }
                )
            } catch (_: Throwable) {}
            default?.uncaughtException(thread, ex)
        }
    }
}
