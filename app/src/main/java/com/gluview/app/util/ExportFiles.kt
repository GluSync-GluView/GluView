package com.gluview.app.util

import android.content.Context
import java.io.File

/**
 * Cópias que a pessoa compartilhou (relatório em PDF, planilha, backup, log). O app que recebeu ainda pode
 * estar lendo, então ficam por [KEEP_MS] e depois saem: um backup tem o histórico e os ajustes inteiros. Os
 * dados de verdade não moram aqui.
 */
object ExportFiles {
    const val KEEP_MS = 24 * 60 * 60_000L

    /** A pasta, já sem as cópias velhas. */
    fun dir(context: Context, nowMs: Long = System.currentTimeMillis()): File = folder(context).also { it.mkdirs(); prune(context, nowMs) }

    fun prune(context: Context, nowMs: Long = System.currentTimeMillis()) {
        folder(context).listFiles()?.forEach { if (nowMs - it.lastModified() > KEEP_MS) it.deleteRecursively() }
    }

    /** Saiu da conta: quem entrar depois não encontra nada da pessoa anterior. */
    fun clear(context: Context) { folder(context).listFiles()?.forEach { it.deleteRecursively() } }

    private fun folder(context: Context) = File(context.cacheDir, "exports")
}
