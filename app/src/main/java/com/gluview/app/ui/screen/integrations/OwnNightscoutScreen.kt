package com.gluview.app.ui.screen.integrations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.diary.DiarySyncScheduler
import com.gluview.app.data.ownnightscout.OwnNightscoutSync
import com.gluview.app.data.ownnightscout.OwnNsAuth
import com.gluview.app.data.ownnightscout.OwnNsNetIssue
import com.gluview.app.data.ownnightscout.OwnNsConfig
import com.gluview.app.data.ownnightscout.OwnNsError
import com.gluview.app.data.ownnightscout.OwnNsPayload
import com.gluview.app.data.ownnightscout.OwnNsSettings
import com.gluview.app.data.ownnightscout.OwnNsStatus
import com.gluview.app.data.ownnightscout.OwnNsUrl
import com.gluview.app.data.repository.IntegrationRepository
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.ui.components.kit.Fact
import com.gluview.app.ui.components.kit.FactList
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.Page
import com.gluview.app.ui.components.kit.RadioRow
import com.gluview.app.ui.components.kit.SecretTextField
import com.gluview.app.ui.components.kit.SwitchRow
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.util.formatElapsed
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class OwnNsUrlProblem { INVALID, NOT_HTTPS }

data class OwnNightscoutUi(
    val enabled: Boolean = false,
    val url: String = "",
    val auth: OwnNsAuth = OwnNsAuth.SECRET,
    /** O que a pessoa está digitando (vazio = manter o guardado). */
    val credential: String = "",
    val hasSavedCredential: Boolean = false,
    val sendGlucose: Boolean = true,
    val sendDiary: Boolean = true,
    val urlProblem: OwnNsUrlProblem? = null,
    val missingCredential: Boolean = false,
    val savedOnce: Boolean = false,
    val testing: Boolean = false,
    val test: OwnNightscoutSync.TestResult? = null,
    val status: OwnNsStatus = OwnNsStatus(),
    val pending: OwnNightscoutSync.Pending? = null,
    /** E4: este mesmo Nightscout está ligado ao GluSync como fonte. */
    val loopWarning: Boolean = false,
    /** O endereço é o do próprio GluSync, que já recebe tudo direto do app: o diário iria duas vezes. */
    val isGluSync: Boolean = false,
    /** Fonte atual = GluSync: nenhuma glicemia sai daqui para o Nightscout. */
    val fromCloud: Boolean = false
)

