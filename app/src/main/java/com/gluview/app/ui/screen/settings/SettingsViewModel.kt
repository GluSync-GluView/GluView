package com.gluview.app.ui.screen.settings

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.FileProvider
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.datastore.InvalidBackup
import com.gluview.app.data.remote.dto.AccessRequestFeatures
import com.gluview.app.data.repository.AccessRequestRepository
import com.gluview.app.data.repository.AppConfigRepository
import com.gluview.app.data.repository.CloudAccessRepository
import com.gluview.app.data.sensor.BluetoothAccess
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.repository.AuthRepository
import com.gluview.app.data.repository.CaregiverRepository
import com.gluview.app.data.repository.DebugRepository
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.service.GapBackfillWorker
import com.gluview.app.service.GluSyncService
import com.gluview.app.service.ServiceWatchdogWorker
import com.gluview.app.service.restartReadingService
import com.gluview.app.ui.theme.ThemeMode
import com.gluview.app.util.ExportFiles
import com.gluview.app.util.JwtClaims
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.GraphTheme
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.withAppLanguage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class SettingsUiState(
    val baseUrl: String          = "",
    val email: String            = "",
    val pollingInterval: Int     = 3,
    val glucoseUnit: GlucoseUnit = GlucoseUnit.MG_DL,
    val themeMode: ThemeMode     = ThemeMode.SYSTEM,
    val timeFormat: TimeFormat   = TimeFormat.H24,
    val dataRetentionDays: Int   = 100,
    val backupMsg: String?       = null
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val preferences: AppPreferences,
    private val authRepository: AuthRepository,
    private val debugRepository: DebugRepository,
    private val caregiverRepository: CaregiverRepository,
    private val glucoseRepository: GlucoseRepository,
    private val accessRequestRepository: AccessRequestRepository,
    private val appConfigRepository: AppConfigRepository,
    private val cloudAccess: CloudAccessRepository,
    private val accuChekBle: com.gluview.app.data.accuchek.AccuChekBleManager,
    private val medLevSource: com.gluview.app.data.medlevensohn.MedLevensohnSource,
    ecoSource: com.gluview.app.data.sibionics.SibionicsEcoSource,
    @ApplicationContext private val context: Context,
    // Plano 17 (F1.7/F2.5) — o backup leva diário, cadastros e lembretes.
    private val diaryBackup: com.gluview.app.data.diary.DiaryBackup,
    private val diarySync: com.gluview.app.data.diary.DiarySyncScheduler,
    private val sensorHistoryRepository: com.gluview.app.data.repository.SensorHistoryRepository,
    private val alertManager: com.gluview.app.alert.AlertManager,
    private val wearBridge: com.gluview.app.wear.WearBridge,
    private val miBandPusher: com.gluview.app.watchface.miband.MiBandWatchFacePusher,
    private val xiaomiPusher: com.gluview.app.watchface.xiaomi.XiaomiWatchfacePusher
) : ViewModel() {

    /** Serial do Accu-Chek SmartGuide configurado ("" = nenhum) — seção "Sensor atual". */
    val smartGuideSerial: StateFlow<String> = preferences.accuChekSerial
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** Serial do Smart 2.0 configurado ("" = nenhum) — seção "Sensor atual". */
    val medLevSerial: StateFlow<String> = preferences.medLevensohnSerial
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** GS1 Eco: o que a leitura experimental está fazendo (não há glicemia para mostrar). */
    val ecoStatus: StateFlow<com.gluview.app.data.sibionics.EcoStatus> = ecoSource.status

    /** Plano 27, A4 — nome do app oficial lido pela notificação ("" = nenhum escolhido). */
    val notificationAppLabel: StateFlow<String> = preferences.notificationAppPackage
        .map { pkg ->
            if (pkg.isBlank()) "" else runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrNull() ?: com.gluview.app.data.notificationsource.NotificationAppCatalog.familyOf(pkg)?.display ?: pkg
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /**
     * Serial do sensor em uso, seja qual for a fonte ("" = ainda sem serial / não pareado) — vai
     * no card "Sensor atual" no lugar da região. G7 fica de fora: o que se guarda é o código de
     * pareamento, não o serial.
     */
    val currentSensorSerial: StateFlow<String> = combine(
        preferences.dataSource,
        combine(preferences.sibionicsSerial, preferences.libre2Serial, preferences.libre3Serial) { a, b, c -> Triple(a, b, c) },
        preferences.ecoSensorCode,
        combine(preferences.accuChekSerial, preferences.medLevensohnSerial, preferences.dexcomG6TransmitterId) { a, b, c -> Triple(a, b, c) }
    ) { source, (sib, l2, l3), eco, (sg, ml, g6) ->
        when (DataSourceType.fromId(source)) {
            DataSourceType.SIBIONICS_NACIONAL, DataSourceType.SIBIONICS_CHINES, DataSourceType.SIBIONICS_GS3 -> sib
            DataSourceType.SIBIONICS_GS1_ECO -> eco
            DataSourceType.LIBRE2_PLUS -> l2   // pontes (MiaoMiao etc.) não gravam serial em prefs
            DataSourceType.LIBRE3 -> l3
            DataSourceType.ACCU_CHEK_SMARTGUIDE -> sg
            DataSourceType.MEDLEVENSOHN_SMART2 -> ml
            DataSourceType.DEXCOM_G6 -> g6
            else -> ""
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** Histórico de sensores (3 meses) na aba Sensor — veio dos ajustes avançados na 1.8.9. */
    val sensorHistory: StateFlow<List<com.gluview.app.data.local.entity.SensorHistoryEntity>> = sensorHistoryRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val sibionicsGs3AccountId: StateFlow<String> = preferences.sibionicsGs3AccountId
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    fun onSibionicsGs3AccountIdChange(id: String) {
        viewModelScope.launch { preferences.saveSibionicsGs3AccountId(id) }
    }

    /** Smart 2.0: pede ao sensor para desparear na próxima conexão (resultado vem por notificação). */
    fun unpairMedLev() = medLevSource.requestUnpair()

    /**
     * Desfaz o pareamento do SmartGuide neste celular antes de parear de novo pelo assistente.
     * [onResult] recebe false quando o Android não deixa desfazer (aí o usuário esquece o
     * aparelho `AC-…` nos ajustes de Bluetooth).
     */
    fun forgetSmartGuidePairing(onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = accuChekBle.forgetPairing(preferences.accuChekSerial.first())
            onResult(ok)
        }
    }

    /** Esquece o SmartGuide: desfaz o pareamento, apaga serial/PIN/cursor e reinicia o serviço. */
    fun forgetSmartGuide() {
        viewModelScope.launch {
            accuChekBle.forgetPairing(preferences.accuChekSerial.first())
            preferences.clearAccuChekSensor()
            alertManager.onReadingStopped()
            onDataSourceChange(preferences.dataSource.first())
        }
    }

    /** Esquece o Dexcom configurado (ID ou código, endereço e chave) e reinicia o serviço. */
    fun forgetDexcom() {
        viewModelScope.launch {
            val source = preferences.dataSource.first()
            if (DataSourceType.fromId(source) == DataSourceType.DEXCOM_G6) preferences.clearDexcomG6Sensor() else preferences.clearDexcomG7Sensor()
            alertManager.onReadingStopped()
            onDataSourceChange(source)
        }
    }

    private val _state = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _state.asStateFlow()

    // A candidatura de beta de sensor (ADR-0029) mora no Passo 1 do assistente
    // (SensorSetupViewModel) desde o plano 15 — a aba Sensor não escolhe mais o sensor.

    /**
     * "Parar de usar este sensor": volta a ler só do GluSync (o sensor deixa de ser lido por este
     * celular). GluSync não está na lista do assistente — é a fonte de quem não tem sensor aqui.
     */
    fun stopUsingSensor() = onDataSourceChange(DataSourceType.GLUSYNC.id)

    init {
        viewModelScope.launch {
            combine(
                preferences.baseUrl,
                preferences.userEmail,
                preferences.pollingInterval,
                preferences.glucoseUnit,
                preferences.themeMode,
                preferences.dataRetentionDays,
                preferences.timeFormat
            ) { arr ->
                SettingsUiState(
                    baseUrl            = arr[0] as String,
                    email              = arr[1] as String,
                    pollingInterval    = arr[2] as Int,
                    glucoseUnit        = GlucoseUnit.fromString(arr[3] as String),
                    themeMode          = runCatching { ThemeMode.valueOf(arr[4] as String) }.getOrDefault(ThemeMode.SYSTEM),
                    dataRetentionDays  = arr[5] as Int,
                    timeFormat         = TimeFormat.fromString(arr[6] as String)
                )
            // Os ajustes mudam junto com a importação: a mensagem dela não pode sumir por isso.
            }.collect { s -> _state.update { s.copy(backupMsg = it.backupMsg) } }
        }
    }

    val logsEnabled: StateFlow<Boolean> = preferences.logsEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    // ── T85 — Passkeys (beta), default off ────────────────────────────────────
    val passkeysEnabled: StateFlow<Boolean> = preferences.passkeysEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun onPasskeysEnabledChange(enabled: Boolean) {
        viewModelScope.launch { preferences.savePasskeysEnabled(enabled) }
    }

    // ── API Keys — integração, default off ────────────────────────────────────
    val apiKeysEnabled: StateFlow<Boolean> = preferences.apiKeysEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun onApiKeysEnabledChange(enabled: Boolean) {
        viewModelScope.launch { preferences.saveApiKeysEnabled(enabled) }
    }

    val widgetGraphHours: StateFlow<Int> = preferences.widgetGraphHours
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 3)
    val notifGraphHours: StateFlow<Int> = preferences.notifGraphHours
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 3)

    // ── Fase 3 — Fonte de dados + saúde do sensor ─────────────────────────────
    val dataSource: StateFlow<String> = preferences.dataSource
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "GLUSYNC")
    val sensorWarnEnabled: StateFlow<Boolean> = preferences.sensorWarnEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    val sensorEndReminder: StateFlow<Boolean> = preferences.sensorEndReminder
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    fun onSensorEndReminderChange(enabled: Boolean) { viewModelScope.launch { preferences.saveSensorEndReminder(enabled) } }
    val sensorAgingDays: StateFlow<Int> = preferences.sensorAgingDays
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 14)
    val sensorNoSignalMin: StateFlow<Int> = preferences.sensorNoSignalMin
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 20)

    // ── Envio ao GluSync — política de rede (poupar dados móveis) ─────────────
    val uploadOverMobileData: StateFlow<Boolean> = preferences.uploadOverMobileData
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    val uploadMobileIntervalMin: StateFlow<Int> = preferences.uploadMobileIntervalMin
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 15)

    fun onUploadOverMobileDataChange(enabled: Boolean) {
        viewModelScope.launch {
            preferences.saveUploadNetworkPolicy(enabled, uploadMobileIntervalMin.value)
        }
    }

    fun onUploadMobileIntervalMinChange(min: Int) {
        viewModelScope.launch {
            preferences.saveUploadNetworkPolicy(uploadOverMobileData.value, min)
        }
    }

    fun onLogsEnabledChange(enabled: Boolean) {
        viewModelScope.launch { preferences.saveLogsEnabled(enabled) }
    }

    // Variante do sensor (modelo + região, SensorVariantCatalog) — só exibida aqui; quem a escolhe é
    // o assistente de sensor (plano 15).
    val sensorVariantId: StateFlow<String> = preferences.sensorVariantId
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    fun onDataSourceChange(id: String) {
        viewModelScope.launch {
            preferences.saveDataSource(id)
            // Reinicia o serviço para aplicar a nova fonte imediatamente.
            restartReadingService(context)
        }
    }

    /** A permissão de Bluetooth chegou com a aba Sensor aberta. */
    fun onBluetoothAllowed() { viewModelScope.launch { BluetoothAccess.onAllowed(context, preferences) } }

    fun onSensorWarnEnabledChange(enabled: Boolean) {
        viewModelScope.launch {
            preferences.saveSensorWarn(enabled, sensorAgingDays.value, sensorNoSignalMin.value)
        }
    }

    fun onSensorAgingDaysChange(days: Int) {
        viewModelScope.launch {
            preferences.saveSensorWarn(sensorWarnEnabled.value, days, sensorNoSignalMin.value)
        }
    }

    fun onSensorNoSignalMinChange(min: Int) {
        viewModelScope.launch {
            preferences.saveSensorWarn(sensorWarnEnabled.value, sensorAgingDays.value, min)
        }
    }

    fun onWidgetGraphHoursChange(h: Int) { viewModelScope.launch { preferences.saveWidgetGraphHours(h) } }
    fun onNotifGraphHoursChange(h: Int)  { viewModelScope.launch { preferences.saveNotifGraphHours(h) } }

    // ── Android Auto — gráfico ─────────────────────────────────────────────────
    val autoShowGraph: StateFlow<Boolean> = preferences.autoShowGraph
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val autoGraphHours: StateFlow<Int> = preferences.autoGraphHours
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 3)
    val autoGraphTheme: StateFlow<String> = preferences.autoGraphTheme
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "AUTO")

    fun onAutoShowGraphChange(enabled: Boolean) { viewModelScope.launch { preferences.saveAutoShowGraph(enabled) } }
    fun onAutoGraphHoursChange(hours: Int)      { viewModelScope.launch { preferences.saveAutoGraphHours(hours) } }
    fun onAutoGraphThemeChange(theme: String)   { viewModelScope.launch { preferences.saveAutoGraphTheme(theme) } }

    // Salva na hora (mesmo padrão de AlertSettingsScreen) — sem botão "Salvar" pra lembrar de
    // apertar; o flow do DataStore realimenta _state sozinho a cada gravação.
    fun onPollingIntervalChange(v: Int) { viewModelScope.launch { preferences.savePollingInterval(v) } }
    fun onGlucoseUnitChange(v: GlucoseUnit) { viewModelScope.launch { preferences.saveGlucoseUnit(v.name) } }
    fun onThemeModeChange(v: ThemeMode) { viewModelScope.launch { preferences.saveThemeMode(v.name) } }
    fun onTimeFormatChange(v: TimeFormat) { viewModelScope.launch { preferences.saveTimeFormat(v.name) } }

    val graphThemeMode: StateFlow<String> = preferences.graphThemeMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GraphTheme.FOLLOW_APP)
    fun onGraphThemeModeChange(v: String) { viewModelScope.launch { preferences.saveGraphThemeMode(v) } }
    fun onDataRetentionChange(days: Int) {
        viewModelScope.launch {
            if (preferences.requestDataRetention(days)) glucoseRepository.pruneOldReadings(days)
        }
    }

    fun onCancelPendingRetention() { viewModelScope.launch { preferences.cancelPendingRetention() } }

    fun logout(onDone: () -> Unit) {
        viewModelScope.launch {
            // Para o serviço + cancela watchdog; sem isso o watchdog reiniciaria o serviço
            ServiceWatchdogWorker.cancel(context)
            GapBackfillWorker.cancel(context)
            context.stopService(Intent(context, GluSyncService::class.java))
            alertManager.onSignedOut()
            wearBridge.revokeCredential()
            preferences.markBandsToBlank()
            authRepository.logout()
            withContext(Dispatchers.IO) { runCatching { ExportFiles.clear(context) } }
            onDone()
            // Depois de sair da tela, para não segurar a pessoa. Com o relógio longe, o aviso fica guardado e chega na volta.
            withContext(NonCancellable) {
                wearBridge.onSignedOut()
                miBandPusher.blankIfOwed()
                xiaomiPusher.blankIfOwed()
            }
        }
    }

    // ── Backup ────────────────────────────────────────────────────────────────

    /** Texto no idioma do app (no Android < 13 o contexto da aplicação fica no do sistema). */
    private suspend fun text(@StringRes id: Int): String =
        context.withAppLanguage(preferences.appLanguage.first()).getString(id)

    fun exportBackup() {
        if (com.gluview.app.demo.DemoGuard.blocked(context)) return
        viewModelScope.launch {
            runCatching {
                // Anos de diário: montar e gravar travava a tela.
                val file = withContext(Dispatchers.IO) {
                    val json = org.json.JSONObject(preferences.toJsonString())
                        .put("diary", diaryBackup.export()).toString(2)
                    File(ExportFiles.dir(context), "gluview_backup.json").also { it.writeText(json) }
                }
                val uri  = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    // A tela de compartilhar (Android 10+, roda como sistema) só lê o arquivo para a prévia
                    // se a permissão vier pelo ClipData; só com EXTRA_STREAM dava Permission Denial no log.
                    clipData = ClipData.newRawUri(null, uri)
                    putExtra(Intent.EXTRA_SUBJECT, text(R.string.settings_backup_subject))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(Intent.createChooser(intent, text(R.string.settings_backup_chooser)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }.onFailure {
                val failed = text(R.string.settings_backup_export_failed)
                _state.update { it.copy(backupMsg = failed) }
            }
        }
    }

    fun importBackup(uri: Uri) {
        if (com.gluview.app.demo.DemoGuard.blocked(context)) return
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val json = context.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.use { it.readText() } ?: error("empty file")
                    // Primeiro confere tudo; o diário entra inteiro ou não entra; os ajustes por último.
                    preferences.checkBackup(json)
                    org.json.JSONObject(json).optJSONObject("diary")?.let {
                        diaryBackup.import(it)
                        diarySync.requestSync()
                    }
                    preferences.fromJsonString(json)
                }
                val done = text(R.string.settings_backup_restored)
                _state.update { it.copy(backupMsg = done) }
            }.onFailure { e ->
                val why = text(when ((e as? InvalidBackup)?.part) {
                    InvalidBackup.Part.LIMITS -> R.string.settings_backup_invalid_limits
                    InvalidBackup.Part.ALERTS -> R.string.settings_backup_invalid_alerts
                    InvalidBackup.Part.PROFILE -> R.string.settings_backup_invalid_profile
                    InvalidBackup.Part.FILE, null -> R.string.settings_backup_import_failed
                })
                _state.update { it.copy(backupMsg = why) }
            }
        }
    }

    fun clearBackupMsg() {
        _state.update { it.copy(backupMsg = null) }
    }

    // ── Modo Debug/Admin — gerador de dados sintéticos ─────────────────────────
    // isAdmin lê a claim "admin" do access token já salvo (a mesma que o servidor exige nas rotas
    // de admin) — sem chamada de rede extra e sem e-mail fixo no código público.
    val isAdmin: StateFlow<Boolean> = preferences.accessToken
        .map { JwtClaims.isAdmin(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    // ── Modo Seguidor — esconde seções específicas de paciente/sensor ──────────
    val isFollowerOnly: StateFlow<Boolean> = preferences.isFollowerOnly
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    // ── Modo 100% local — esconde seções dependentes de conta/GluSync ──────────
    val cloudAllowed: StateFlow<Boolean> = preferences.cloudUploadAllowed
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val isLocalOnly: StateFlow<Boolean> = preferences.localOnlyMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    // ── S29 — Retenção pendente (período de arrependimento de 7 dias) ──────────
    val pendingRetentionDays: StateFlow<Int> = preferences.pendingRetentionDays
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val pendingRetentionChangeAtMs: StateFlow<Long> = preferences.pendingRetentionChangeAtMs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    // ── Nome de exibição — cadastro já coletava, faltava editar depois. Sem nome, o
    // seguidor via o e-mail do paciente no seletor em vez de um nome (CaregiverLinkViewDto
    // .otherPartyName já prefere nome sobre e-mail; só faltava ter como preencher).
    private val _displayName = MutableStateFlow("")
    val displayName: StateFlow<String> = _displayName.asStateFlow()

    private val _displayNameSaving = MutableStateFlow(false)
    val displayNameSaving: StateFlow<Boolean> = _displayNameSaving.asStateFlow()

    private val _displayNameSaved = MutableStateFlow(false)
    val displayNameSaved: StateFlow<Boolean> = _displayNameSaved.asStateFlow()

    private val _displayNameMessage = MutableStateFlow<String?>(null)
    val displayNameMessage: StateFlow<String?> = _displayNameMessage.asStateFlow()

    /** L6: o nome não carregou — salvar mandaria o campo vazio e apagaria o nome no servidor. */
    private val _displayNameLoadFailed = MutableStateFlow(false)
    val displayNameLoadFailed: StateFlow<Boolean> = _displayNameLoadFailed.asStateFlow()

    init { loadDisplayName() }

    fun loadDisplayName() {
        viewModelScope.launch {
            if (!preferences.localOnlyMode.first()) {
                runCatching { caregiverRepository.me() }
                    .onSuccess { _displayName.value = it.displayName ?: ""; _displayNameLoadFailed.value = false }
                    .onFailure { _displayNameLoadFailed.value = true }
            }
        }
    }

    fun onDisplayNameChange(name: String) { _displayName.value = name; _displayNameSaved.value = false }

    fun saveDisplayName() {
        if (_displayNameLoadFailed.value) return
        viewModelScope.launch {
            _displayNameSaving.value = true
            runCatching { caregiverRepository.updateDisplayName(_displayName.value) }
                .onSuccess { ok ->
                    _displayNameMessage.value = if (ok)
                        context.getString(com.gluview.app.R.string.settings_display_name_saved)
                    else
                        context.getString(com.gluview.app.R.string.settings_display_name_error)
                    _displayNameSaved.value = ok
                }
                .onFailure { _displayNameMessage.value = context.getString(com.gluview.app.R.string.settings_display_name_error) }
            _displayNameSaving.value = false
        }
    }

    fun clearDisplayNameMessage() { _displayNameMessage.value = null }

    // ── Conta — troca de senha (mesmo par forgot/reset que a tela de login já usa; aqui o
    // e-mail já é conhecido, então pula direto pro "enviar código") ───────────────────────────
    private val _passwordCodeSent = MutableStateFlow(false)
    val passwordCodeSent: StateFlow<Boolean> = _passwordCodeSent.asStateFlow()

    private val _passwordCode = MutableStateFlow("")
    val passwordCode: StateFlow<String> = _passwordCode.asStateFlow()

    private val _newAccountPassword = MutableStateFlow("")
    val newAccountPassword: StateFlow<String> = _newAccountPassword.asStateFlow()

    private val _passwordChangeLoading = MutableStateFlow(false)
    val passwordChangeLoading: StateFlow<Boolean> = _passwordChangeLoading.asStateFlow()

    private val _accountMessage = MutableStateFlow<String?>(null)
    val accountMessage: StateFlow<String?> = _accountMessage.asStateFlow()

    // ── ADR-0030 — nuvem e acompanhamento (liberação por pedido) ───────────────
    val cloudSyncState: StateFlow<String> = preferences.cloudSyncState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    private val _cloudSyncRequesting = MutableStateFlow(false)
    val cloudSyncRequesting: StateFlow<Boolean> = _cloudSyncRequesting.asStateFlow()

    /** Ao abrir a tela: reconsulta se a última consulta tem mais de 1 min (concessão recente aparece). */
    fun refreshCloudSync() {
        viewModelScope.launch { runCatching { cloudAccess.refreshIfStale(maxAgeMs = 60_000L) } }
    }

    fun requestCloudSync() {
        viewModelScope.launch {
            _cloudSyncRequesting.value = true
            val result = cloudAccess.request()
            _accountMessage.value = context.getString(
                if (result.isSuccess) com.gluview.app.R.string.settings_cloud_requested
                else com.gluview.app.R.string.settings_cloud_request_error)
            if (result.isFailure) runCatching { cloudAccess.refresh() } // ex.: pedido já existia
            _cloudSyncRequesting.value = false
        }
    }

    fun requestPasswordChangeCode() {
        viewModelScope.launch {
            _passwordChangeLoading.value = true
            val result = authRepository.forgotPassword(_state.value.email)
            _accountMessage.value = if (result.isSuccess)
                context.getString(com.gluview.app.R.string.settings_password_code_sent)
            else
                result.exceptionOrNull()?.message ?: context.getString(com.gluview.app.R.string.settings_password_change_error)
            if (result.isSuccess) _passwordCodeSent.value = true
            _passwordChangeLoading.value = false
        }
    }

    fun onPasswordCodeChange(v: String) { if (v.length <= 6) _passwordCode.value = v }
    fun onNewAccountPasswordChange(v: String) { _newAccountPassword.value = v }

    fun confirmPasswordChange() {
        viewModelScope.launch {
            _passwordChangeLoading.value = true
            val result = authRepository.resetPassword(_state.value.email, _passwordCode.value, _newAccountPassword.value)
            _accountMessage.value = if (result.isSuccess)
                context.getString(com.gluview.app.R.string.settings_password_changed)
            else
                result.exceptionOrNull()?.message ?: context.getString(com.gluview.app.R.string.settings_password_change_error)
            if (result.isSuccess) {
                _passwordCodeSent.value = false
                _passwordCode.value = ""
                _newAccountPassword.value = ""
            }
            _passwordChangeLoading.value = false
        }
    }

    fun cancelPasswordChange() {
        _passwordCodeSent.value = false
        _passwordCode.value = ""
        _newAccountPassword.value = ""
    }

    fun clearAccountMessage() { _accountMessage.value = null }

    // ── Idioma ────────────────────────────────────────────────────────────────
    val appLanguage: StateFlow<String> = preferences.appLanguage
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "pt")

    fun onLanguageChange(lang: String) {
        viewModelScope.launch {
            preferences.saveAppLanguage(lang)
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(lang))
        }
    }

    private val _debugSeedEnabled = MutableStateFlow(false)
    val debugSeedEnabled: StateFlow<Boolean> = _debugSeedEnabled.asStateFlow()

    private val _debugBusy = MutableStateFlow(false)
    val debugBusy: StateFlow<Boolean> = _debugBusy.asStateFlow()

    private val _debugMessage = MutableStateFlow<String?>(null)
    val debugMessage: StateFlow<String?> = _debugMessage.asStateFlow()

    /** Chamado pela tela ao entrar (se admin) — reflete o interruptor com o estado real do servidor. */
    fun refreshDebugStatus() {
        viewModelScope.launch {
            runCatching { debugRepository.isContinuousEnabled() }
                .onSuccess { _debugSeedEnabled.value = it }
        }
    }

    fun onDebugBackfillClick() {
        viewModelScope.launch {
            _debugBusy.value = true
            runCatching { debugRepository.backfillToday() }
                .onSuccess { count -> _debugMessage.value = "Geradas $count leituras de hoje." }
                .onFailure { e -> _debugMessage.value = "Erro: ${e.message}" }
            _debugBusy.value = false
        }
    }

    fun onDebugSeedToggle(enabled: Boolean) {
        viewModelScope.launch {
            _debugBusy.value = true
            runCatching { debugRepository.setContinuousEnabled(enabled) }
                .onSuccess { _debugSeedEnabled.value = enabled }
                .onFailure { e -> _debugMessage.value = "Erro: ${e.message}" }
            _debugBusy.value = false
        }
    }

    fun clearDebugMessage() { _debugMessage.value = null }
}
