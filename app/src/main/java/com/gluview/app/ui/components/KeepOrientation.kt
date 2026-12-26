package com.gluview.app.ui.components

import android.content.pm.ActivityInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import com.gluview.app.ui.screen.sensorsetup.activity

/**
 * Enquanto [active], girar o celular não recria a tela: a Activity nova perderia o leitor NFC no meio da leitura do
 * sensor. Encostar o celular no braço quase sempre o gira.
 */
@Composable
fun KeepOrientation(active: Boolean) {
    val activity = LocalContext.current.activity() ?: return
    if (!active) return
    DisposableEffect(activity) {
        val before = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        onDispose { activity.requestedOrientation = before }
    }
}