/** Plano 27, E3 — Integrações › Nightscout próprio. */
@HiltViewModel
class OwnNightscoutViewModel @Inject constructor(
    private val preferences: AppPreferences,
    private val sync: OwnNightscoutSync,
    private val diaryScheduler: DiarySyncScheduler,
    private val integrations: IntegrationRepository
) : ViewModel() {
    private val _ui = MutableStateFlow(OwnNightscoutUi())
    val ui: StateFlow<OwnNightscoutUi> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            val s = preferences.ownNsSettings.first()
            _ui.update {
                it.copy(enabled = s.enabled, url = s.url, auth = s.auth, sendGlucose = s.sendGlucose, sendDiary = s.sendDiary,
                    hasSavedCredential = preferences.ownNsCredential().isNotBlank(),
                    fromCloud = DataSourceType.fromId(preferences.dataSource.first()) == DataSourceType.GLUSYNC)
            }
        }
        viewModelScope.launch {
            preferences.ownNsStatus.collect { st ->
                _ui.update { it.copy(status = st) }
                refreshPending()
            }
        }
    }

    fun onUrl(v: String) {
        // Quem cola a URL com ?token=… já fica com o token no campo certo.
        val token = OwnNsUrl.tokenIn(v)
        _ui.update {
            if (token != null) it.copy(url = v, auth = OwnNsAuth.TOKEN, credential = token, urlProblem = null, missingCredential = false)
            else it.copy(url = v, urlProblem = null)
        }
    }

    fun onAuth(v: OwnNsAuth) = _ui.update { it.copy(auth = v, test = null) }
    fun onCredential(v: String) = _ui.update { it.copy(credential = v, missingCredential = false, test = null) }
    fun onSendGlucose(v: Boolean) { _ui.update { it.copy(sendGlucose = v) }; persistToggles() }
    fun onSendDiary(v: Boolean) { _ui.update { it.copy(sendDiary = v) }; persistToggles() }

    fun onEnabled(v: Boolean) {
        if (v && !validate()) return
        _ui.update { it.copy(enabled = v) }
        save()
    }

    /** Endereço normalizado (https) ou null, marcando o problema na tela. */
    private fun checkedUrl(): String? {
        val n = OwnNsUrl.normalize(_ui.value.url)
        val problem = when {
            n == null -> OwnNsUrlProblem.INVALID
            !OwnNsUrl.isSecure(n) -> OwnNsUrlProblem.NOT_HTTPS
            else -> null
        }
        _ui.update { it.copy(urlProblem = problem) }
        return n.takeIf { problem == null }
    }

    private fun validate(): Boolean {
        val url = checkedUrl()
        val s = _ui.value
        val noCredential = s.credential.isBlank() && !s.hasSavedCredential
        _ui.update { it.copy(missingCredential = noCredential) }
        return url != null && !noCredential
    }

    private fun persistToggles() {
        val s = _ui.value
        viewModelScope.launch {
            val saved = preferences.ownNsSettings.first()
            preferences.saveOwnNs(saved.copy(sendGlucose = s.sendGlucose, sendDiary = s.sendDiary), null)
            kick()
        }
    }

    fun save() {
        val url = checkedUrl() ?: return
        val s = _ui.value
        viewModelScope.launch {
            val credential = s.credential.trim().takeIf { it.isNotEmpty() }
            preferences.saveOwnNs(OwnNsSettings(s.enabled, url, s.auth, s.sendGlucose, s.sendDiary), credential)
            _ui.update {
                it.copy(url = url, credential = "", hasSavedCredential = it.hasSavedCredential || credential != null, savedOnce = true)
            }
            kick()
            checkLoop(url)
        }
    }

    /** Depois de mudar algo: manda já o que estiver na fila. */
    private fun kick() {
        diaryScheduler.requestSync()
        viewModelScope.launch {
            runCatching { sync.onNewReading() }
            refreshPending()
        }
    }

    /**
     * E4 — avisa se este Nightscout também é fonte no GluSync (o GluSync ignora o que vem do
     * GluView) ou se é o próprio GluSync (que já recebe tudo direto do app).
     */
    private suspend fun checkLoop(url: String) {
        val cloud = preferences.hasAccount.first() && !preferences.localOnlyMode.first()
        val glusync = OwnNsUrl.origin(preferences.baseUrl.first())
        val isGluSync = cloud && glusync != null && glusync == OwnNsUrl.origin(url)
        val warn = cloud && !isGluSync && runCatching { integrations.nightscoutSameServer(url) }.getOrNull() == true
        _ui.update { it.copy(loopWarning = warn, isGluSync = isGluSync) }
    }

    fun test() {
        val url = checkedUrl() ?: return
        val s = _ui.value
        viewModelScope.launch {
            val credential = s.credential.trim().ifEmpty { preferences.ownNsCredential() }
            if (credential.isBlank()) { _ui.update { it.copy(missingCredential = true) }; return@launch }
            _ui.update { it.copy(testing = true, test = null) }
            val r = sync.test(OwnNsConfig(url, s.auth, credential))
            _ui.update { it.copy(testing = false, test = r) }
        }
    }

    private suspend fun refreshPending() {
        val p = runCatching { sync.pending() }.getOrNull()
        _ui.update { it.copy(pending = p) }
    }
}

