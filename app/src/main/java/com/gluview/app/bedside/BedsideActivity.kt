package com.gluview.app.bedside

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.gluview.app.service.GluSyncService
import com.gluview.app.ui.screen.bedside.BedsideContent
import com.gluview.app.ui.screen.bedside.BedsideViewModel
import com.gluview.app.ui.theme.GluViewTheme
import com.gluview.app.ui.theme.ThemeMode
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Plano 27, Bloco D — modo cabeceira: tela cheia, sempre ligada e por cima da tela de bloqueio, para
 * um celular (de preferência velho) no carregador ao lado da cama. O alarme do modo é decidido no
 * [BedsideViewModel]; aqui ficam a janela (brilho, barras, acordar a tela) e a bateria deste celular.
 */
@AndroidEntryPoint
class BedsideActivity : AppCompatActivity() {

    private val vm: BedsideViewModel by viewModels()
    private var wakeLock: PowerManager.WakeLock? = null
    @Inject lateinit var notificationHelper: com.gluview.app.notification.NotificationHelper

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = readBattery(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        // Mesmo gesto do vigia do serviço: a tela só mostra o que o serviço recebe.
        runCatching { startForegroundService(Intent(this, GluSyncService::class.java)) }
        // ACTION_BATTERY_CHANGED é "sticky": o registro já devolve o estado atual.
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::readBattery)

        setContent {
            GluViewTheme(themeMode = ThemeMode.DARK) {
                val state by vm.ui.collectAsState()
                BedsideContent(state, onAcknowledge = vm::acknowledge, onSilence = vm::silence,
                    onClearSilence = vm::clearSilence, onExit = ::leave)
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Marca que a cabeceira está em uso, para voltar a ela depois de um reinício.
                while (true) { presence.markOpen(); delay(PRESENCE_TICK_MS) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                vm.ui.collect { s ->
                    val target = BedsideRules.brightness(s.night, s.ringing) ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    if (window.attributes.screenBrightness != target) {
                        window.attributes = window.attributes.also { it.screenBrightness = target }
                    }
                    // Alarme com a tela apagada (botão de ligar apertado): acende para mostrar o motivo.
                    if (s.ringing && !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) wakeScreen()
                    if (!s.ringing) releaseWake()
                }
            }
        }
    }

    private val presence by lazy { BedsidePresence(this) }

    override fun onStart() {
        super.onStart()
        BedsidePresence.visible = true
        notificationHelper.cancelBedsideStopped()
    }

    override fun onStop() {
        BedsidePresence.visible = false
        super.onStop()
    }

    /** Início ou apps recentes: a pessoa saiu por vontade própria. Não roda ao desligar o celular. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        presence.markLeft()
    }

    private fun leave() {
        presence.markLeft()
        finish()
    }

    override fun onPause() {
        // Voltar do sistema: a tela fecha sem passar pelo botão Sair.
        if (isFinishing) presence.markLeft()
        super.onPause()
    }

    private fun readBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else null
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
        vm.onBattery(pct, if (plugged < 0) null else plugged != 0)
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        if (wakeLock?.isHeld == true) return
        wakeLock = runCatching {
            getSystemService(PowerManager::class.java).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "GluView:bedside"
            ).apply { acquire(60_000L) }
        }.getOrNull()
    }

    private fun releaseWake() {
        wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
        wakeLock = null
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(batteryReceiver) }
        releaseWake()
        super.onDestroy()
    }

    companion object {
        private const val PRESENCE_TICK_MS = 5 * 60_000L

        fun intent(context: Context): Intent = Intent(context, BedsideActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
