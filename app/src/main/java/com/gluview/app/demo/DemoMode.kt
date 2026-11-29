package com.gluview.app.demo

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.widget.Toast
import com.gluview.app.BuildConfig
import com.gluview.app.R
import java.io.File

/**
 * Plano 24, P5 — modo demonstração dentro do app normal ("Experimentar sem sensor").
 *
 * Vale para o PROCESSO inteiro: o estado é lido uma vez em [init] (antes do Hilt criar banco e
 * preferências) e entrar/sair reinicia o app. Assim a demonstração usa um banco
 * ([DB_NAME_DEMO]), preferências e tokens próprios, e nada dela encosta nos dados reais.
 *
 * O build `demo` (marketing) continua igual: lá [active] é sempre verdadeiro e os arquivos são os
 * normais, porque o pacote já é outro (`.demo`).
 *
 * Na demonstração: a "nuvem" é o [DemoBackend] (servidor falso, nada sai do aparelho), alertas não
 * tocam e toda ação que extrai ou envia dados é travada com [blockedMessage] (ver [DemoGuard]).
 */
object DemoMode {
    private const val STATE_PREFS = "gluview_demo_mode"
    private const val KEY_ACTIVE = "active"

    const val DB_NAME = "gluview.db"
    const val DB_NAME_DEMO = "gluview-demo.db"
    const val PREFS_NAME = "gluview_prefs"
    const val PREFS_NAME_DEMO = "gluview_prefs_demo"
    const val SECURE_PREFS_NAME = "gluview_secure_prefs"
    const val SECURE_PREFS_NAME_DEMO = "gluview_secure_prefs_demo"

    /** Endereço da "nuvem" na demonstração: inválido de propósito (o [DemoBackend] responde antes da rede). */
    const val BASE_URL = "https://demo.gluview.invalid"
    const val EMAIL = "demo@gluview.invalid"

    @Volatile private var runtime: Boolean = false

    /** Demonstração ligada dentro do app normal (não o build `demo`). */
    val isRuntime: Boolean get() = runtime && !BuildConfig.DEMO_MODE

    /** Qualquer demonstração: build `demo` ou a ligada pelo app. */
    val active: Boolean get() = BuildConfig.DEMO_MODE || runtime

    val dbName: String get() = if (isRuntime) DB_NAME_DEMO else DB_NAME
    val prefsName: String get() = if (isRuntime) PREFS_NAME_DEMO else PREFS_NAME
    val securePrefsName: String get() = if (isRuntime) SECURE_PREFS_NAME_DEMO else SECURE_PREFS_NAME

    /** Primeira linha do Application.onCreate: lê o estado e, fora da demonstração, apaga sobras dela. */
    fun init(context: Context) {
        runtime = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ACTIVE, false)
        if (!runtime) wipeDemoFiles(context)
    }

    /** Liga a demonstração (começa sempre do zero) e reinicia o app. */
    fun enter(activity: Activity) {
        wipeDemoFiles(activity)
        setActive(activity, true)
        restart(activity)
    }

    /** Desliga a demonstração e reinicia o app; os arquivos dela são apagados no próximo início. */
    fun exit(activity: Activity) {
        setActive(activity, false)
        restart(activity)
    }

    fun blockedMessage(context: Context): String = context.getString(R.string.demo_action_blocked)

    /** Para testes: liga/desliga sem reiniciar. */
    internal fun setForTest(value: Boolean) { runtime = value }

    private fun setActive(context: Context, value: Boolean) {
        context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ACTIVE, value).commit()
    }

    private fun wipeDemoFiles(context: Context) {
        runCatching { context.deleteDatabase(DB_NAME_DEMO) }
        runCatching { File(context.filesDir, "datastore/$PREFS_NAME_DEMO.preferences_pb").delete() }
        runCatching { context.deleteSharedPreferences(SECURE_PREFS_NAME_DEMO) }
    }

    /**
     * Reinicia o processo: abre [DemoRestartActivity] (processo separado), que espera este morrer e
     * abre o app de novo. Iniciar a atividade antes de sair evita depender de alarme.
     */
    private fun restart(activity: Activity) {
        runCatching { activity.stopService(Intent(activity, com.gluview.app.service.GluSyncService::class.java)) }
        activity.startActivity(
            Intent(activity, DemoRestartActivity::class.java)
                .putExtra(DemoRestartActivity.EXTRA_PID, Process.myPid())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        activity.finishAffinity()
        Runtime.getRuntime().exit(0)
    }
}

/** Trava das ações que extraem ou enviam dados na demonstração. */
object DemoGuard {
    /** true = está na demonstração (e já avisou a pessoa); quem chamou não deve seguir. */
    fun blocked(context: Context): Boolean {
        if (!DemoMode.active) return false
        Toast.makeText(context.applicationContext, DemoMode.blockedMessage(context), Toast.LENGTH_LONG).show()
        return true
    }
}

/**
 * Roda num processo próprio (`:demo_restart`): espera o processo principal terminar e abre o app de
 * novo, já no modo novo. Sem interface.
 */
class DemoRestartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pid = intent.getIntExtra(EXTRA_PID, -1)
        Thread {
            // Até ~3 s esperando o processo antigo sair (ele sai logo depois de abrir esta tela).
            repeat(30) {
                if (pid <= 0 || !File("/proc/$pid").exists()) return@repeat
                Thread.sleep(100)
            }
            runOnUiThread {
                packageManager.getLaunchIntentForPackage(packageName)?.let {
                    startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                }
                finish()
                Runtime.getRuntime().exit(0)
            }
        }.start()
    }

    companion object { const val EXTRA_PID = "pid" }
}