@Composable
fun OwnNightscoutScreen(onBack: () -> Unit, vm: OwnNightscoutViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    OwnNightscoutContent(
        ui = ui, onBack = onBack, onEnabled = vm::onEnabled, onUrl = vm::onUrl, onAuth = vm::onAuth,
        onCredential = vm::onCredential, onSendGlucose = vm::onSendGlucose, onSendDiary = vm::onSendDiary,
        onSave = vm::save, onTest = vm::test
    )
}

@Composable
internal fun OwnNightscoutContent(
    ui: OwnNightscoutUi,
    onBack: () -> Unit,
    onEnabled: (Boolean) -> Unit,
    onUrl: (String) -> Unit,
    onAuth: (OwnNsAuth) -> Unit,
    onCredential: (String) -> Unit,
    onSendGlucose: (Boolean) -> Unit,
    onSendDiary: (Boolean) -> Unit,
    onSave: () -> Unit,
    onTest: () -> Unit,
    nowMs: Long = System.currentTimeMillis()
) {
    Page(title = stringResource(R.string.own_ns_title), onBack = onBack) {
        GluSection(stringResource(R.string.own_ns_section), description = stringResource(R.string.own_ns_desc)) {
            GluCard {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SwitchRow(stringResource(R.string.own_ns_switch), ui.enabled, onEnabled,
                        description = stringResource(R.string.own_ns_switch_desc))
                    OutlinedTextField(ui.url, onUrl, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.own_ns_url)) },
                        isError = ui.urlProblem != null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        supportingText = {
                            Text(stringResource(when (ui.urlProblem) {
                                OwnNsUrlProblem.INVALID -> R.string.own_ns_url_invalid
                                OwnNsUrlProblem.NOT_HTTPS -> R.string.own_ns_url_not_https
                                null -> R.string.own_ns_url_help
                            }))
                        })
                    Text(stringResource(R.string.own_ns_auth), style = MaterialTheme.typography.titleSmall)
                    RadioRow(stringResource(R.string.own_ns_auth_secret), ui.auth == OwnNsAuth.SECRET, { onAuth(OwnNsAuth.SECRET) },
                        description = stringResource(R.string.own_ns_auth_secret_desc))
                    RadioRow(stringResource(R.string.own_ns_auth_token), ui.auth == OwnNsAuth.TOKEN, { onAuth(OwnNsAuth.TOKEN) },
                        description = stringResource(R.string.own_ns_auth_token_desc))
                    SecretTextField(
                        value = ui.credential, onValueChange = onCredential, modifier = Modifier.fillMaxWidth(),
                        label = stringResource(if (ui.auth == OwnNsAuth.SECRET) R.string.own_ns_secret else R.string.own_ns_token),
                        supportingText = stringResource(when {
                            ui.missingCredential -> R.string.own_ns_credential_missing
                            ui.hasSavedCredential -> R.string.own_ns_credential_saved
                            else -> R.string.own_ns_credential_help
                        }),
                        isError = ui.missingCredential,
                        keyboardType = if (ui.auth == OwnNsAuth.SECRET) KeyboardType.Password else KeyboardType.Ascii
                    )
                    SwitchRow(stringResource(R.string.own_ns_send_glucose), ui.sendGlucose, onSendGlucose,
                        description = stringResource(R.string.own_ns_send_glucose_desc))
                    SwitchRow(stringResource(R.string.own_ns_send_diary), ui.sendDiary, onSendDiary,
                        description = stringResource(R.string.own_ns_send_diary_desc))
                    Button(onClick = onSave, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.own_ns_save)) }
                    OutlinedButton(onClick = onTest, enabled = !ui.testing, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(if (ui.testing) R.string.own_ns_testing else R.string.own_ns_test))
                    }
                    ui.test?.let { TestResultCallout(it) }
                }
            }
        }
        if (ui.loopWarning) {
            GluCallout(stringResource(R.string.own_ns_loop_body), tone = Tone.Warning, title = stringResource(R.string.own_ns_loop_title))
        }
        if (ui.isGluSync) {
            GluCallout(stringResource(R.string.own_ns_is_glusync_body), tone = Tone.Warning, title = stringResource(R.string.own_ns_is_glusync_title))
        }
        if (ui.fromCloud && ui.sendGlucose) {
            GluCallout(stringResource(R.string.own_ns_from_cloud), tone = Tone.Info)
        }
        GluSection(stringResource(R.string.own_ns_status_section)) {
            GluCard {
                val err = ui.status.lastError
                FactList(buildList {
                    add(Fact(stringResource(R.string.own_ns_last_send),
                        if (ui.status.lastOkMs > 0) formatElapsed(ui.status.lastOkMs, nowMs) else stringResource(R.string.own_ns_never)))
                    ui.pending?.let { p ->
                        add(Fact(stringResource(R.string.own_ns_queue),
                            if (p.readings == 0 && p.diary == 0) stringResource(R.string.own_ns_queue_empty)
                            else pluralStringResource(R.plurals.own_ns_queue_readings, p.readings, p.readings) + " · " +
                                pluralStringResource(R.plurals.own_ns_queue_diary, p.diary, p.diary)))
                    }
                    if (err.isNotEmpty() && ui.status.lastErrorMs >= ui.status.lastOkMs) {
                        add(Fact(stringResource(R.string.own_ns_last_error), errorText(err) + " · " + formatElapsed(ui.status.lastErrorMs, nowMs),
                            valueColor = MaterialTheme.colorScheme.error, wide = true))
                    }
                })
            }
        }
    }
}

