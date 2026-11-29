package com.gluview.app.ui.screen.demo

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gluview.app.R
import com.gluview.app.demo.DemoMode
import com.gluview.app.ui.components.kit.ConfirmDialog
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.Page
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.theme.Spacing

/**
 * Plano 24, P5 — tela no lugar de qualquer função que extrai ou envia dados (integrações, relógios,
 * bomba, sensor, conta, cuidador…) enquanto a demonstração estiver aberta.
 */
@Composable
fun DemoBlockedScreen(onBack: (() -> Unit)?) {
    Page(title = stringResource(R.string.demo_title), onBack = onBack) {
        GluCallout(stringResource(R.string.demo_action_blocked), tone = Tone.Info, announce = true)
        Text(stringResource(R.string.demo_blocked_body), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        ExitDemoButton()
    }
}

/** Faixa fixa no topo de todas as telas: "DEMONSTRAÇÃO · dados fictícios" + Sair. */
@Composable
fun DemoBanner() {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Spacing.md, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(stringResource(R.string.demo_banner), style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).semantics { heading() })
            ExitDemoButton(compact = true)
        }
    }
}

/** Sair da demonstração (confirma; o app reinicia com os dados de verdade). */
@Composable
fun ExitDemoButton(compact: Boolean = false) {
    val activity = LocalContext.current as? Activity
    var ask by remember { mutableStateOf(false) }
    if (compact) TextButton(onClick = { ask = true }) { Text(stringResource(R.string.demo_exit)) }
    else OutlinedButton(onClick = { ask = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.demo_exit)) }
    if (ask) ConfirmDialog(
        title = stringResource(R.string.demo_exit_confirm_title),
        message = stringResource(R.string.demo_exit_confirm_body),
        confirmLabel = stringResource(R.string.demo_exit),
        onConfirm = { ask = false; activity?.let { DemoMode.exit(it) } },
        onDismiss = { ask = false },
        destructive = false
    )
}

/** Entrar na demonstração: confirma (avisando que o sensor real fica parado) e reinicia o app. */
@Composable
fun EnterDemoDialog(hasRealData: Boolean, onDismiss: () -> Unit) {
    val activity = LocalContext.current as? Activity
    ConfirmDialog(
        title = stringResource(R.string.demo_enter_confirm_title),
        message = stringResource(if (hasRealData) R.string.demo_enter_confirm_body_real else R.string.demo_enter_confirm_body_new),
        confirmLabel = stringResource(R.string.demo_enter),
        onConfirm = { onDismiss(); activity?.let { DemoMode.enter(it) } },
        onDismiss = onDismiss,
        destructive = false
    )
}
