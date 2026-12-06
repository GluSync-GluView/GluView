package com.gluview.app.ui.screen.demo

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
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
        BoxWithConstraints(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Spacing.md, vertical = 2.dp)) {
            // Palavra que não cabe ao lado do "Sair" (espanhol com a fonte 2,0: "DEMOSTRACIÓN" partia letra a
            // letra; auditoria 28, A8): aí o botão desce para baixo do texto, alinhado à direita.
            val measurer = rememberTextMeasurer()
            val bannerStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
            val banner = stringResource(R.string.demo_banner)
            val buttonPx = measurer.measure(stringResource(R.string.demo_exit), MaterialTheme.typography.labelLarge,
                maxLines = 1, softWrap = false).size.width + with(LocalDensity.current) { TEXT_BUTTON_PADDING.roundToPx() }
            val widestWord = banner.split(' ').filter { it.isNotEmpty() }
                .maxOfOrNull { measurer.measure(it, bannerStyle, maxLines = 1, softWrap = false).size.width } ?: 0
            val stacked = constraints.hasBoundedWidth && widestWord > constraints.maxWidth - buttonPx
            val title: @Composable (Modifier) -> Unit = { m -> Text(banner, style = bannerStyle, modifier = m.semantics { heading() }) }
            if (stacked) {
                Column(Modifier.fillMaxWidth()) {
                    title(Modifier.fillMaxWidth())
                    Box(Modifier.align(Alignment.End)) { ExitDemoButton(compact = true) }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    title(Modifier.weight(1f))
                    ExitDemoButton(compact = true)
                }
            }
        }
    }
}

/** Padding horizontal do TextButton do M3 (12 dp de cada lado). */
private val TEXT_BUTTON_PADDING = 24.dp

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