@Composable
private fun errorText(code: String): String {
    val detail = OwnNsError.detail(code)
    return when (OwnNsError.kind(code)) {
        OwnNsError.AUTH -> stringResource(R.string.own_ns_err_auth)
        OwnNsError.HTTP -> stringResource(R.string.own_ns_err_http, detail)
        OwnNsError.NETWORK -> stringResource(R.string.own_ns_err_network)
        else -> stringResource(R.string.own_ns_err_config)
    }
}

@Composable
private fun TestResultCallout(r: OwnNightscoutSync.TestResult) {
    when (r) {
        is OwnNightscoutSync.TestResult.Ok -> {
            val server = if (r.info.version.isBlank()) r.info.name else "${r.info.name} (${r.info.version})"
            when (r.access) {
                OwnNsPayload.Access.WRITE ->
                    GluCallout(stringResource(R.string.own_ns_test_ok, server), tone = Tone.Success)
                OwnNsPayload.Access.READ_ONLY ->
                    GluCallout(stringResource(R.string.own_ns_test_read_only, server), tone = Tone.Warning)
                OwnNsPayload.Access.DENIED ->
                    GluCallout(stringResource(R.string.own_ns_test_denied), tone = Tone.Danger)
                OwnNsPayload.Access.UNKNOWN ->
                    GluCallout(stringResource(R.string.own_ns_test_unknown, server), tone = Tone.Warning)
            }
        }
        is OwnNightscoutSync.TestResult.NotNightscout ->
            GluCallout(stringResource(R.string.own_ns_test_not_ns, r.code), tone = Tone.Danger)
        is OwnNightscoutSync.TestResult.Unreachable ->
            GluCallout(stringResource(when (r.issue) {
                OwnNsNetIssue.HOST -> R.string.own_ns_test_unreachable_host
                OwnNsNetIssue.TIMEOUT -> R.string.own_ns_test_unreachable_timeout
                OwnNsNetIssue.TLS -> R.string.own_ns_test_unreachable_tls
                OwnNsNetIssue.REFUSED -> R.string.own_ns_test_unreachable_refused
                OwnNsNetIssue.OTHER -> R.string.own_ns_test_unreachable
            }), tone = Tone.Danger)
        OwnNightscoutSync.TestResult.Denied ->
            GluCallout(stringResource(R.string.own_ns_test_denied), tone = Tone.Danger)
    }
}
