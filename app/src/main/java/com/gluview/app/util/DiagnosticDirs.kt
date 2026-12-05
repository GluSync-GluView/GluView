package com.gluview.app.util

import android.content.Context
import android.os.Build
import java.io.File

/**
 * Pasta dos arquivos de diagnóstico: log do app, `crash.log` e o oráculo do Sibionics (auditoria 28, AUD-043).
 *
 * No Android 11 ou mais novo, a pasta do app no armazenamento externo (`Android/data/<pacote>`) é fechada para
 * os outros apps e o log sai pelo cabo (`adb pull`), como sempre. No Android 9 e 10, qualquer app com a permissão
 * de armazenamento lê essa pasta, e o log tem glicemia e o serial do sensor: lá a pasta fica na memória interna
 * do app (o log continua saindo pela exportação da tela de log).
 */
object DiagnosticDirs {
    const val LOGS = "logs"
    const val SIBIONICS_ORACLE = "sibionics_oracle"

    /** O armazenamento externo do app só é privado a partir do Android 11. */
    val externalIsPrivate: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun dir(context: Context, name: String): File {
        val external = if (externalIsPrivate) context.getExternalFilesDir(name) else null
        return (external ?: File(context.filesDir, name)).also { it.mkdirs() }
    }

    /** Android 9 e 10: apaga o que versões anteriores deixaram no armazenamento externo. */
    fun purgeLegacyExternal(context: Context) {
        if (externalIsPrivate) return
        val root = context.getExternalFilesDir(null) ?: return
        listOf(LOGS, SIBIONICS_ORACLE).forEach { runCatching { File(root, it).deleteRecursively() } }
        runCatching { File(root, "debug_screen.png").delete() }
    }
}
