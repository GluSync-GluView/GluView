package com.gluview.app.bedside

import android.content.Context

/**
 * A cabeceira estava aberta? Fica guardado neste aparelho (fora do backup de ajustes) para o app saber,
 * depois de reiniciar ou atualizar, se deve voltar para ela. Só a pessoa sair (botão Sair, voltar ou
 * início) apaga a marca; celular que desliga ou processo morto não apagam.
 */
class BedsidePresence(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("bedside_presence", Context.MODE_PRIVATE)

    val wasOpen: Boolean get() = prefs.getBoolean(KEY_OPEN, false)
    val lastSeenMs: Long get() = prefs.getLong(KEY_SEEN, 0L)

    fun markOpen(nowMs: Long = System.currentTimeMillis()) {
        prefs.edit().putBoolean(KEY_OPEN, true).putLong(KEY_SEEN, nowMs).apply()
    }

    fun markLeft() { prefs.edit().putBoolean(KEY_OPEN, false).apply() }

    companion object {
        private const val KEY_OPEN = "open"
        private const val KEY_SEEN = "seen"
        /** A tela está na frente agora (só vale neste processo). */
        @Volatile var visible: Boolean = false
    }
}
