package com.gluview.app.ui.screen.sensorsetup

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.gluview.app.R
import com.gluview.app.data.notificationsource.NotificationAccess
import com.gluview.app.data.sensor.BluetoothAccess
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.Tone

internal tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/**
 * Pede a permissão de Bluetooth e entrega a resposta em [onAnswer]. Depois de duas recusas o Android não mostra mais
 * o pedido: aí o toque da pessoa (byTap) abre os ajustes do app, senão o botão não faria nada.
 */
@Composable
internal fun rememberBluetoothRequest(onAnswer: (allowed: Boolean) -> Unit): (byTap: Boolean) -> Unit {
    val context = LocalContext.current
    var openSettingsIfHidden by remember { mutableStateOf(false) }
    // O Android só responde "vale explicar" entre a primeira e a segunda recusa.
    fun refusedOnce() = BluetoothAccess.permissions.any { context.activity()?.shouldShowRequestPermissionRationale(it) == true }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val allowed = BluetoothAccess.canSearch(context)
        if (!allowed && openSettingsIfHidden && !refusedOnce()) runCatching { context.startActivity(NotificationAccess.appInfoIntent(context)) }
        onAnswer(allowed)
    }
    return { byTap ->
        openSettingsIfHidden = byTap && !refusedOnce()
        launcher.launch(BluetoothAccess.permissions)
    }
}

/** [allowed] acompanha a resposta e a volta dos ajustes do Android; [ask] é o botão "Permitir". */
internal class BluetoothPermission(val allowed: Boolean, val ask: () -> Unit)

/**
 * Permissão de Bluetooth de uma tela que não procura sensor, só recebe dele. [askOnOpen] pede sozinho, uma vez, ao
 * abrir. [onAllowed] roda quando a permissão chega com a tela aberta.
 */
@Composable
internal fun rememberBluetoothPermission(askOnOpen: Boolean, onAllowed: () -> Unit): BluetoothPermission {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(BluetoothAccess.canConnect(context)) }
    fun check() {
        val now = BluetoothAccess.canConnect(context)
        if (now && !allowed) onAllowed()
        allowed = now
    }
    val request = rememberBluetoothRequest { check() }
    LifecycleResumeEffect(Unit) { check(); onPauseOrDispose { } }
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(askOnOpen) {
        if (askOnOpen && !allowed && !asked) { asked = true; request(false) }
    }
    return BluetoothPermission(allowed) { request(true) }
}

/** Sem a permissão de Bluetooth: diz o que ela faz e deixa permitir. */
@Composable
internal fun BluetoothPermissionCallout(body: String, onAllow: () -> Unit) = GluCallout(
    body, tone = Tone.Warning, announce = true, title = stringResource(R.string.setup_error_permission_title),
    actionLabel = stringResource(R.string.floating_permission_action), onAction = onAllow
)
