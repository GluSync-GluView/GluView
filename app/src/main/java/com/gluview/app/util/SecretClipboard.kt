package com.gluview.app.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/**
 * Copia um segredo (chave de API, código de pareamento) marcado como sensível (auditoria 28, AUD-042).
 * No Android 13 ou mais novo, a prévia do sistema mostra pontinhos no lugar do texto e o teclado não o
 * guarda no histórico. Nos anteriores a marca é ignorada e a cópia funciona igual.
 */
fun Context.copySecretToClipboard(text: String, label: String = "GluView") {
    val clip = ClipData.newPlainText(label, text)
    // ClipDescription.EXTRA_IS_SENSITIVE (API 33); o nome literal vale em qualquer versão.
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
}
