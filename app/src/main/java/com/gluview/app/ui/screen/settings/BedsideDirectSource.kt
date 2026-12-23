package com.gluview.app.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.gluview.app.R
import com.gluview.app.data.followsource.FollowKind
import com.gluview.app.data.followsource.FollowResult
import com.gluview.app.data.followsource.FollowSettings
import com.gluview.app.data.followsource.FollowUrl
import com.gluview.app.data.ownnightscout.OwnNsAuth
import com.gluview.app.data.ownnightscout.OwnNsNetIssue
import com.gluview.app.ui.components.kit.ChoiceChips
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.SecretTextField
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.util.GlucoseUnit

/** O que a pessoa digitou. Senha em branco = manter a que já está guardada. */
internal data class DirectSourceForm(
    val kind: FollowKind = FollowKind.NIGHTSCOUT,
    val url: String = "",
    val auth: OwnNsAuth = OwnNsAuth.TOKEN,
    val credential: String = "",
    val name: String = ""
)

internal data class DirectSourceUi(
    val saved: FollowSettings? = null,
    val testing: Boolean = false,
    val result: FollowResult? = null,
    val unit: GlucoseUnit = GlucoseUnit.MG_DL,
    val nowMs: Long = System.currentTimeMillis()
)

internal class DirectSourceActions(
    val onTest: (DirectSourceForm) -> Unit = {},
    val onSave: (DirectSourceForm) -> Unit = {},
    val onRemove: () -> Unit = {}
)

/** Entrega 4: ler direto do Nightscout, do Juggluco ou do xDrip+ num celular reserva (só para ver). */
@Composable
internal fun DirectSourceCard(ui: DirectSourceUi, actions: DirectSourceActions, startOpen: Boolean = false) {
    var open by rememberSaveable { mutableStateOf(startOpen) }
    if (!open) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(if (ui.saved == null) R.string.follow_setup else R.string.follow_edit))
        }
        return
    }
    val saved = ui.saved
    var form by remember(saved) {
        mutableStateOf(if (saved == null) DirectSourceForm() else DirectSourceForm(saved.kind, saved.url, saved.auth, "", saved.name))
    }
    val check = if (form.url.isBlank()) null else FollowUrl.check(form.url, form.kind)
    val ready = check is FollowUrl.Check.Ok
    GluCard {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(stringResource(R.string.follow_intro), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChoiceChips(FollowKind.entries, form.kind, { form = form.copy(kind = it) }, label = { it.label })
            OutlinedTextField(form.name, { form = form.copy(name = it.take(40)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.follow_name)) },
                supportingText = { Text(stringResource(R.string.follow_name_help)) })
            OutlinedTextField(form.url, { form = form.copy(url = it) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.follow_url)) }, isError = check != null && !ready,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                supportingText = {
                    Text(stringResource(when {
                        check == FollowUrl.Check.PublicHttp -> R.string.follow_url_public_http
                        check == FollowUrl.Check.Invalid -> R.string.own_ns_url_invalid
                        form.kind == FollowKind.NIGHTSCOUT -> R.string.follow_url_help_nightscout
                        else -> R.string.follow_url_help_phone
                    }))
                })
            if (form.kind == FollowKind.NIGHTSCOUT) {
                ChoiceChips(listOf(OwnNsAuth.TOKEN, OwnNsAuth.SECRET), form.auth, { form = form.copy(auth = it) },
                    label = { stringResource(if (it == OwnNsAuth.TOKEN) R.string.own_ns_auth_token else R.string.own_ns_auth_secret) })
            }
            SecretTextField(form.credential, { form = form.copy(credential = it) }, modifier = Modifier.fillMaxWidth(),
                label = stringResource(if (form.kind == FollowKind.NIGHTSCOUT && form.auth == OwnNsAuth.TOKEN) R.string.own_ns_token else R.string.follow_password),
                supportingText = stringResource(if (saved?.credential.isNullOrEmpty()) R.string.follow_password_help else R.string.own_ns_credential_saved),
                isError = false, keyboardType = KeyboardType.Password)
            if (ready && (check as FollowUrl.Check.Ok).url.startsWith("http://"))
                GluCallout(stringResource(R.string.follow_lan_note), tone = Tone.Info)
            OutlinedButton(onClick = { actions.onTest(form) }, enabled = ready && !ui.testing, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(if (ui.testing) R.string.own_ns_testing else R.string.own_ns_test))
            }
            ui.result?.let { FollowResultCallout(it, ui) }
            Button(onClick = { actions.onSave(form); open = false }, enabled = ready, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.follow_save))
            }
            if (saved != null) TextButton(onClick = { actions.onRemove(); open = false }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.follow_remove))
            }
        }
    }
}

@Composable
private fun FollowResultCallout(r: FollowResult, ui: DirectSourceUi) {
    if (r is FollowResult.Ok) {
        val e = r.entries.first()
        val value = with(ui.unit) { e.sgvMgDl.toDisplay() } + " " + ui.unit.label
        val minutes = ((ui.nowMs - e.epochMs).coerceAtLeast(0L) / 60_000L).toInt()
        GluCallout(stringResource(R.string.follow_test_ok, value, minutes), tone = Tone.Success)
        return
    }
    GluCallout(when (r) {
        is FollowResult.Http -> stringResource(R.string.follow_test_http, r.code)
        is FollowResult.Unreachable -> stringResource(when (r.issue) {
            OwnNsNetIssue.HOST -> R.string.own_ns_test_unreachable_host
            OwnNsNetIssue.TIMEOUT -> R.string.follow_test_timeout
            OwnNsNetIssue.TLS -> R.string.own_ns_test_unreachable_tls
            OwnNsNetIssue.REFUSED -> R.string.follow_test_refused
            OwnNsNetIssue.OTHER -> R.string.own_ns_test_unreachable
        })
        FollowResult.Denied -> stringResource(R.string.follow_test_denied)
        FollowResult.Empty -> stringResource(R.string.follow_test_empty)
        FollowResult.Clock -> stringResource(R.string.follow_test_clock)
        FollowResult.PublicHttp -> stringResource(R.string.follow_url_public_http)
        else -> stringResource(R.string.follow_test_not_glucose)
    }, tone = Tone.Warning)
}
