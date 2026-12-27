package com.gluview.app.data.datastore

import com.gluview.app.domain.profile.DiabetesType
import com.gluview.app.domain.profile.PatientProfile
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.gluview.app.alert.AlarmHealth
import com.gluview.app.alert.AlertType
import com.gluview.app.data.aaps.clientcontrol.AapsOutbox
import com.gluview.app.data.sibionics.EcoStartRequest
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.FollowedPatient
import com.gluview.app.domain.model.FollowedReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.util.GraphTheme
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Minutos de repetição, previsão e ligação. Um zero guardado por engano faria o alarme repetir sem parar. */
private val ALERT_MINUTES = 1..30

@Singleton
class AppPreferences @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    @ApplicationContext private val appContext: Context
) {
    // Auditoria 2026-07-09 (achado #3) — access_token/refresh_token saíram do DataStore (texto
    // plano em disco) e foram pra um SharedPreferences separado, cifrado via Android Keystore
    // (EncryptedSharedPreferences/Tink). Só os tokens moram aqui — todo o resto do app continua
    // no DataStore normal, sem mudança de comportamento. Lazy: a primeira leitura/escrita cria a
    // master key no Keystore, então isso só deve rodar em background (ver KEY_ACCESS_TOKEN/
    // KEY_REFRESH_TOKEN abaixo, que não existem mais como PreferencesKey do DataStore).
    // Auditoria 28 (AUD-040): SecurePrefs recria o arquivo que não abre mais (troca de celular) em vez de fechar o app.
    // As chaves dos sensores continuam no DataStore de propósito: o cofre fora do ar não pode parar a leitura.
    private val securePrefs: VaultPrefs by lazy {
        SecurePrefs.open(appContext, com.gluview.app.demo.DemoMode.securePrefsName)
    }

    /** As chaves do DataStore ficam em [AppPreferenceKeys]; aqui, só as do arquivo cifrado. */
    companion object : AppPreferenceKeys() {
        // access_token/refresh_token NÃO ficam mais aqui — ver securePrefs acima (achado #3).
        private const val SECURE_KEY_ACCESS_TOKEN  = "access_token"
        private const val SECURE_KEY_REFRESH_TOKEN = "refresh_token"
        // Expiração do access token (epoch ms) — permite renovar PROATIVAMENTE antes do vencimento,
        // em vez de só reagir depois que a conexão já falhou com negotiate 401.
        private const val SECURE_KEY_ACCESS_EXPIRES_AT = "access_expires_at"
        // Idempotency key da próxima tentativa de refresh — estável enquanto o refresh token
        // salvo não mudar, pra o servidor reconhecer um retry (perda de resposta de rede) do
        // MESMO client em vez de tratar como reuso de token roubado. Ver TokenRefreshCoordinator.
        private const val SECURE_KEY_PENDING_REFRESH_REQUEST_ID = "pending_refresh_request_id"
        private const val SECURE_KEY_DEXCOM_UP_PASSWORD = "dexcom_upload_password"
        private const val SECURE_KEY_OWN_NS_CREDENTIAL = "own_ns_credential"
        private val SECRET_MIBAND = Secret("miband_auth_key", KEY_MIBAND_AUTH_KEY)
        private val SECRET_XIAOMI = Secret("xiaomi_band_key", KEY_XIAOMI_KEY)
        private val SECRET_IFTTT = Secret("ifttt_api_key", KEY_IFTTT_API_KEY)
        private val SECRET_PUSHOVER = Secret("pushover_user_key", KEY_PUSHOVER_USER_KEY)
        const val BAND_HUAMI = "huami"
        const val BAND_XIAOMI = "xiaomi"
        private val SECRETS = listOf(SECRET_MIBAND, SECRET_XIAOMI, SECRET_IFTTT, SECRET_PUSHOVER)
    }

    private fun <T> Flow<Preferences>.safeMap(default: T, block: (Preferences) -> T): Flow<T> =
        catch { if (it is IOException) emit(emptyPreferences()) else throw it }
            .map { block(it) }

    /** Chave de outro serviço ou aparelho, guardada no arquivo cifrado como [name]. [plain]: onde ficava antes, sem cifra. */
    private class Secret(val name: String, val plain: Preferences.Key<String>)
    /** O arquivo cifrado não avisa quando muda; a tela que mostra a chave precisa saber. */
    private val secretEdits = MutableStateFlow(0)

    /** Enquanto a chave antiga existir, vale ela: ainda não foi para o cofre ([moveSecretsToVault]). */
    private fun secret(s: Secret): Flow<String> =
        combine(dataStore.data.safeMap("") { it[s.plain].orEmpty() }, secretEdits) { plain, _ ->
            plain.ifBlank { securePrefs.getString(s.name, "").orEmpty() }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)

    /** Com o cofre fora do ar, a chave espera no lugar antigo: perdê-la obrigaria a parear a pulseira de novo. */
    private suspend fun saveSecret(s: Secret, value: String) {
        val kept = withContext(Dispatchers.IO) {
            securePrefs.edit().apply { if (value.isBlank()) remove(s.name) else putString(s.name, value) }.commit()
        }
        dataStore.edit { if (kept || value.isBlank()) it.remove(s.plain) else it[s.plain] = value }
        secretEdits.update { it + 1 }
    }

    /** Leva para o cofre as chaves que versões antigas guardavam sem cifra. Chamado ao abrir o app; repetir não faz mal. */
    suspend fun moveSecretsToVault() {
        val saved = dataStore.data.first()
        for (s in SECRETS) {
            val plain = saved[s.plain] ?: continue
            if (plain.isBlank()) dataStore.edit { it.remove(s.plain) } else saveSecret(s, plain)
        }
    }

    /** A sessão sumiu com o cofre ([VaultPrefs.lost]), sem a pessoa ter saído da conta. */
    private val sessionLost: Flow<Boolean> = flow {
        emit(securePrefs.getString(SECURE_KEY_ACCESS_TOKEN, "").isNullOrBlank() && securePrefs.lost)
    }

    // ── Conexão ───────────────────────────────────────────────────────────────
    val baseUrl: Flow<String>      = dataStore.data.safeMap("") { it[KEY_BASE_URL] ?: "" }
    // Cold flow: lê o SharedPreferences cifrado a cada coleta (todo consumidor no app usa
    // .first(), nunca .collect() contínuo, então não precisa observar mudanças ao vivo).
    val accessToken: Flow<String>  = flow { emit(securePrefs.getString(SECURE_KEY_ACCESS_TOKEN, "") ?: "") }
    val refreshToken: Flow<String> = flow { emit(securePrefs.getString(SECURE_KEY_REFRESH_TOKEN, "") ?: "") }
    // 0L = desconhecido (login antigo, de antes desta chave existir) — quem consome trata como "não sei quando expira".
    val accessTokenExpiresAtMs: Flow<Long> = flow { emit(securePrefs.getLong(SECURE_KEY_ACCESS_EXPIRES_AT, 0L)) }
    val pendingRefreshRequestId: Flow<String> = flow { emit(securePrefs.getString(SECURE_KEY_PENDING_REFRESH_REQUEST_ID, "") ?: "") }
    val userEmail: Flow<String>    = dataStore.data.safeMap("") { it[KEY_USER_EMAIL] ?: "" }
    val pendingAppAccessRequestId: Flow<String> =
        dataStore.data.safeMap("") { it[KEY_PENDING_APP_ACCESS_REQUEST_ID] ?: "" }

    // ── Display ───────────────────────────────────────────────────────────────
    val pollingInterval: Flow<Int>    = dataStore.data.safeMap(3)       { it[KEY_POLLING_INTERVAL] ?: 3 }
    val glucoseUnit: Flow<String>     = dataStore.data.safeMap("MG_DL") { it[KEY_GLUCOSE_UNIT] ?: "MG_DL" }
    val themeMode: Flow<String>       = dataStore.data.safeMap("SYSTEM") { it[KEY_THEME_MODE] ?: "SYSTEM" }
    val graphThemeMode: Flow<String>  = dataStore.data.safeMap(GraphTheme.FOLLOW_APP) { it[KEY_GRAPH_THEME] ?: GraphTheme.FOLLOW_APP }
    // Padrão CONFIRMED_ONLY: o valor mostrado/alertado segue a leitura CONSOLIDADA (a que a
    // calibração confirmou, ~5 min), não cada pacote de minuto. Nada deixa de ser gravado no
    // aparelho; a nuvem só recebe as provisórias quando o modo não é este (ver CloudUploadQueue).
    // Sem risco de atrasar alarme: um alerta só dispara quando a glicemia MUDA de zona, e mudar
    // de valor é exatamente o que marca uma leitura como confirmada (ver Reading.confirmed).
    val glucoseDisplayMode: Flow<String> = dataStore.data.safeMap("CONFIRMED_ONLY") { it[KEY_GLUCOSE_DISPLAY_MODE] ?: "CONFIRMED_ONLY" }
    val timeFormat: Flow<String>      = dataStore.data.safeMap("H24") { it[KEY_TIME_FORMAT] ?: "H24" }

    // ── Faixas ────────────────────────────────────────────────────────────────
    /** Os 4 limites juntos: a regra única de zona do app (L2, ver [GlucoseThresholds]). */
    val glucoseThresholds: Flow<GlucoseThresholds> = dataStore.data.safeMap(GlucoseThresholds.DEFAULT, ::limits)
    val urgentLowThreshold: Flow<Float>  = glucoseThresholds.map { it.urgentLow }
    val lowThreshold: Flow<Float>        = glucoseThresholds.map { it.low }
    val highThreshold: Flow<Float>       = glucoseThresholds.map { it.high }
    val urgentHighThreshold: Flow<Float> = glucoseThresholds.map { it.urgentHigh }

    private fun limits(p: Preferences) = GlucoseThresholds.stored(
        p[KEY_THRESHOLD_URGENT_LOW], p[KEY_THRESHOLD_LOW], p[KEY_THRESHOLD_HIGH], p[KEY_THRESHOLD_URGENT_HIGH])

    // ── Plano 24 — Perfil do paciente (independente dos limites de alerta) ────
    val targetLowMgDl: Flow<Float> = dataStore.data.safeMap(70f) { it[KEY_TARGET_LOW] ?: 70f }
    val targetHighMgDl: Flow<Float> = dataStore.data.safeMap(180f) { it[KEY_TARGET_HIGH] ?: 180f }
    val profileOpened: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_PROFILE_OPENED] ?: false }
    val profileWizardDone: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_PROFILE_WIZARD_DONE] ?: false }
    val calendarColorByMean: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_CALENDAR_COLOR_BY_MEAN] ?: false }

    val patientProfile: Flow<PatientProfile> = dataStore.data.safeMap(
        PatientProfile()
    ) { p ->
        val low = p[KEY_TARGET_LOW] ?: PatientProfile.DEFAULT_TARGET_LOW
        val high = p[KEY_TARGET_HIGH] ?: PatientProfile.DEFAULT_TARGET_HIGH
        val valid = PatientProfile.isValidTargetRange(low, high)
        PatientProfile(
            displayName = p[KEY_PROFILE_DISPLAY_NAME] ?: "",
            diabetesType = DiabetesType.fromKey(p[KEY_PROFILE_DIABETES_TYPE]),
            diagnosisYear = p[KEY_PROFILE_DIAGNOSIS_YEAR],
            targetLowMgDl = if (valid) low else PatientProfile.DEFAULT_TARGET_LOW,
            targetHighMgDl = if (valid) high else PatientProfile.DEFAULT_TARGET_HIGH,
            wakeTimeMin = p[KEY_PROFILE_WAKE_MIN] ?: PatientProfile.DEFAULT_WAKE_MIN,
            breakfastTimeMin = p[KEY_PROFILE_BREAKFAST_MIN] ?: PatientProfile.DEFAULT_BREAKFAST_MIN,
            lunchTimeMin = p[KEY_PROFILE_LUNCH_MIN] ?: PatientProfile.DEFAULT_LUNCH_MIN,
            dinnerTimeMin = p[KEY_PROFILE_DINNER_MIN] ?: PatientProfile.DEFAULT_DINNER_MIN,
            bedTimeMin = p[KEY_PROFILE_BED_MIN] ?: PatientProfile.DEFAULT_BED_MIN,
            postMealHours = p[KEY_PROFILE_POST_MEAL_HOURS] ?: PatientProfile.DEFAULT_POST_MEAL_HOURS
        )
    }

    suspend fun savePatientProfile(
        profile: PatientProfile,
        markOpened: Boolean = true
    ) = dataStore.edit {
        it[KEY_PROFILE_DISPLAY_NAME] = profile.displayName.trim()
        if (profile.diabetesType != null) it[KEY_PROFILE_DIABETES_TYPE] = profile.diabetesType.key
        else it.remove(KEY_PROFILE_DIABETES_TYPE)
        if (profile.diagnosisYear != null) it[KEY_PROFILE_DIAGNOSIS_YEAR] = profile.diagnosisYear
        else it.remove(KEY_PROFILE_DIAGNOSIS_YEAR)
        it[KEY_TARGET_LOW] = profile.targetLowMgDl
        it[KEY_TARGET_HIGH] = profile.targetHighMgDl
        it[KEY_PROFILE_WAKE_MIN] = profile.wakeTimeMin.coerceIn(0, 1439)
        it[KEY_PROFILE_BREAKFAST_MIN] = profile.breakfastTimeMin.coerceIn(0, 1439)
        it[KEY_PROFILE_LUNCH_MIN] = profile.lunchTimeMin.coerceIn(0, 1439)
        it[KEY_PROFILE_DINNER_MIN] = profile.dinnerTimeMin.coerceIn(0, 1439)
        it[KEY_PROFILE_BED_MIN] = profile.bedTimeMin.coerceIn(0, 1439)
        it[KEY_PROFILE_POST_MEAL_HOURS] = if (profile.postMealHours == 1) 1 else 2
        if (markOpened) it[KEY_PROFILE_OPENED] = true
    }

    suspend fun markProfileOpened() = dataStore.edit { it[KEY_PROFILE_OPENED] = true }
    suspend fun markProfileWizardDone() = dataStore.edit { it[KEY_PROFILE_WIZARD_DONE] = true }
    suspend fun saveCalendarColorByMean(byMean: Boolean) = dataStore.edit { it[KEY_CALENDAR_COLOR_BY_MEAN] = byMean }

    /** 1.8.3 — nome do paciente no PDF "Glicemias por horário" ("" = ainda não digitado). */
    val reportPatientName: Flow<String> = dataStore.data.safeMap("") { it[KEY_REPORT_PATIENT_NAME] ?: "" }
    suspend fun saveReportPatientName(name: String) = dataStore.edit { it[KEY_REPORT_PATIENT_NAME] = name.trim() }

    // access_token agora mora no securePrefs cifrado (achado #3) — combina com o resto,
    // que continua no DataStore normal. Se ele sumiu com o cofre, o sensor deste celular continua lendo e avisando
    // enquanto o app pede o login de novo.
    val isConfigured: Flow<Boolean> = combine(
        dataStore.data.safeMap(emptyPreferences()) { it }, accessToken, sessionLost
    ) { prefs, token, lost ->
        val hasUrl = !prefs[KEY_BASE_URL].isNullOrBlank()
        prefs[KEY_LOCAL_ONLY_MODE] == true || (hasUrl && token.isNotBlank()) ||
            (hasUrl && lost && DataSourceType.fromId(prefs[KEY_DATA_SOURCE] ?: "").isLocalSensor)
    }

    // ── Modo 100% local — sem conta/GluSync, tudo no aparelho ───────────────────
    val localOnlyMode: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_LOCAL_ONLY_MODE] ?: false }
    suspend fun saveLocalOnlyMode(enabled: Boolean) = dataStore.edit { it[KEY_LOCAL_ONLY_MODE] = enabled }

    /** Tem conta no GluSync (login feito). Diferente de [isConfigured], que também vale para quem
     *  usava o app sem conta antes da ADR-0030 e é o que decide se o serviço do sensor roda. */
    val hasAccount: Flow<Boolean> = combine(dataStore.data.safeMap("") { it[KEY_BASE_URL] ?: "" }, accessToken) { baseUrl, token ->
        baseUrl.isNotBlank() && token.isNotBlank()
    }

    /** O que a abertura do app precisa saber antes da primeira tela, em uma leitura só. */
    data class LaunchState(
        val configured: Boolean, val hasAccount: Boolean, val onboardingDone: Boolean, val termsVersion: Int,
        val themeMode: String, val language: String, val accountPromptPostponedAtMs: Long
    )

    suspend fun launchState() = LaunchState(
        isConfigured.first(), hasAccount.first(), onboardingDone.first(), termsAcceptedVersion.first(),
        themeMode.first(), appLanguage.first(), accountPromptPostponedAtMs.first()
    )

    /** Variante escolhida/detectada do sensor (ver SensorVariantCatalog.resolve). */
    val sensorVariantId: Flow<String> = dataStore.data.safeMap("") { it[KEY_SENSOR_VARIANT_ID] ?: "" }
    suspend fun saveSensorVariantId(id: String) = dataStore.edit { it[KEY_SENSOR_VARIANT_ID] = id }
    /** Plano 27, A4 — app oficial do sensor lido pela notificação ("" = nenhum escolhido). */
    val notificationAppPackage: Flow<String> = dataStore.data.safeMap("") { it[KEY_NOTIFICATION_APP_PACKAGE] ?: "" }
    suspend fun saveNotificationAppPackage(pkg: String) = dataStore.edit { it[KEY_NOTIFICATION_APP_PACKAGE] = pkg }

    val accountPromptPostponedAtMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_ACCOUNT_PROMPT_POSTPONED_AT] ?: 0L }
    suspend fun saveAccountPromptPostponedAtMs(ms: Long) = dataStore.edit { it[KEY_ACCOUNT_PROMPT_POSTPONED_AT] = ms }

    // ── ADR-0030 — liberação da nuvem e acompanhamento (pedido "cloud_sync") ─────
    // Estado devolvido pelo GluSync: approved | pending | waitlisted | rejected | revoked | none;
    // "" = ainda não consultado. Quem decide de verdade é o servidor; isto só evita que o app
    // tente enviar (e gaste bateria, dados e servidor) quando já sabe que não pode.
    val cloudSyncState: Flow<String> = dataStore.data.safeMap("") { it[KEY_CLOUD_SYNC_STATE] ?: "" }
    val cloudUploadAllowed: Flow<Boolean> = cloudSyncState.map { it == "approved" }
    val cloudSyncCheckedAtMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_CLOUD_SYNC_CHECKED_AT] ?: 0L }
    suspend fun saveCloudSyncState(state: String, checkedAtMs: Long = System.currentTimeMillis()) = dataStore.edit {
        if (it[KEY_CLOUD_SYNC_STATE] == "approved" && state != "approved" && KEY_CLOUD_STOPPED_AT !in it) it[KEY_CLOUD_STOPPED_AT] = checkedAtMs
        it[KEY_CLOUD_SYNC_STATE] = state
        it[KEY_CLOUD_SYNC_CHECKED_AT] = checkedAtMs
    }

    // ── Diário e lembretes (plano 17) ─────────────────────────────────────────
    /** O GluSync recusou o diário (sem liberação): não tenta de novo antes disto. */
    val diaryCloudBlockedUntil: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_DIARY_CLOUD_BLOCKED_UNTIL] ?: 0L }
    suspend fun saveDiaryCloudBlockedUntil(ms: Long) = dataStore.edit { it[KEY_DIARY_CLOUD_BLOCKED_UNTIL] = ms }
    val diaryLastPullMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_DIARY_LAST_PULL_MS] ?: 0L }
    suspend fun saveDiaryLastPullMs(ms: Long) = dataStore.edit { it[KEY_DIARY_LAST_PULL_MS] = ms }
    /** Última busca do período inteiro (uma por dia), que também acha o que mudou em registros antigos. */
    val diaryLastFullPullMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_DIARY_LAST_FULL_PULL_MS] ?: 0L }
    suspend fun saveDiaryLastFullPullMs(ms: Long) = dataStore.edit { it[KEY_DIARY_LAST_FULL_PULL_MS] = ms }
    val diaryLastSyncMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_DIARY_LAST_SYNC_MS] ?: 0L }
    suspend fun saveDiaryLastSyncMs(ms: Long) = dataStore.edit { it[KEY_DIARY_LAST_SYNC_MS] = ms }
    /** Aviso "subindo rápido sem refeição registrada" (F2.4) — desligado por padrão. */
    val smartMealPrompt: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_SMART_MEAL_PROMPT] ?: false }
    suspend fun saveSmartMealPrompt(enabled: Boolean) = dataStore.edit { it[KEY_SMART_MEAL_PROMPT] = enabled }
    val smartMealPromptLastAt: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_SMART_MEAL_PROMPT_LAST_AT] ?: 0L }
    suspend fun saveSmartMealPromptLastAt(ms: Long) = dataStore.edit { it[KEY_SMART_MEAL_PROMPT_LAST_AT] = ms }
    /** Botão "Registrar no diário" na notificação fixa (pedido do Felipe, 10/11/2026) — ligado por padrão. */
    val notifQuickAdd: Flow<Boolean> = dataStore.data.safeMap(true) { it[KEY_NOTIF_QUICK_ADD] ?: true }
    suspend fun saveNotifQuickAdd(enabled: Boolean) = dataStore.edit { it[KEY_NOTIF_QUICK_ADD] = enabled }
    val localBroadcastEnabled: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_LOCAL_BROADCAST_ENABLED] ?: false }
    val localBroadcastPackages: Flow<Set<String>> = dataStore.data.safeMap(emptySet()) { it[KEY_LOCAL_BROADCAST_PACKAGES] ?: emptySet() }
    suspend fun saveLocalBroadcastEnabled(enabled: Boolean) = dataStore.edit { it[KEY_LOCAL_BROADCAST_ENABLED] = enabled }
    suspend fun saveLocalBroadcastPackages(pkgs: Set<String>) = dataStore.edit { it[KEY_LOCAL_BROADCAST_PACKAGES] = pkgs }
    /** Broadcast do xDrip+ recebido (ver XdripOrigin): pacote do app escolhido; "" = nenhum, e a glicemia não vale para dose. */
    val xdripInApp: Flow<String> = dataStore.data.safeMap("") { it[KEY_XDRIP_IN_APP] ?: "" }
    /** A origem que o app escolhido declara; "" = ainda não chegou nada dele. */
    val xdripInDeclared: Flow<String> = dataStore.data.safeMap("") { it[KEY_XDRIP_IN_DECLARED] ?: "" }
    /** A origem declarada mudou para esta, e a pessoa ainda não confirmou. */
    val xdripInChangedTo: Flow<String> = dataStore.data.safeMap("") { it[KEY_XDRIP_IN_CHANGED_TO] ?: "" }
    suspend fun saveXdripIn(app: String, declared: String, changedTo: String = "") = dataStore.edit {
        it[KEY_XDRIP_IN_APP] = app; it[KEY_XDRIP_IN_DECLARED] = declared; it[KEY_XDRIP_IN_CHANGED_TO] = changedTo
    }
    /** Plano 25, L1 — integração com o AndroidAPS: recebe o estado da alça e os tratamentos dele. */
    val aapsIntegration: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_AAPS_INTEGRATION] ?: false }
    suspend fun saveAapsIntegration(on: Boolean) = dataStore.edit { it[KEY_AAPS_INTEGRATION] = on }
    val aapsLastStatusJson: Flow<String> = dataStore.data.safeMap("") { it[KEY_AAPS_LAST_STATUS] ?: "" }
    suspend fun saveAapsLastStatusJson(json: String) = dataStore.edit { it[KEY_AAPS_LAST_STATUS] = json }
    /** Última vez que o AAPS deu sinal (ou a hora em que a integração foi desligada com ele ativo); 0 = nunca. */
    val aapsLastHeardMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_AAPS_LAST_HEARD] ?: 0L }
    suspend fun saveAapsLastHeardMs(ms: Long) = dataStore.edit { it[KEY_AAPS_LAST_HEARD] = ms }
    /** Registros do diário por enviar ao AAPS. Fora do backup: os ids são deste celular. */
    val aapsOutbox: Flow<AapsOutbox> = dataStore.data.safeMap(AapsOutbox()) { AapsOutbox.decode(it[KEY_AAPS_OUTBOX]) }
    suspend fun updateAapsOutbox(change: (AapsOutbox) -> AapsOutbox) = dataStore.edit {
        it[KEY_AAPS_OUTBOX] = change(AapsOutbox.decode(it[KEY_AAPS_OUTBOX])).encode()
    }
    /** Notificação, sem som, de que há registro por enviar ao AAPS com o app fechado. */
    val aapsQueueNotify: Flow<Boolean> = dataStore.data.safeMap(true) { it[KEY_AAPS_QUEUE_NOTIFY] ?: true }
    suspend fun saveAapsQueueNotify(on: Boolean) = dataStore.edit { it[KEY_AAPS_QUEUE_NOTIFY] = on }
    /** Home: linha de mínima/média/máxima das últimas 24 h. */
    val homeShowStats: Flow<Boolean> = dataStore.data.safeMap(true) { it[KEY_HOME_SHOW_STATS] ?: true }
    suspend fun saveHomeShowStats(show: Boolean) = dataStore.edit { it[KEY_HOME_SHOW_STATS] = show }
    /** Home: linha do diário de hoje (carboidrato e insulina). */
    val homeShowDiary: Flow<Boolean> = dataStore.data.safeMap(true) { it[KEY_HOME_SHOW_DIARY] ?: true }
    suspend fun saveHomeShowDiary(show: Boolean) = dataStore.edit { it[KEY_HOME_SHOW_DIARY] = show }
    /** Plano 21, F4: perfil terapêutico; null = ainda não configurado (calculadora fica bloqueada). */
    val therapyProfile: Flow<com.gluview.therapy.TherapyProfile?> = dataStore.data
        .safeMap(null) { com.gluview.therapy.ProfileCodec.decode(it[KEY_THERAPY_PROFILE]) }
    suspend fun saveTherapyProfile(p: com.gluview.therapy.TherapyProfile) =
        dataStore.edit { it[KEY_THERAPY_PROFILE] = com.gluview.therapy.ProfileCodec.encode(p) }
    val doseFeatures: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_DOSE_FEATURES] ?: false }
    suspend fun saveDoseFeatures(on: Boolean) = dataStore.edit { it[KEY_DOSE_FEATURES] = on }
    val doseIntroAcceptedAt: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_DOSE_INTRO_ACCEPTED_AT] ?: 0L }
    suspend fun saveDoseIntroAccepted(at: Long) = dataStore.edit { it[KEY_DOSE_INTRO_ACCEPTED_AT] = at }
    val calibrationEnabled: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_CALIBRATION_ENABLED] ?: false }
    suspend fun saveCalibrationEnabled(on: Boolean) = dataStore.edit { it[KEY_CALIBRATION_ENABLED] = on }
    val calibrationPairs: Flow<String> = dataStore.data.safeMap("") { it[KEY_CALIBRATION_PAIRS] ?: "" }
    suspend fun saveCalibrationPairs(raw: String) = dataStore.edit { it[KEY_CALIBRATION_PAIRS] = raw }
    val smoothingMethod: Flow<com.gluview.therapy.SmoothingMethod> = dataStore.data.safeMap(com.gluview.therapy.SmoothingMethod.OFF) {
        com.gluview.therapy.SmoothingMethod.entries.firstOrNull { m -> m.name == it[KEY_SMOOTHING] } ?: com.gluview.therapy.SmoothingMethod.OFF }
    suspend fun saveSmoothingMethod(m: com.gluview.therapy.SmoothingMethod) = dataStore.edit { it[KEY_SMOOTHING] = m.name }
    /** Plano 21, F1: janela flutuante de glicemia (desligada por padrão). */
    val floatingConfig: Flow<com.gluview.app.overlay.FloatingConfig> = dataStore.data
        .safeMap(com.gluview.app.overlay.FloatingConfig()) { com.gluview.app.overlay.FloatingConfig.decode(it[KEY_FLOATING_CONFIG]) }
    suspend fun saveFloatingConfig(config: com.gluview.app.overlay.FloatingConfig) =
        dataStore.edit { it[KEY_FLOATING_CONFIG] = config.encode() }

    /** Plano 27, Bloco D — ajustes do modo cabeceira (uma chave só, como a janela flutuante). */
    val bedsideConfig: Flow<com.gluview.app.bedside.BedsideConfig> = dataStore.data
        .safeMap(com.gluview.app.bedside.BedsideConfig()) { com.gluview.app.bedside.BedsideConfig.decode(it[KEY_BEDSIDE_CONFIG]) }
    suspend fun saveBedsideConfig(config: com.gluview.app.bedside.BedsideConfig) =
        dataStore.edit { it[KEY_BEDSIDE_CONFIG] = config.encode() }
    val notifLiveUpdate: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_NOTIF_LIVE_UPDATE] ?: false }
    suspend fun saveNotifLiveUpdate(enabled: Boolean) = dataStore.edit { it[KEY_NOTIF_LIVE_UPDATE] = enabled }

    // ── Health Connect (plano 17, Fase 3) ─────────────────────────────────────
    val healthConnectToggles: Flow<HealthConnectToggles> = dataStore.data.safeMap(HealthConnectToggles()) {
        HealthConnectToggles(
            writeGlucose = it[KEY_HC_WRITE_GLUCOSE] ?: false,
            readGlucose = it[KEY_HC_READ_GLUCOSE] ?: false,
            readExercise = it[KEY_HC_READ_EXERCISE] ?: false,
            readSleep = it[KEY_HC_READ_SLEEP] ?: false,
            readCycle = it[KEY_HC_READ_CYCLE] ?: false,
            writeNutrition = it[KEY_HC_WRITE_NUTRITION] ?: false,
            readNutrition = it[KEY_HC_READ_NUTRITION] ?: false,
            readActivity = it[KEY_HC_READ_ACTIVITY] ?: false
        )
    }
    suspend fun saveHealthConnectToggles(t: HealthConnectToggles) = dataStore.edit {
        it[KEY_HC_WRITE_GLUCOSE] = t.writeGlucose; it[KEY_HC_READ_GLUCOSE] = t.readGlucose
        it[KEY_HC_READ_EXERCISE] = t.readExercise; it[KEY_HC_READ_SLEEP] = t.readSleep
        it[KEY_HC_READ_CYCLE] = t.readCycle; it[KEY_HC_WRITE_NUTRITION] = t.writeNutrition
        it[KEY_HC_READ_NUTRITION] = t.readNutrition; it[KEY_HC_READ_ACTIVITY] = t.readActivity
    }
    val hcGlucoseWrittenUntil: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_HC_GLUCOSE_WRITTEN_UNTIL] ?: 0L }
    suspend fun saveHcGlucoseWrittenUntil(ms: Long) = dataStore.edit { it[KEY_HC_GLUCOSE_WRITTEN_UNTIL] = ms }
    val hcLateFromMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_HC_LATE_FROM_MS] ?: 0L }
    suspend fun saveHcLateFromMs(ms: Long) = dataStore.edit { it[KEY_HC_LATE_FROM_MS] = ms }
    val hcLastReadMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_HC_LAST_READ_MS] ?: 0L }
    suspend fun saveHcLastReadMs(ms: Long) = dataStore.edit { it[KEY_HC_LAST_READ_MS] = ms }
    val hcLastSyncMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_HC_LAST_SYNC_MS] ?: 0L }
    val hcLastError: Flow<String> = dataStore.data.safeMap("") { it[KEY_HC_LAST_ERROR] ?: "" }
    suspend fun saveHcSyncResult(ms: Long, error: String) = dataStore.edit {
        it[KEY_HC_LAST_SYNC_MS] = ms; it[KEY_HC_LAST_ERROR] = error
    }
    /** Quantos dias para trás gravar/ler na primeira vez (1, 7 ou 30). */
    val hcBackfillDays: Flow<Int> = dataStore.data.safeMap(7) { it[KEY_HC_BACKFILL_DAYS] ?: 7 }
    suspend fun saveHcBackfillDays(days: Int) = dataStore.edit { it[KEY_HC_BACKFILL_DAYS] = days.coerceIn(1, 30) }

    // ── Idioma ────────────────────────────────────────────────────────────────
    // L21: sem escolha salva, segue o aparelho — inglês se o celular estiver em inglês, senão português.
    val appLanguage: Flow<String> = dataStore.data.safeMap(deviceLanguage()) { it[KEY_APP_LANGUAGE] ?: deviceLanguage() }
    suspend fun saveAppLanguage(lang: String) = dataStore.edit { it[KEY_APP_LANGUAGE] = lang }

    // ── S13 — Alert toggles ───────────────────────────────────────────────────
    suspend fun isAlertEnabled(zone: GlucoseZone, type: AlertType): Boolean =
        dataStore.data.safeMap(defaultAlertEnabled(zone, type)) { it[alertKey(zone, type)] ?: defaultAlertEnabled(zone, type) }.first()

    suspend fun setAlertEnabled(zone: GlucoseZone, type: AlertType, enabled: Boolean) =
        dataStore.edit {
            it[alertKey(zone, type)] = enabled
            // A ciência vale para o alerta desligado de agora: religou, o próximo desligamento avisa de novo.
            if (enabled && zone == GlucoseZone.URGENT_LOW && type in AlarmHealth.PHONE_ALERT_TYPES) it.remove(KEY_URGENT_LOW_OFF_ACK)
        }

    /** O arquivo de ajustes estragou e a pessoa ainda não conferiu o que voltou; null = nada a conferir. Não vai no backup. */
    val settingsRecovery: Flow<SettingsRecovery?> = dataStore.data.safeMap(null) { p ->
        SettingsRecovery.entries.firstOrNull { it.name == p[SettingsCopy.RECOVERY] }
    }
    suspend fun clearSettingsRecovery() = dataStore.edit { it.remove(SettingsCopy.RECOVERY) }

    /** Mantém a cópia dos ajustes que [SettingsCopy] devolve se o arquivo estragar. Não termina. */
    suspend fun keepCopy(copy: SettingsCopy) = copy.follow(dataStore)

    /** A pessoa deu ciência, na Home, de que a urgente baixa está sem alerta. Não vai no backup. */
    val urgentLowOffAcknowledged: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_URGENT_LOW_OFF_ACK] ?: false }
    suspend fun acknowledgeUrgentLowOff() = dataStore.edit { it[KEY_URGENT_LOW_OFF_ACK] = true }

    // Flow para a tela de config — todos os toggles de uma vez
    val alertToggles: Flow<Map<Pair<GlucoseZone, AlertType>, Boolean>> =
        dataStore.data.safeMap(emptyMap()) { prefs ->
            val alertZones = listOf(
                GlucoseZone.URGENT_LOW, GlucoseZone.LOW, GlucoseZone.HIGH,
                GlucoseZone.URGENT_HIGH, GlucoseZone.STALE, GlucoseZone.QUICK_DROP
            )
            buildMap {
                for (zone in alertZones) {
                    for (type in AlertType.entries) {
                        put(zone to type, prefs[alertKey(zone, type)] ?: defaultAlertEnabled(zone, type))
                    }
                }
            }
        }

    // ── S14 — Preditivo + re-alarme ───────────────────────────────────────────
    val predictiveEnabled: Flow<Boolean> = dataStore.data.safeMap(true)  { it[KEY_PREDICTIVE_ENABLED] ?: true }
    val predictiveMinutes: Flow<Int>     = dataStore.data.safeMap(15)    { (it[KEY_PREDICTIVE_MINUTES] ?: 15).coerceIn(ALERT_MINUTES) }
    val reAlarmEnabled: Flow<Boolean>    = dataStore.data.safeMap(false) { it[KEY_REALARM_ENABLED] ?: false }
    val reAlarmInterval: Flow<Int>       = dataStore.data.safeMap(5)     { (it[KEY_REALARM_INTERVAL] ?: 5).coerceIn(ALERT_MINUTES) }
    /** Acabou a soneca e a glicemia segue fora da faixa: o alerta da faixa toca de novo. */
    val alertAfterSnooze: Flow<Boolean>  = dataStore.data.safeMap(true)  { it[KEY_ALERT_AFTER_SNOOZE] ?: true }
    suspend fun saveAlertAfterSnooze(enabled: Boolean) = dataStore.edit { it[KEY_ALERT_AFTER_SNOOZE] = enabled }
    /** O sinal caiu durante uma baixa: o alarme da baixa continua em vez de dar lugar ao "sem sinal". */
    val keepLowAlarmWithoutSignal: Flow<Boolean> = dataStore.data.safeMap(true) { it[KEY_KEEP_LOW_NO_SIGNAL] ?: true }
    suspend fun saveKeepLowAlarmWithoutSignal(enabled: Boolean) = dataStore.edit { it[KEY_KEEP_LOW_NO_SIGNAL] = enabled }

    // ── S15 — TTS + silêncio noturno ──────────────────────────────────────────
    val ttsEnabled: Flow<Boolean>         = dataStore.data.safeMap(false) { it[KEY_TTS_ENABLED] ?: false }
    val quietPeriodEnabled: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_QUIET_PERIOD_ENABLED] ?: false }
    val quietStartHour: Flow<Int>         = dataStore.data.safeMap(23)   { (it[KEY_QUIET_START_HOUR] ?: 23).coerceIn(0, 23) }
    val quietEndHour: Flow<Int>           = dataStore.data.safeMap(7)    { (it[KEY_QUIET_END_HOUR] ?: 7).coerceIn(0, 23) }

    // ── S16 — Alerta por ligação ──────────────────────────────────────────────
    val callAlertEnabled: Flow<Boolean>   = dataStore.data.safeMap(false) { it[KEY_CALL_ALERT_ENABLED] ?: false }
    val callAlertPhone: Flow<String>      = dataStore.data.safeMap("") { it[KEY_CALL_ALERT_PHONE] ?: "" }
    val callAlertDelay: Flow<Int>         = dataStore.data.safeMap(5)    { (it[KEY_CALL_ALERT_DELAY] ?: 5).coerceIn(ALERT_MINUTES) }

    // ── S17 — SMS emergência ──────────────────────────────────────────────────
    val smsAlertEnabled: Flow<Boolean>    = dataStore.data.safeMap(false) { it[KEY_SMS_ALERT_ENABLED] ?: false }
    val smsContact: Flow<String>          = dataStore.data.safeMap("") { it[KEY_SMS_CONTACT] ?: "" }
    val smsMessage: Flow<String>          = dataStore.data.safeMap("") { it[KEY_SMS_MESSAGE] ?: "" }

    // ── S29 — Retenção de dados ───────────────────────────────────────────────
    // Default 100 (não 30): é o que sempre foi aplicado de fato (GluSyncService tinha o valor
    // hardcoded) enquanto essa preferência não era lida em lugar nenhum — subir o default evita
    // que instalações existentes "herdem" uma redução de 100→30 e caiam no período de
    // arrependimento assim que a feature for pro ar.
    val dataRetentionDays: Flow<Int> = dataStore.data.safeMap(100) { it[KEY_DATA_RETENTION_DAYS] ?: 100 }
    val pendingRetentionDays: Flow<Int> = dataStore.data.safeMap(0) { it[KEY_PENDING_RETENTION_DAYS] ?: 0 }
    val pendingRetentionChangeAtMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_PENDING_RETENTION_AT_MS] ?: 0L }
    /** Hora da última limpeza do histórico: um salto de dias desde ela é o relógio do celular errado. */
    val lastCleanupMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_LAST_CLEANUP_MS] ?: 0L }
    suspend fun saveLastCleanupMs(ms: Long) = dataStore.edit { it[KEY_LAST_CLEANUP_MS] = ms }

    // ── S35 — Onboarding ─────────────────────────────────────────────────────
    val onboardingDone: Flow<Boolean>     = dataStore.data.safeMap(false) { it[KEY_ONBOARDING_DONE] ?: false }

    // ── F7 — Termos de uso ────────────────────────────────────────────────────
    /** Versão dos termos já aceita pelo usuário (0 = nunca aceitou). */
    val termsAcceptedVersion: Flow<Int>   = dataStore.data.safeMap(0) { it[KEY_TERMS_VERSION]        ?: 0 }
    val termsAcceptedAt: Flow<Long>       = dataStore.data.safeMap(0L) { it[KEY_TERMS_ACCEPTED_AT]    ?: 0L }
    val termsAcceptedEmail: Flow<String>  = dataStore.data.safeMap("") { it[KEY_TERMS_ACCEPTED_EMAIL] ?: "" }
    val termsRecordedVersion: Flow<Int>   = dataStore.data.safeMap(0) { it[KEY_TERMS_RECORDED_VERSION] ?: 0 }
    suspend fun saveTermsRecordedVersion(version: Int) = dataStore.edit { it[KEY_TERMS_RECORDED_VERSION] = version }

    // ── Gráficos ──────────────────────────────────────────────────────────────
    val homeGraphHours:   Flow<Int> = dataStore.data.safeMap(3) { it[KEY_HOME_GRAPH_HOURS]   ?: 3 }
    /** Período da tela Gráfico (3/6/12/24 h) — lembrado ao sair e voltar do app. */
    val chartRangeHours:  Flow<Int> = dataStore.data.safeMap(3) { it[KEY_CHART_RANGE_HOURS]  ?: 3 }
    val widgetGraphHours: Flow<Int> = dataStore.data.safeMap(3) { it[KEY_WIDGET_GRAPH_HOURS] ?: 3 }
    val notifGraphHours:  Flow<Int> = dataStore.data.safeMap(3) { it[KEY_NOTIF_GRAPH_HOURS]  ?: 3 }

    // ── Diagnóstico ───────────────────────────────────────────────────────────
    val logsEnabled: Flow<Boolean>        = dataStore.data.safeMap(false) { it[KEY_LOGS_ENABLED] ?: false }

    // ── T85 — Passkeys (beta) ─────────────────────────────────────────────────
    val passkeysEnabled: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_PASSKEYS_ENABLED] ?: false }
    val apiKeysEnabled: Flow<Boolean>  = dataStore.data.safeMap(false) { it[KEY_API_KEYS_ENABLED]  ?: false }

    // ── Background ────────────────────────────────────────────────────────────
    val batteryOptAsked: Flow<Boolean>    = dataStore.data.safeMap(false) { it[KEY_BATTERY_OPT_ASKED] ?: false }

    // ── F6 — Acompanhamento: ids de convite já notificados localmente ──────────
    val notifiedInvitesReceived: Flow<Set<String>> = dataStore.data.safeMap(emptySet()) {
        (it[KEY_NOTIFIED_INVITES_RECEIVED] ?: "").split(',').filter(String::isNotBlank).toSet()
    }
    val notifiedInvitesAccepted: Flow<Set<String>> = dataStore.data.safeMap(emptySet()) {
        (it[KEY_NOTIFIED_INVITES_ACCEPTED] ?: "").split(',').filter(String::isNotBlank).toSet()
    }

    // ── Modo Seguidor ─────────────────────────────────────────────────────────
    val myRoles: Flow<Set<String>> = dataStore.data.safeMap(emptySet()) {
        (it[KEY_MY_ROLES] ?: "").split(',').filter(String::isNotBlank).toSet()
    }
    /** true só quando a conta tem papel de seguidor e NÃO tem papel de paciente. */
    val isFollowerOnly: Flow<Boolean> = myRoles.map { it.isNotEmpty() && "patient" !in it }
    val activeFollowedPatientId: Flow<String>   = dataStore.data.safeMap("") { it[KEY_ACTIVE_FOLLOWED_PATIENT_ID]   ?: "" }
    val activeFollowedPatientName: Flow<String> = dataStore.data.safeMap("") { it[KEY_ACTIVE_FOLLOWED_PATIENT_NAME] ?: "" }
    /** Id e nome lidos juntos, e só quando mudam (o DataStore reemite tudo a cada ajuste salvo). Null = ninguém. */
    val activeFollowedPatient: Flow<FollowedPatient?> = dataStore.data.safeMap<FollowedPatient?>(null) { p ->
        p[KEY_ACTIVE_FOLLOWED_PATIENT_ID]?.takeIf { it.isNotBlank() }
            ?.let { FollowedPatient(it, p[KEY_ACTIVE_FOLLOWED_PATIENT_NAME] ?: "") }
    }.distinctUntilChanged()
    /** A última leitura guardada do paciente acompanhado AGORA (a de outro paciente nunca sai daqui). */
    val followedLastReading: Flow<FollowedReading?> = dataStore.data.safeMap<FollowedReading?>(null) { p ->
        p[KEY_FOLLOWED_LAST_READING]?.let { FollowedReading.fromJson(it) }
            ?.takeIf { it.patientId == p[KEY_ACTIVE_FOLLOWED_PATIENT_ID] }
    }
    /** Guarda só se ela for de quem ainda está sendo acompanhado. */
    suspend fun saveFollowedLastReading(r: FollowedReading) = dataStore.edit {
        if (it[KEY_ACTIVE_FOLLOWED_PATIENT_ID] == r.patientId) it[KEY_FOLLOWED_LAST_READING] = r.toJson()
    }

    // ── Fase 3 — Fonte de dados + saúde do sensor ──────────────────────────────
    val dataSource: Flow<String>          = dataStore.data.safeMap("GLUSYNC") { it[KEY_DATA_SOURCE] ?: "GLUSYNC" }
    val sensorWarnEnabled: Flow<Boolean>  = dataStore.data.safeMap(true)  { it[KEY_SENSOR_WARN_ENABLED] ?: true }
    // Vida nominal do Sibionics ~14 dias; aviso informativo, NUNCA corta leitura
    val sensorAgingDays: Flow<Int>        = dataStore.data.safeMap(14)    { it[KEY_SENSOR_AGING_DAYS] ?: 14 }
    /** Relógio Wear OS avisa sozinho (beta, vem desligado): sem leitura; baixa e alta com o celular longe. */
    val wearOwnNoSignal: Flow<Boolean>    = dataStore.data.safeMap(false) { it[KEY_WEAR_OWN_NO_SIGNAL] ?: false }
    val wearOwnLowHigh: Flow<Boolean>     = dataStore.data.safeMap(false) { it[KEY_WEAR_OWN_LOW_HIGH] ?: false }
    suspend fun saveWearOwnNoSignal(on: Boolean) = dataStore.edit { it[KEY_WEAR_OWN_NO_SIGNAL] = on }
    suspend fun saveWearOwnLowHigh(on: Boolean) = dataStore.edit { it[KEY_WEAR_OWN_LOW_HIGH] = on }
    /** Avisar 24 h e 2 h antes do prazo do fabricante, e no prazo. */
    val sensorEndReminder: Flow<Boolean>  = dataStore.data.safeMap(true)  { it[KEY_SENSOR_END_REMINDER] ?: true }
    suspend fun saveSensorEndReminder(enabled: Boolean) = dataStore.edit { it[KEY_SENSOR_END_REMINDER] = enabled }
    /** O que já foi avisado para o sensor atual ([com.gluview.app.data.sensor.SensorEndRecord]). */
    val sensorEndState: Flow<String>      = dataStore.data.safeMap("")    { it[KEY_SENSOR_END_STATE] ?: "" }
    suspend fun saveSensorEndState(value: String) = dataStore.edit { it[KEY_SENSOR_END_STATE] = value }
    val sensorNoSignalMin: Flow<Int>      = dataStore.data.safeMap(20)    { it[KEY_SENSOR_NOSIGNAL_MIN] ?: 20 }
    val sibionicsMac: Flow<String>          = dataStore.data.safeMap("") { it[KEY_SIBIONICS_MAC]         ?: "" }
    val sibionicsSerial: Flow<String>       = dataStore.data.safeMap("") { it[KEY_SIBIONICS_SERIAL]      ?: "" }
    val sibionicsCustomerId: Flow<String>   = dataStore.data.safeMap("") { it[KEY_SIBIONICS_CUSTOMER_ID] ?: "" }
    /** Fator de calibração (mmol_exibida = mmol_algoritmo × fator). 1.0 = valor de fábrica. */
    val sibionicsCalFactor: Flow<Double>    = dataStore.data.safeMap(1.0) { it[KEY_SIBIONICS_CAL_FACTOR]  ?: 1.0 }
    val sibionicsAlgoCtx: Flow<String>      = dataStore.data.safeMap("") { it[KEY_SIBIONICS_ALGO_CTX]     ?: "" }
    val sibionicsAlgoIdx: Flow<Int>         = dataStore.data.safeMap(-1) { it[KEY_SIBIONICS_ALGO_IDX]     ?: -1 }
    val sibionicsAlgoCode: Flow<String>     = dataStore.data.safeMap("") { it[KEY_SIBIONICS_ALGO_CODE]    ?: "" }
    val sibionicsSensorStartMs: Flow<Long>  = dataStore.data.safeMap(0L) { it[KEY_SIBIONICS_SENSOR_START] ?: 0L }
    val ecoTransmitter: Flow<String>        = dataStore.data.safeMap("") { it[KEY_ECO_TRANSMITTER] ?: "" }
    val ecoMac: Flow<String>                = dataStore.data.safeMap("") { it[KEY_ECO_MAC] ?: "" }
    val ecoSensorCode: Flow<String>         = dataStore.data.safeMap("") { it[KEY_ECO_SENSOR_CODE] ?: "" }
    /** Sensor novo que ainda falta iniciar; null = só ler. */
    val ecoStart: Flow<EcoStartRequest?>    = dataStore.data.safeMap(null) { p ->
        p[KEY_ECO_START_ASKED]?.let { EcoStartRequest(it, p[KEY_ECO_START_CONFIRMED] ?: it, p[KEY_ECO_END_ALLOWED], p[KEY_ECO_ENDED_OLD] ?: false) }
    }
    val sibionicsBleName: Flow<String>      = dataStore.data.safeMap("") { it[KEY_SIBIONICS_BLE_NAME]     ?: "" }
    val sibionicsReuseTransmitter: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_SIBIONICS_REUSE_TRANSMITTER] ?: false }
    val sibionicsGs3AccountId: Flow<String> = dataStore.data.safeMap("") { it[KEY_SIBIONICS_GS3_ACCOUNT_ID] ?: "" }
    // FreeStyle Libre 2 Plus
    val libre2Mac: Flow<String>             = dataStore.data.safeMap("") { it[KEY_LIBRE2_MAC]          ?: "" }
    val libre2Serial: Flow<String>          = dataStore.data.safeMap("") { it[KEY_LIBRE2_SERIAL]       ?: "" }
    val libre2Uid: Flow<String>             = dataStore.data.safeMap("") { it[KEY_LIBRE2_UID]          ?: "" }
    val libre2PatchInfo: Flow<String>       = dataStore.data.safeMap("") { it[KEY_LIBRE2_PATCH_INFO]   ?: "" }
    val libre2SessionKey: Flow<String>      = dataStore.data.safeMap("") { it[KEY_LIBRE2_SESSION_KEY]  ?: "" }
    val libre2StreamingValid: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_LIBRE2_STREAMING_VALID] ?: false }
    val libre2UnlockCount: Flow<Int>        = dataStore.data.safeMap(0)  { it[KEY_LIBRE2_UNLOCK_COUNT] ?: 0 }
    val libre2Calibration: Flow<String>     = dataStore.data.safeMap("") { it[KEY_LIBRE2_CALIBRATION]  ?: "" }
    val libre2Fram: Flow<String>            = dataStore.data.safeMap("") { it[KEY_LIBRE2_FRAM]         ?: "" }
    val libre2SensorStartMs: Flow<Long>     = dataStore.data.safeMap(0L) { it[KEY_LIBRE2_SENSOR_START] ?: 0L }
    /** Hora em que a FRAM salva foi lida do sensor (Gen2); 0 = desconhecida (sessão de antes desta chave). */
    val libre2FramTimeMs: Flow<Long>        = dataStore.data.safeMap(0L) { it[KEY_LIBRE2_FRAM_TIME]    ?: 0L }
    val libre2Gen: Flow<Int>                = dataStore.data.safeMap(2)   { it[KEY_LIBRE2_GEN]         ?: 2 }
    val dexcomUploadEnabled: Flow<Boolean>  = dataStore.data.safeMap(false) { it[KEY_DEXCOM_UP_ENABLED] ?: false }
    val dexcomUploadUsername: Flow<String>  = dataStore.data.safeMap("") { it[KEY_DEXCOM_UP_USER] ?: "" }
    val dexcomUploadReceiverSerial: Flow<String> = dataStore.data.safeMap("") { it[KEY_DEXCOM_UP_SERIAL] ?: "" }
    /** false = fora dos EUA (shareous1), o caso do Brasil. */
    val dexcomUploadUs: Flow<Boolean>       = dataStore.data.safeMap(false) { it[KEY_DEXCOM_UP_US] ?: false }
    val dexcomUploadStatus: Flow<Triple<Long, String, Boolean>> = dataStore.data.safeMap(Triple(0L, "", false)) {
        Triple(it[KEY_DEXCOM_UP_STATUS_MS] ?: 0L, it[KEY_DEXCOM_UP_STATUS_TXT] ?: "", it[KEY_DEXCOM_UP_STATUS_OK] ?: false)
    }

    /** Senha do Dexcom Share — só no armazenamento cifrado (Keystore), nunca no DataStore. */
    suspend fun dexcomUploadPassword(): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        securePrefs.getString(SECURE_KEY_DEXCOM_UP_PASSWORD, "") ?: ""
    }

    suspend fun saveDexcomUpload(enabled: Boolean, username: String, password: String?, receiverSerial: String, us: Boolean) {
        dataStore.edit {
            it[KEY_DEXCOM_UP_ENABLED] = enabled
            it[KEY_DEXCOM_UP_USER] = username.trim()
            it[KEY_DEXCOM_UP_SERIAL] = receiverSerial.trim().uppercase()
            it[KEY_DEXCOM_UP_US] = us
        }
        if (password != null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            securePrefs.edit().putString(SECURE_KEY_DEXCOM_UP_PASSWORD, password).apply()
        }
    }

    suspend fun saveDexcomUploadStatus(atMs: Long, text: String, ok: Boolean) = dataStore.edit {
        it[KEY_DEXCOM_UP_STATUS_MS] = atMs
        it[KEY_DEXCOM_UP_STATUS_TXT] = text
        it[KEY_DEXCOM_UP_STATUS_OK] = ok
    }

    // ── Plano 27, bloco E — Nightscout próprio ──
    val ownNsSettings: Flow<com.gluview.app.data.ownnightscout.OwnNsSettings> =
        dataStore.data.safeMap(com.gluview.app.data.ownnightscout.OwnNsSettings()) {
            com.gluview.app.data.ownnightscout.OwnNsSettings(
                enabled = it[KEY_OWN_NS_ENABLED] ?: false,
                url = it[KEY_OWN_NS_URL] ?: "",
                auth = com.gluview.app.data.ownnightscout.OwnNsAuth.of(it[KEY_OWN_NS_AUTH]),
                sendGlucose = it[KEY_OWN_NS_SEND_GLUCOSE] ?: true,
                sendDiary = it[KEY_OWN_NS_SEND_DIARY] ?: true
            )
        }
    val ownNsStatus: Flow<com.gluview.app.data.ownnightscout.OwnNsStatus> =
        dataStore.data.safeMap(com.gluview.app.data.ownnightscout.OwnNsStatus()) {
            com.gluview.app.data.ownnightscout.OwnNsStatus(
                it[KEY_OWN_NS_LAST_OK_MS] ?: 0L, it[KEY_OWN_NS_LAST_ERROR] ?: "", it[KEY_OWN_NS_LAST_ERROR_MS] ?: 0L)
        }
    /** Cursor da glicemia e o servidor a que ele pertence (outro endereço = começa de novo). */
    val ownNsCursor: Flow<Pair<String, Long>> = dataStore.data.safeMap("" to 0L) {
        (it[KEY_OWN_NS_CURSOR_URL] ?: "") to (it[KEY_OWN_NS_CURSOR_MS] ?: 0L)
    }
    /** Tudo o que o sensor entregou até esta hora já foi ao Nightscout próprio. */
    val ownNsHandledUpToMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_OWN_NS_HANDLED_MS] ?: 0L }
    /** Servidor a que a tabela own_ns_treatment pertence. */
    val ownNsDiaryUrl: Flow<String> = dataStore.data.safeMap("") { it[KEY_OWN_NS_DIARY_URL] ?: "" }

    /** API_SECRET ou token — só no armazenamento cifrado (Keystore), nunca no DataStore. */
    suspend fun ownNsCredential(): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        securePrefs.getString(SECURE_KEY_OWN_NS_CREDENTIAL, "") ?: ""
    }

    /** [credential] null = mantém a guardada. */
    suspend fun saveOwnNs(settings: com.gluview.app.data.ownnightscout.OwnNsSettings, credential: String?) {
        dataStore.edit {
            it[KEY_OWN_NS_ENABLED] = settings.enabled
            it[KEY_OWN_NS_URL] = settings.url
            it[KEY_OWN_NS_AUTH] = settings.auth.key
            it[KEY_OWN_NS_SEND_GLUCOSE] = settings.sendGlucose
            it[KEY_OWN_NS_SEND_DIARY] = settings.sendDiary
        }
        if (credential != null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            securePrefs.edit().putString(SECURE_KEY_OWN_NS_CREDENTIAL, credential.trim()).apply()
        }
    }

    suspend fun saveOwnNsCursor(url: String, ms: Long) = dataStore.edit {
        it[KEY_OWN_NS_CURSOR_URL] = url
        it[KEY_OWN_NS_CURSOR_MS] = ms
    }

    suspend fun saveOwnNsHandledUpToMs(ms: Long) = dataStore.edit { it[KEY_OWN_NS_HANDLED_MS] = ms }

    suspend fun saveOwnNsDiaryUrl(url: String) = dataStore.edit { it[KEY_OWN_NS_DIARY_URL] = url }

    /** [error] vazio = deu certo agora; senão um código de [com.gluview.app.data.ownnightscout.OwnNsError]. */
    suspend fun saveOwnNsResult(atMs: Long, error: String) = dataStore.edit {
        if (error.isEmpty()) {
            it[KEY_OWN_NS_LAST_OK_MS] = atMs
            it[KEY_OWN_NS_LAST_ERROR] = ""
        } else {
            it[KEY_OWN_NS_LAST_ERROR] = error
            it[KEY_OWN_NS_LAST_ERROR_MS] = atMs
        }
    }
    val libre2BlueStartSec: Flow<Long>      = dataStore.data.safeMap(0L)  { it[KEY_LIBRE2_BLUE_START]  ?: 0L }
    val libre2EuBluetoothOn: Flow<Int>      = dataStore.data.safeMap(0)   { it[KEY_LIBRE2_EU_BLUETOOTH_ON] ?: 0 }
    val libre2EuFinished: Flow<Boolean>     = dataStore.data.safeMap(false) { it[KEY_LIBRE2_EU_FINISHED] ?: false }
    val libre2EuFramTimeSec: Flow<Long>     = dataStore.data.safeMap(0L)  { it[KEY_LIBRE2_EU_FRAM_TIME] ?: 0L }
    /** Libre 2 europeu: calibração do Juggluco ligada ("Active"); desligada por padrão. */
    val libre2EuCalActive: Flow<Boolean>    = dataStore.data.safeMap(false) { it[KEY_LIBRE2_EU_CAL_ACTIVE] ?: false }
    /** "Change slope" do Juggluco (ligado por padrão): desligado, a calibração só soma ou subtrai. */
    val libre2EuCalSlope: Flow<Boolean>     = dataStore.data.safeMap(true) { it[KEY_LIBRE2_EU_CAL_SLOPE] ?: true }
    /** Pontas de dedo do Diário (uuid) fora da calibração ("Exclude" do Juggluco). */
    val libre2EuCalExcluded: Flow<Set<String>> = dataStore.data.safeMap(emptySet()) { prefs ->
        prefs[KEY_LIBRE2_EU_CAL_EXCLUDED].orEmpty().split(',').filter { it.isNotBlank() }.toSet()
    }

    // F6.1 — FreeStyle Libre 3 / Lingo
    val libre3Serial: Flow<String>             = dataStore.data.safeMap("") { it[KEY_LIBRE3_SERIAL]          ?: "" }
    val libre3PatchInfo: Flow<String>          = dataStore.data.safeMap("") { it[KEY_LIBRE3_PATCH_INFO]      ?: "" }
    val libre3SavedAuth: Flow<String>          = dataStore.data.safeMap("") { it[KEY_LIBRE3_SAVED_AUTH]      ?: "" }
    val libre3SensorStartMs: Flow<Long>        = dataStore.data.safeMap(0L) { it[KEY_LIBRE3_SENSOR_START]    ?: 0L }
    val libre3BleAddress: Flow<String>         = dataStore.data.safeMap("") { it[KEY_LIBRE3_BLE_ADDRESS]     ?: "" }
    val libre3Pin: Flow<String>                = dataStore.data.safeMap("") { it[KEY_LIBRE3_PIN]             ?: "" }
    val libre3LingoVersion: Flow<Int>          = dataStore.data.safeMap(0)  { it[KEY_LIBRE3_LINGO_VERSION]   ?: 0 }
    val libre3Mac: Flow<String>                = dataStore.data.safeMap("") { it[KEY_LIBRE3_MAC]             ?: "" }
    val libre3StreamingValid: Flow<Boolean>    = dataStore.data.safeMap(false) { it[KEY_LIBRE3_STREAMING_VALID] ?: false }
    val libre3WarmupMin: Flow<Int>             = dataStore.data.safeMap(60) { it[KEY_LIBRE3_WARMUP_MIN] ?: 60 }
    val libre3WearMin: Flow<Int>               = dataStore.data.safeMap(0)  { it[KEY_LIBRE3_WEAR_MIN] ?: 0 }
    val libre3LastLifeCount: Flow<Int>         = dataStore.data.safeMap(0) { it[KEY_LIBRE3_LAST_LIFECOUNT] ?: 0 }
    val libre3LastHistoric: Flow<Int>          = dataStore.data.safeMap(0) { it[KEY_LIBRE3_LAST_HISTORIC] ?: 0 }
    val libre3LastEvent: Flow<Int>             = dataStore.data.safeMap(0)  { it[KEY_LIBRE3_LAST_EVENT] ?: 0 }
    val libre3AccountId: Flow<Long>            = dataStore.data.safeMap(0L) { it[KEY_LIBRE3_ACCOUNT_ID] ?: 0L }

    // F6.4 — leitores bridge Libre
    val libreBridgeMac: Flow<String>        = dataStore.data.safeMap("") { it[KEY_LIBRE_BRIDGE_MAC]  ?: "" }
    val libreBridgeKind: Flow<String>       = dataStore.data.safeMap("") { it[KEY_LIBRE_BRIDGE_KIND] ?: "" }

    /** F6.4 — leitor achado pela busca automática (MAC + tipo MIAOMIAO|BUBBLE|ATOM). */
    suspend fun saveLibreBridge(mac: String, kind: String) = dataStore.edit {
        it[KEY_LIBRE_BRIDGE_MAC] = mac
        it[KEY_LIBRE_BRIDGE_KIND] = kind
    }

    val accuChekMac: Flow<String>          = dataStore.data.safeMap("") { it[KEY_ACCUCHEK_MAC]           ?: "" }
    val accuChekSerial: Flow<String>       = dataStore.data.safeMap("") { it[KEY_ACCUCHEK_SERIAL]        ?: "" }
    val accuChekPin: Flow<String>          = dataStore.data.safeMap("") { it[KEY_ACCUCHEK_PIN]           ?: "" }
    /** -1 = nenhuma leitura salva ainda (pede todo o histórico guardado no sensor). */
    val accuChekLastMinute: Flow<Int>      = dataStore.data.safeMap(-1) { it[KEY_ACCUCHEK_LAST_MINUTE]   ?: -1 }
    val accuChekStartMs: Flow<Long>        = dataStore.data.safeMap(0L) { it[KEY_ACCUCHEK_START_MS]      ?: 0L }

    val medLevensohnSerial: Flow<String>     = dataStore.data.safeMap("") { it[KEY_MEDLEVENSOHN_SERIAL]      ?: "" }
    val medLevensohnMac: Flow<String>        = dataStore.data.safeMap("") { it[KEY_MEDLEVENSOHN_MAC]         ?: "" }
    val medLevensohnMasterKey: Flow<String>  = dataStore.data.safeMap("") { it[KEY_MEDLEVENSOHN_MASTER_KEY]  ?: "" }
    val medLevensohnStartSec: Flow<Long>     = dataStore.data.safeMap(0L) { it[KEY_MEDLEVENSOHN_START_SEC]   ?: 0L }
    val medLevensohnClockOffsetSec: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_MEDLEVENSOHN_CLOCK_OFFSET] ?: 0L }
    val medLevensohnLastId: Flow<Int>        = dataStore.data.safeMap(-1) { it[KEY_MEDLEVENSOHN_LAST_ID]     ?: -1 }
    val medLevensohnHasTime: Flow<Boolean>   = dataStore.data.safeMap(false) { it[KEY_MEDLEVENSOHN_HAS_TIME] ?: false }

    val dexcomG6TransmitterId: Flow<String> = dataStore.data.safeMap("") { it[KEY_DEXCOM_G6_TRANSMITTER_ID] ?: "" }
    val dexcomG6Mac: Flow<String>           = dataStore.data.safeMap("") { it[KEY_DEXCOM_G6_MAC]            ?: "" }
    /** Instante (ms) do "segundo zero" do transmissor (DexTimeKeeper do xDrip); 0 = ainda não perguntou a hora. */
    val dexcomG6TxStartMs: Flow<Long>       = dataStore.data.safeMap(0L) { it[KEY_DEXCOM_G6_TX_START] ?: 0L }
    /** Hora da última leitura do G6 gravada (para decidir o backfill). */
    val dexcomG6LastReadingMs: Flow<Long>   = dataStore.data.safeMap(0L) { it[KEY_DEXCOM_G6_LAST_READING] ?: 0L }
    val dexcomG7Code: Flow<String>          = dataStore.data.safeMap("") { it[KEY_DEXCOM_G7_CODE]           ?: "" }
    val dexcomG7Mac: Flow<String>           = dataStore.data.safeMap("") { it[KEY_DEXCOM_G7_MAC]            ?: "" }
    val dexcomG7Key: Flow<String>           = dataStore.data.safeMap("") { it[KEY_DEXCOM_G7_KEY]            ?: "" }
    /** Endereços dos G7 que saíram de uso: o celular continua pareado com eles por um tempo. */
    val dexcomG7RetiredMacs: Flow<Set<String>> = dataStore.data.safeMap(emptySet()) { it.retiredG7s().toSet() }
    /** Duração informada pelo sensor (`G7Lifetime`); "" = ainda não respondeu. */
    val dexcomG7Lifetime: Flow<String>      = dataStore.data.safeMap("") { it[KEY_DEXCOM_G7_LIFETIME]       ?: "" }
    private fun Preferences.retiredG7s() = this[KEY_DEXCOM_G7_OLD_MAC].orEmpty().split(',').filter { it.isNotBlank() }
    private fun MutablePreferences.retireG7() {
        this[KEY_DEXCOM_G7_MAC]?.takeIf { it.isNotBlank() }?.let { mac ->
            this[KEY_DEXCOM_G7_OLD_MAC] = (retiredG7s() - mac + mac).takeLast(10).joinToString(",")
        }
        remove(KEY_DEXCOM_G7_MAC); remove(KEY_DEXCOM_G7_KEY); remove(KEY_DEXCOM_G7_LIFETIME)
    }
    /**
     * Código digitado no assistente: vale para um sensor novo, mesmo que seja igual ao anterior. O endereço de antes vai
     * para os que saíram de uso, que só são tentados por último.
     */
    suspend fun saveDexcomG7Code(code: String) = dataStore.edit { it.retireG7(); it[KEY_DEXCOM_G7_CODE] = code }
    /** O sensor de endereço [mac] aceitou o código: é o que está em uso. */
    suspend fun saveDexcomG7Mac(mac: String) = dataStore.edit {
        it[KEY_DEXCOM_G7_MAC] = mac
        it[KEY_DEXCOM_G7_OLD_MAC] = (it.retiredG7s() - mac).joinToString(",")
    }
    suspend fun saveDexcomG7Lifetime(raw: String) = dataStore.edit { it[KEY_DEXCOM_G7_LIFETIME] = raw }
    suspend fun clearDexcomG7Sensor() = dataStore.edit { it.retireG7(); it.remove(KEY_DEXCOM_G7_CODE) }

    /** Desde quando falta histórico do Dexcom de endereço [mac]; 0 = nada falta. */
    suspend fun dexcomGapFrom(mac: String): Long =
        dataStore.data.safeMap("") { it[KEY_DEXCOM_GAP] ?: "" }.first().substringAfter("$mac|", "").toLongOrNull() ?: 0L
    suspend fun saveDexcomGap(mac: String, fromMs: Long) = dataStore.edit {
        if (fromMs > 0L) it[KEY_DEXCOM_GAP] = "$mac|$fromMs" else it.remove(KEY_DEXCOM_GAP)
    }
    suspend fun saveDexcomG7Key(hex: String) = dataStore.edit { if (hex.isBlank()) it.remove(KEY_DEXCOM_G7_KEY) else it[KEY_DEXCOM_G7_KEY] = hex }
    // F8 — Mi Band: MAC e auth key (hex de 32 chars) para o envio do visor via BLE Huami
    val miBandMac: Flow<String>             = dataStore.data.safeMap("") { it[KEY_MIBAND_MAC]      ?: "" }
    val miBandAuthKey: Flow<String>         = secret(SECRET_MIBAND)
    val miBandModel: Flow<String>           = dataStore.data.safeMap("mi_band_6") { it[KEY_MIBAND_MODEL] ?: "mi_band_6" }
    /** O visor desenhado que está na pulseira ([com.gluview.app.watchface.miband.MiBandDrawnFace]); vazio = o visor padrão. */
    val miBandDrawnFace: Flow<String>       = dataStore.data.safeMap("") { it[KEY_MIBAND_DRAWN_FACE] ?: "" }
    val xiaomiBandMac: Flow<String>         = dataStore.data.safeMap("") { it[KEY_XIAOMI_MAC] ?: "" }
    val xiaomiBandKey: Flow<String>         = secret(SECRET_XIAOMI)
    val xiaomiAlertsEnabled: Flow<Boolean>  = dataStore.data.safeMap(false) { it[KEY_XIAOMI_ALERTS] ?: false }
    val wearableSnoozeMinutes: Flow<Int>    = dataStore.data.safeMap(30) { it[KEY_WEARABLE_SNOOZE_MIN] ?: 30 }
    val xiaomiBandFace: Flow<Boolean>       = dataStore.data.safeMap(false) { it[KEY_XIAOMI_FACE] ?: false }
    val xiaomiBandModel: Flow<String>       = dataStore.data.safeMap("mb8") { it[KEY_XIAOMI_MODEL] ?: "mb8" }
    val xiaomiFaceActiveId: Flow<String>    = dataStore.data.safeMap("") { it[KEY_XIAOMI_FACE_ACTIVE_ID] ?: "" }
    /** Texto salvo dos ajustes de alerta do tipo de aparelho [family]; null = nunca configurado. */
    fun wearableAlerts(family: String): Flow<String?> = dataStore.data.safeMap(null) { it[keyWearableAlerts(family)] }
    val miBandAutoSend: Flow<Boolean>       = dataStore.data.safeMap(false) { it[KEY_MIBAND_AUTO_SEND] ?: false }
    // Agendamento: dia = intervalo curto (padrão 5 min); noite = intervalo mais espaçado
    // (padrão 30 min, das 22h às 7h) — configurável pelo usuário na tela do Mi Band.
    val miBandDayIntervalMin: Flow<Int>     = dataStore.data.safeMap(5)    { it[KEY_MIBAND_DAY_INTERVAL_MIN]   ?: 5 }
    val miBandNightIntervalMin: Flow<Int>   = dataStore.data.safeMap(30)   { it[KEY_MIBAND_NIGHT_INTERVAL_MIN] ?: 30 }
    // Minutos desde 00:00 — default 22:00 (1320) até 07:00 (420)
    val miBandNightStartMin: Flow<Int>      = dataStore.data.safeMap(1320) { it[KEY_MIBAND_NIGHT_START_MIN]    ?: 1320 }
    val miBandNightEndMin: Flow<Int>        = dataStore.data.safeMap(420)  { it[KEY_MIBAND_NIGHT_END_MIN]      ?: 420 }
    // Ignora o intervalo dia/noite acima e reenvia o visor a cada leitura nova (~1/min).
    val miBandUpdateEveryReading: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_MIBAND_UPDATE_EVERY_READING] ?: false }
    val wsLastUploadedMs: Flow<Long>        = dataStore.data.safeMap(0L) { it[KEY_WS_LAST_UPLOADED_MS] ?: 0L }
    val historyBackfillDoneEmails: Flow<Set<String>> = dataStore.data.safeMap(emptySet()) {
        (it[KEY_HISTORY_BACKFILL_DONE_EMAILS] ?: "").split(',').filter(String::isNotBlank).toSet()
    }
    /** Desde quando a nuvem desta conta está suspensa (0 = não esteve desde o último envio do histórico). */
    val cloudStoppedAtMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_CLOUD_STOPPED_AT] ?: 0L }
    /** Envio do histórico pela metade: até que data as leituras já subiram, e de quem. */
    val historyBackfillProgress: Flow<Pair<String, Long>> = dataStore.data.safeMap("" to 0L) {
        (it[KEY_HISTORY_BACKFILL_EMAIL] ?: "") to (it[KEY_HISTORY_BACKFILL_UNTIL] ?: 0L)
    }
    /** Leituras gravadas antes disto já foram conferidas pela fila de envio, mesmo as que chegaram atrasadas (0 = nunca). */
    val wsLateFromMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_WS_LATE_FROM_MS] ?: 0L }
    suspend fun saveWsLateFromMs(ms: Long) = dataStore.edit { it[KEY_WS_LATE_FROM_MS] = ms }
    /** Permite enviar leituras ao GluSync usando dados móveis (default: permite). */
    val uploadOverMobileData: Flow<Boolean> = dataStore.data.safeMap(true) { it[KEY_UPLOAD_OVER_MOBILE_DATA] ?: true }
    /** Intervalo (min) de reenvio em lote enquanto em dados móveis. */
    val uploadMobileIntervalMin: Flow<Int>  = dataStore.data.safeMap(15)   { it[KEY_UPLOAD_MOBILE_INTERVAL_MIN] ?: 15 }

    // ── Android Auto — gráfico ────────────────────────────────────────────────
    val autoShowGraph:  Flow<Boolean> = dataStore.data.safeMap(false)   { it[KEY_AUTO_SHOW_GRAPH]  ?: false }
    val autoGraphHours: Flow<Int>     = dataStore.data.safeMap(3)       { it[KEY_AUTO_GRAPH_HOURS] ?: 3 }
    val autoGraphTheme: Flow<String>  = dataStore.data.safeMap("AUTO")  { it[KEY_AUTO_GRAPH_THEME] ?: "AUTO" }

    // ── IFTTT Webhooks ────────────────────────────────────────────────────────
    val iftttEnabled: Flow<Boolean>        = dataStore.data.safeMap(false)       { it[KEY_IFTTT_ENABLED]      ?: false }
    val iftttApiKey: Flow<String>          = secret(SECRET_IFTTT)
    val iftttEventPrefix: Flow<String>     = dataStore.data.safeMap("gluview_")  { it[KEY_IFTTT_EVENT_PREFIX] ?: "gluview_" }
    val iftttPredictiveEnabled: Flow<Boolean> = dataStore.data.safeMap(false)    { it[KEY_IFTTT_ZONE_PREDICTIVE] ?: false }
    fun iftttZoneEnabled(zone: GlucoseZone): Flow<Boolean> =
        dataStore.data.safeMap(false) { it[iftttZoneKey(zone)] ?: false }
    val iftttZoneToggles: Flow<Map<GlucoseZone, Boolean>> = dataStore.data.safeMap(emptyMap()) { prefs ->
        val zones = listOf(GlucoseZone.URGENT_LOW, GlucoseZone.LOW, GlucoseZone.HIGH,
                           GlucoseZone.URGENT_HIGH, GlucoseZone.STALE, GlucoseZone.QUICK_DROP)
        buildMap { zones.forEach { put(it, prefs[iftttZoneKey(it)] ?: false) } }
    }

    // ── Pushover ──────────────────────────────────────────────────────────────
    val pushoverEnabled: Flow<Boolean>   = dataStore.data.safeMap(false) { it[KEY_PUSHOVER_ENABLED]  ?: false }
    val pushoverUserKey: Flow<String>    = secret(SECRET_PUSHOVER)
    val pushoverZonesJson: Flow<String>  = dataStore.data.safeMap("[]")  { it[KEY_PUSHOVER_ZONES_JSON] ?: "[]" }

    // ── Avisar seguidores ─────────────────────────────────────────────────────
    val notifyFollowersEnabled: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_NOTIFY_FOLLOWERS_ENABLED]  ?: false }
    val notifyFollowersIdsJson: Flow<String>  = dataStore.data.safeMap("[]")  { it[KEY_NOTIFY_FOLLOWERS_IDS_JSON] ?: "[]" }

    // ── Escritas ──────────────────────────────────────────────────────────────
    suspend fun saveBaseUrl(url: String) = dataStore.edit { it[KEY_BASE_URL] = url.trimEnd('/') }

    suspend fun saveTokens(accessToken: String, refreshToken: String, accessExpiresAtMs: Long): Unit =
        withContext(Dispatchers.IO) { synchronized(sessionLock) { writeTokens(accessToken, refreshToken, accessExpiresAtMs) } }

    /**
     * Guarda o acesso renovado só se a sessão ainda é a que pediu ([sentRefreshToken]). Quem saiu ou trocou de conta durante a
     * chamada não pode receber de volta o acesso da anterior.
     */
    suspend fun replaceTokens(sentRefreshToken: String, accessToken: String, refreshToken: String, accessExpiresAtMs: Long): Boolean =
        withContext(Dispatchers.IO) {
            synchronized(sessionLock) {
                (securePrefs.getString(SECURE_KEY_REFRESH_TOKEN, "") == sentRefreshToken)
                    .also { if (it) writeTokens(accessToken, refreshToken, accessExpiresAtMs) }
            }
        }

    private val sessionLock = Any()

    private fun writeTokens(accessToken: String, refreshToken: String, accessExpiresAtMs: Long) {
        securePrefs.edit()
            .putString(SECURE_KEY_ACCESS_TOKEN, accessToken)
            .putString(SECURE_KEY_REFRESH_TOKEN, refreshToken)
            .putLong(SECURE_KEY_ACCESS_EXPIRES_AT, accessExpiresAtMs)
            // Novo refresh token salvo — o próximo ciclo de renovação começa um idempotency key do zero.
            .remove(SECURE_KEY_PENDING_REFRESH_REQUEST_ID)
            .commit()
        securePrefs.settled()
    }

    /** Reusa o id pendente (retry do refresh token atual) ou gera e salva um novo. */
    suspend fun getOrCreatePendingRefreshRequestId(): String = withContext(Dispatchers.IO) {
        securePrefs.getString(SECURE_KEY_PENDING_REFRESH_REQUEST_ID, "")?.takeIf { it.isNotBlank() }
            ?: java.util.UUID.randomUUID().toString().also {
                securePrefs.edit().putString(SECURE_KEY_PENDING_REFRESH_REQUEST_ID, it).commit()
            }
    }

    /**
     * Conta que entrou. O endereço da anterior continua guardado depois de sair; se agora é outra
     * pessoa, o Pushover e a lista de seguidores da anterior são esquecidos: iriam para a conta nova.
     * Os envios, o perfil e a calculadora dela são desligados e esperam a resposta da pessoa ([PreviousOwner]).
     * Alarmes e limites são deste celular e ficam como estão.
     */
    suspend fun saveUserEmail(email: String) = changeAccount(email, mirrorShare = false, mirrorWeb = false)

    /** [mirrorShare] e [mirrorWeb]: o que o espelho tinha ligado (ver [com.gluview.app.data.repository.AccountHandover]). */
    suspend fun changeAccount(email: String, mirrorShare: Boolean, mirrorWeb: Boolean) {
        val before = userEmail.first()
        if (before.isNotEmpty() && !before.equals(email, ignoreCase = true)) saveSecret(SECRET_PUSHOVER, "")
        dataStore.edit { it.changeOwner(email, mirrorShare, mirrorWeb) }
    }

    /** O que a pessoa anterior tinha ligado e ainda espera a escolha de quem entrou. */
    data class PreviousOwnerItems(val email: String, val items: Set<OwnerItem>, val mirrorShare: Boolean, val mirrorWeb: Boolean)

    val previousOwner: Flow<PreviousOwnerItems?> = dataStore.data.safeMap(null) { p ->
        PreviousOwner.pending(p).takeIf { it.isNotEmpty() }
            ?.let { PreviousOwnerItems(p[PreviousOwner.EMAIL].orEmpty(), it, p[PreviousOwner.MIRROR_SHARE] == true, p[PreviousOwner.MIRROR_WEB] == true) }
    }.distinctUntilChanged()

    /** Religa [keep] e, do que mais foi perguntado ([asked]) e segue desligado, apaga os dados de acesso. */
    suspend fun settlePreviousOwner(asked: Set<OwnerItem>, keep: Set<OwnerItem>) {
        var forget = emptySet<OwnerItem>()
        dataStore.edit {
            PreviousOwner.settle(it, keep)
            // A pessoa pode ter configurado o dela antes de responder: o que está ligado agora fica.
            forget = buildSet {
                if (it[KEY_DEXCOM_UP_ENABLED] != true) add(OwnerItem.DEXCOM_SHARE)
                if (it[KEY_OWN_NS_ENABLED] != true) add(OwnerItem.NIGHTSCOUT)
                if (it[KEY_IFTTT_ENABLED] != true) add(OwnerItem.IFTTT)
                if (it[KEY_LOCAL_BROADCAST_ENABLED] != true) add(OwnerItem.BROADCAST)
            }.intersect(asked) - keep
            if (OwnerItem.DEXCOM_SHARE in forget) { it.remove(KEY_DEXCOM_UP_USER); it.remove(KEY_DEXCOM_UP_SERIAL) }
            if (OwnerItem.NIGHTSCOUT in forget) it.remove(KEY_OWN_NS_URL)
            if (OwnerItem.BROADCAST in forget) it.remove(KEY_LOCAL_BROADCAST_PACKAGES)
        }
        if (OwnerItem.IFTTT in forget) saveSecret(SECRET_IFTTT, "")
        withContext(Dispatchers.IO) {
            if (OwnerItem.DEXCOM_SHARE in forget) securePrefs.edit().remove(SECURE_KEY_DEXCOM_UP_PASSWORD).commit()
            if (OwnerItem.NIGHTSCOUT in forget) securePrefs.edit().remove(SECURE_KEY_OWN_NS_CREDENTIAL).commit()
        }
    }

    private fun MutablePreferences.changeOwner(email: String, mirrorShare: Boolean, mirrorWeb: Boolean) = let {
        val previous = it[KEY_USER_EMAIL].orEmpty()
        if (!previous.equals(email, ignoreCase = true)) {
            if (previous.isNotEmpty()) {
                PreviousOwner.putAside(it, previous, mirrorShare, mirrorWeb)
                forgetSession(it)
                // O aceite dos termos é de cada pessoa: quem entra lê e aceita, e é isso que fica registrado na conta dela.
                it.remove(KEY_TERMS_VERSION); it.remove(KEY_TERMS_ACCEPTED_AT)
                it.remove(KEY_TERMS_ACCEPTED_EMAIL); it.remove(KEY_TERMS_RECORDED_VERSION)
                if (KEY_WATCHFACE_OWNER !in it) it[KEY_WATCHFACE_OWNER] = previous
                it[KEY_BANDS_TO_BLANK] = setOf(BAND_HUAMI, BAND_XIAOMI)
                it.remove(KEY_PUSHOVER_ENABLED); it.remove(KEY_PUSHOVER_ZONES_JSON)
                it.remove(KEY_NOTIFY_FOLLOWERS_ENABLED); it.remove(KEY_NOTIFY_FOLLOWERS_IDS_JSON)
                GlucoseZone.entries.forEach { zone -> it.remove(alertKey(zone, AlertType.PUSHOVER)) }
            }
            it[KEY_ACCOUNT_ALERTS_PENDING] = true
            it.remove(KEY_ALERTS_UNSENT_AT)
        }
        it[KEY_USER_EMAIL] = email
    }

    /** Quando os alertas mudaram e a nuvem ainda não recebeu (0 = ela está em dia). */
    val alertsUnsentAtMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_ALERTS_UNSENT_AT] ?: 0L }
    suspend fun saveAlertsUnsentAt(ms: Long) = dataStore.edit { it[KEY_ALERTS_UNSENT_AT] = ms }
    /** A nuvem recebeu o que valia em [sentAtMs]; se algo mudou durante o envio, continua por enviar. */
    suspend fun clearAlertsUnsent(sentAtMs: Long) = dataStore.edit { if (it[KEY_ALERTS_UNSENT_AT] == sentAtMs) it.remove(KEY_ALERTS_UNSENT_AT) }

    val accountAlertsPending: Flow<Boolean> = dataStore.data.safeMap(false) { it[KEY_ACCOUNT_ALERTS_PENDING] ?: false }

    /**
     * Traz para um celular novo os avisos pela nuvem que a conta já tinha, e os limites que eles usam.
     * O que a pessoa mexeu aqui vence. Os alarmes deste celular a nuvem nunca liga nem desliga.
     */
    suspend fun adoptAccountAlerts(dto: com.gluview.app.data.remote.dto.AlertPreferencesDto, zones: List<GlucoseZone>) {
        val adoptPushover = pushoverUserKey.first().isBlank() && dto.pushoverUserKey.isNotBlank()
        if (adoptPushover) saveSecret(SECRET_PUSHOVER, dto.pushoverUserKey.trim())
        dataStore.edit { it.adoptAlerts(dto, zones, adoptPushover) }
    }

    private fun MutablePreferences.adoptAlerts(dto: com.gluview.app.data.remote.dto.AlertPreferencesDto, zones: List<GlucoseZone>, adoptPushover: Boolean) = let {
        // Pair e não "to": aqui dentro o "to" é o das preferências.
        val limits = listOf(Pair(KEY_THRESHOLD_URGENT_LOW, dto.urgentLow), Pair(KEY_THRESHOLD_LOW, dto.low),
            Pair(KEY_THRESHOLD_HIGH, dto.high), Pair(KEY_THRESHOLD_URGENT_HIGH, dto.urgentHigh))
        val inOrder = dto.urgentLow < dto.low && dto.high < dto.urgentHigh && GlucoseThresholds(dto.urgentLow, dto.low, dto.high, dto.urgentHigh).isValid
        if (inOrder && limits.none { (key, _) -> it.contains(key) }) limits.forEach { (key, value) -> it[key] = value }
        for (zone in zones) {
            val on = dto.zoneToggles["${zone.name.lowercase()}_pushover"] ?: continue
            if (!it.contains(alertKey(zone, AlertType.PUSHOVER))) it[alertKey(zone, AlertType.PUSHOVER)] = on
        }
        if (adoptPushover) it[KEY_PUSHOVER_ENABLED] = dto.pushoverEnabled
        if (!it.contains(KEY_NOTIFY_FOLLOWERS_ENABLED)) {
            it[KEY_NOTIFY_FOLLOWERS_ENABLED] = dto.notifyFollowersEnabled
            it[KEY_NOTIFY_FOLLOWERS_IDS_JSON] = org.json.JSONArray(dto.notifyFollowersSpecific).toString()
        }
        it.remove(KEY_ACCOUNT_ALERTS_PENDING)
    }
    suspend fun savePendingAppAccessRequestId(id: String) = dataStore.edit { it[KEY_PENDING_APP_ACCESS_REQUEST_ID] = id }
    suspend fun clearPendingAppAccessRequestId() = dataStore.edit { it.remove(KEY_PENDING_APP_ACCESS_REQUEST_ID) }
    suspend fun savePollingInterval(minutes: Int) = dataStore.edit {
        it[KEY_POLLING_INTERVAL] = minutes.coerceIn(1, 15)
    }
    suspend fun saveGlucoseUnit(unit: String) = dataStore.edit { it[KEY_GLUCOSE_UNIT] = unit }
    suspend fun saveThemeMode(mode: String)   = dataStore.edit { it[KEY_THEME_MODE] = mode }
    suspend fun saveGraphThemeMode(mode: String) = dataStore.edit { it[KEY_GRAPH_THEME] = mode }
    suspend fun saveGlucoseDisplayMode(mode: String) = dataStore.edit { it[KEY_GLUCOSE_DISPLAY_MODE] = mode }
    suspend fun saveTimeFormat(format: String) = dataStore.edit { it[KEY_TIME_FORMAT] = format }

    suspend fun saveThresholds(urgentLow: Float, low: Float, high: Float, urgentHigh: Float) =
        dataStore.edit {
            it[KEY_THRESHOLD_URGENT_LOW]  = urgentLow
            it[KEY_THRESHOLD_LOW]         = low
            it[KEY_THRESHOLD_HIGH]        = high
            it[KEY_THRESHOLD_URGENT_HIGH] = urgentHigh
        }

    suspend fun savePredictive(enabled: Boolean, minutes: Int) = dataStore.edit {
        it[KEY_PREDICTIVE_ENABLED] = enabled
        it[KEY_PREDICTIVE_MINUTES] = minutes
    }

    suspend fun saveReAlarm(enabled: Boolean, intervalMinutes: Int) = dataStore.edit {
        it[KEY_REALARM_ENABLED]  = enabled
        it[KEY_REALARM_INTERVAL] = intervalMinutes
    }

    suspend fun saveTts(enabled: Boolean) = dataStore.edit { it[KEY_TTS_ENABLED] = enabled }

    suspend fun saveQuietPeriod(enabled: Boolean, startHour: Int, endHour: Int) = dataStore.edit {
        it[KEY_QUIET_PERIOD_ENABLED] = enabled
        it[KEY_QUIET_START_HOUR]     = startHour
        it[KEY_QUIET_END_HOUR]       = endHour
    }

    suspend fun saveCallAlert(enabled: Boolean, phone: String, delayMinutes: Int) = dataStore.edit {
        it[KEY_CALL_ALERT_ENABLED] = enabled
        it[KEY_CALL_ALERT_PHONE]   = phone
        it[KEY_CALL_ALERT_DELAY]   = delayMinutes
    }

    suspend fun saveSmsAlert(enabled: Boolean, contact: String, message: String) = dataStore.edit {
        it[KEY_SMS_ALERT_ENABLED] = enabled
        it[KEY_SMS_CONTACT]       = contact
        it[KEY_SMS_MESSAGE]       = message
    }

    /**
     * Quantos dias de leituras guardar (-1 = sem limite). Guardar mais vale na hora; guardar menos
     * apaga dado, então espera 7 dias (GluSyncService.maybeCleanup) para a pessoa poder desistir.
     * Devolve true quando já está valendo.
     */
    suspend fun requestDataRetention(days: Int): Boolean {
        var applied = false
        dataStore.edit { applied = applyRetention(it, days) }
        return applied
    }

    private fun applyRetention(p: androidx.datastore.preferences.core.MutablePreferences, days: Int, now: Long = System.currentTimeMillis()): Boolean {
        fun effective(d: Int) = if (d == -1) Int.MAX_VALUE else d
        if (effective(days) < effective(p[KEY_DATA_RETENTION_DAYS] ?: 100)) {
            p[KEY_PENDING_RETENTION_DAYS] = days
            p[KEY_PENDING_RETENTION_AT_MS] = now
            return false
        }
        p[KEY_DATA_RETENTION_DAYS] = days
        p.remove(KEY_PENDING_RETENTION_DAYS)
        p.remove(KEY_PENDING_RETENTION_AT_MS)
        return true
    }

    suspend fun cancelPendingRetention() = dataStore.edit {
        it.remove(KEY_PENDING_RETENTION_DAYS)
        it.remove(KEY_PENDING_RETENTION_AT_MS)
    }

    // Só deve ser chamado depois que os 7 dias já passaram (ver GluSyncService.maybeCleanup).
    suspend fun commitPendingRetention(days: Int) = dataStore.edit {
        it[KEY_DATA_RETENTION_DAYS] = days
        it.remove(KEY_PENDING_RETENTION_DAYS)
        it.remove(KEY_PENDING_RETENTION_AT_MS)
    }

    suspend fun saveOnboardingDone()             = dataStore.edit { it[KEY_ONBOARDING_DONE] = true }

    /** F7/T56 — registra o aceite dos termos: versão + data + usuário. */
    suspend fun saveTermsAccepted(version: Int, email: String) = dataStore.edit {
        it[KEY_TERMS_VERSION]        = version
        it[KEY_TERMS_ACCEPTED_AT]    = System.currentTimeMillis()
        it[KEY_TERMS_ACCEPTED_EMAIL] = email
    }
    suspend fun saveHomeGraphHours(hours: Int)   = dataStore.edit { it[KEY_HOME_GRAPH_HOURS]   = hours }
    suspend fun saveChartRangeHours(hours: Int)  = dataStore.edit { it[KEY_CHART_RANGE_HOURS]  = hours }
    suspend fun saveWidgetGraphHours(hours: Int) = dataStore.edit { it[KEY_WIDGET_GRAPH_HOURS] = hours }
    suspend fun saveNotifGraphHours(hours: Int)  = dataStore.edit { it[KEY_NOTIF_GRAPH_HOURS]  = hours }
    suspend fun saveLogsEnabled(enabled: Boolean) = dataStore.edit { it[KEY_LOGS_ENABLED] = enabled }

    suspend fun savePasskeysEnabled(enabled: Boolean) = dataStore.edit { it[KEY_PASSKEYS_ENABLED] = enabled }
    suspend fun saveApiKeysEnabled(enabled: Boolean)  = dataStore.edit { it[KEY_API_KEYS_ENABLED]  = enabled }
    suspend fun saveBatteryOptAsked()             = dataStore.edit { it[KEY_BATTERY_OPT_ASKED] = true }

    /** Marca um vínculo como já notificado (evita repetir a notificação a cada poll). */
    suspend fun markInviteReceivedNotified(linkId: String) = dataStore.edit {
        val cur = (it[KEY_NOTIFIED_INVITES_RECEIVED] ?: "").split(',').filter(String::isNotBlank).toMutableSet()
        cur += linkId
        it[KEY_NOTIFIED_INVITES_RECEIVED] = cur.joinToString(",")
    }
    suspend fun markInviteAcceptedNotified(linkId: String) = dataStore.edit {
        val cur = (it[KEY_NOTIFIED_INVITES_ACCEPTED] ?: "").split(',').filter(String::isNotBlank).toMutableSet()
        cur += linkId
        it[KEY_NOTIFIED_INVITES_ACCEPTED] = cur.joinToString(",")
    }

    // ── Modo Seguidor ─────────────────────────────────────────────────────────
    suspend fun saveMyRoles(roles: List<String>) = dataStore.edit { it[KEY_MY_ROLES] = roles.joinToString(",") }

    suspend fun saveActiveFollowedPatient(id: String, name: String) = dataStore.edit {
        if (it[KEY_ACTIVE_FOLLOWED_PATIENT_ID] != id) it.remove(KEY_FOLLOWED_LAST_READING)
        it[KEY_ACTIVE_FOLLOWED_PATIENT_ID]   = id
        it[KEY_ACTIVE_FOLLOWED_PATIENT_NAME] = name
    }

    suspend fun clearActiveFollowedPatient() = dataStore.edit {
        it.remove(KEY_FOLLOWED_LAST_READING)
        it.remove(KEY_ACTIVE_FOLLOWED_PATIENT_ID)
        it.remove(KEY_ACTIVE_FOLLOWED_PATIENT_NAME)
    }

    // ── Fase 3 — Fonte de dados + saúde do sensor ──────────────────────────────
    suspend fun saveDataSource(id: String) = dataStore.edit { it[KEY_DATA_SOURCE] = id }
    suspend fun saveSensorWarn(enabled: Boolean, agingDays: Int, noSignalMin: Int) = dataStore.edit {
        it[KEY_SENSOR_WARN_ENABLED] = enabled
        it[KEY_SENSOR_AGING_DAYS]   = agingDays.coerceIn(1, 60)
        it[KEY_SENSOR_NOSIGNAL_MIN] = noSignalMin.coerceIn(5, 120)
    }
    suspend fun saveSibionicsSensor(mac: String, serial: String, customerId: String = "") = dataStore.edit {
        it[KEY_SIBIONICS_MAC]         = mac
        it[KEY_SIBIONICS_SERIAL]      = serial
        it[KEY_SIBIONICS_CUSTOMER_ID] = customerId
    }

    /**
     * Configuração do Sibionics, tudo ou nada: endereço, códigos e fonte mudam juntos. Com [newSensor] saem junto o
     * estado do algoritmo e o início do anterior, e o ajuste fino passa a ser [calFactor]. Gravado aos pedaços, o app
     * fechado no meio lia um sensor com o estado do outro. [bleName] null = nome do rádio desconhecido.
     */
    suspend fun saveSibionicsSetup(
        mac: String, serial: String, customerId: String, bleName: String?, sourceId: String, newSensor: Boolean, calFactor: Double = 1.0
    ) = dataStore.edit {
        val sameRadio = it[KEY_SIBIONICS_MAC].equals(mac, ignoreCase = true)
        it[KEY_SIBIONICS_MAC]         = mac
        it[KEY_SIBIONICS_SERIAL]      = serial
        it[KEY_SIBIONICS_CUSTOMER_ID] = customerId
        it[KEY_DATA_SOURCE]           = sourceId
        if (!bleName.isNullOrBlank()) it[KEY_SIBIONICS_BLE_NAME] = bleName else if (!sameRadio) it.remove(KEY_SIBIONICS_BLE_NAME)
        if (newSensor) {
            it.remove(KEY_SIBIONICS_ALGO_CODE)
            it.remove(KEY_SIBIONICS_ALGO_CTX)
            it.remove(KEY_SIBIONICS_ALGO_IDX)
            it.remove(KEY_SIBIONICS_SENSOR_START)
            it[KEY_SIBIONICS_CAL_FACTOR] = calFactor
        }
    }

    /**
     * Salva o estado do algoritmo JNI (JSON + último índice + código do sensor) após cada índice,
     * para manter o filtro quente entre reinícios do processo. O código permite restaurar só
     * quando for o MESMO sensor.
     */
    suspend fun saveWsLastUploadedMs(ms: Long) = dataStore.edit { it[KEY_WS_LAST_UPLOADED_MS] = ms }

    val alertSilencedUntilMs: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_ALERT_SILENCED_UNTIL_MS] ?: 0L }
    suspend fun saveAlertSilencedUntilMs(ms: Long) = dataStore.edit { it[KEY_ALERT_SILENCED_UNTIL_MS] = ms }

    /** Marca que o backfill único do histórico local já subiu pra essa conta (não repete em logins futuros). */
    suspend fun markHistoryBackfillDone(email: String) = dataStore.edit {
        val cur = (it[KEY_HISTORY_BACKFILL_DONE_EMAILS] ?: "").split(',').filter(String::isNotBlank).toMutableSet()
        cur += email
        it[KEY_HISTORY_BACKFILL_DONE_EMAILS] = cur.joinToString(",")
        it.remove(KEY_HISTORY_BACKFILL_EMAIL)
        it.remove(KEY_HISTORY_BACKFILL_UNTIL)
        // Suspensa de novo durante o envio: a data nova continua valendo.
        if (it[KEY_CLOUD_SYNC_STATE] == "approved") it.remove(KEY_CLOUD_STOPPED_AT)
    }

    suspend fun saveHistoryBackfillProgress(email: String, untilMs: Long) = dataStore.edit {
        it[KEY_HISTORY_BACKFILL_EMAIL] = email
        it[KEY_HISTORY_BACKFILL_UNTIL] = untilMs
    }

    suspend fun saveUploadNetworkPolicy(overMobileData: Boolean, mobileIntervalMin: Int) = dataStore.edit {
        it[KEY_UPLOAD_OVER_MOBILE_DATA]    = overMobileData
        it[KEY_UPLOAD_MOBILE_INTERVAL_MIN] = mobileIntervalMin.coerceIn(1, 180)
    }

    // F8 — pareamento da Mi Band para envio do visor
    suspend fun saveMiBandPairing(mac: String, authKey: String) {
        saveSecret(SECRET_MIBAND, authKey.trim().lowercase().removePrefix("0x"))
        dataStore.edit { it[KEY_MIBAND_MAC] = mac.trim() }
    }

    suspend fun saveMiBandModel(modelId: String) = dataStore.edit { it[KEY_MIBAND_MODEL] = modelId }
    suspend fun saveMiBandDrawnFace(json: String) = dataStore.edit { it[KEY_MIBAND_DRAWN_FACE] = json }

    suspend fun saveXiaomiBand(mac: String, key: String) {
        saveSecret(SECRET_XIAOMI, key.trim().lowercase().removePrefix("0x"))
        dataStore.edit { it[KEY_XIAOMI_MAC] = mac.trim().uppercase() }
    }

    suspend fun saveXiaomiAlerts(enabled: Boolean) = dataStore.edit { it[KEY_XIAOMI_ALERTS] = enabled }

    suspend fun saveWearableAlerts(family: String, encoded: String) = dataStore.edit { it[keyWearableAlerts(family)] = encoded }
    suspend fun saveXiaomiBandFace(enabled: Boolean) = dataStore.edit { it[KEY_XIAOMI_FACE] = enabled }
    suspend fun saveXiaomiBandModel(id: String) = dataStore.edit { it[KEY_XIAOMI_MODEL] = id }
    suspend fun saveXiaomiFaceActiveId(id: String) = dataStore.edit { it[KEY_XIAOMI_FACE_ACTIVE_ID] = id }
    suspend fun saveWearableSnoozeMinutes(minutes: Int) = dataStore.edit { it[KEY_WEARABLE_SNOOZE_MIN] = minutes.coerceIn(5, 240) }

    suspend fun saveMiBandAutoSend(enabled: Boolean) = dataStore.edit {
        it[KEY_MIBAND_AUTO_SEND] = enabled
    }

    suspend fun saveMiBandUpdateEveryReading(enabled: Boolean) = dataStore.edit {
        it[KEY_MIBAND_UPDATE_EVERY_READING] = enabled
    }

    suspend fun saveMiBandSchedule(dayIntervalMin: Int, nightIntervalMin: Int, nightStartMin: Int, nightEndMin: Int) = dataStore.edit {
        it[KEY_MIBAND_DAY_INTERVAL_MIN]   = dayIntervalMin.coerceIn(1, 180)
        it[KEY_MIBAND_NIGHT_INTERVAL_MIN] = nightIntervalMin.coerceIn(1, 180)
        it[KEY_MIBAND_NIGHT_START_MIN]    = nightStartMin.coerceIn(0, 1439)
        it[KEY_MIBAND_NIGHT_END_MIN]      = nightEndMin.coerceIn(0, 1439)
    }

    suspend fun saveAlgoContext(code: String, json: String, index: Int) = dataStore.edit {
        it[KEY_SIBIONICS_ALGO_CODE] = code
        it[KEY_SIBIONICS_ALGO_CTX]  = json
        it[KEY_SIBIONICS_ALGO_IDX]  = index
    }

    /** Persiste a âncora de início do sensor assim que ela é calculada pela 1ª vez na sessão. */
    suspend fun saveSibionicsSensorStart(startMs: Long) = dataStore.edit { it[KEY_SIBIONICS_SENSOR_START] = startMs }

    /** Memoriza o nome anunciado do sensor (identidade verificável do rádio). */
    suspend fun saveSibionicsBleName(name: String) = dataStore.edit { it[KEY_SIBIONICS_BLE_NAME] = name }
    suspend fun saveSibionicsReuseTransmitter(reuse: Boolean) = dataStore.edit { it[KEY_SIBIONICS_REUSE_TRANSMITTER] = reuse }
    suspend fun saveSibionicsGs3AccountId(id: String) = dataStore.edit { it[KEY_SIBIONICS_GS3_ACCOUNT_ID] = id }

    /** Troca o endereço do sensor mantendo código/serial — usado quando a busca por identidade
     *  encontra o mesmo sensor num endereço diferente do memorizado. */
    suspend fun saveSibionicsMac(mac: String) = dataStore.edit { it[KEY_SIBIONICS_MAC] = mac }

    /**
     * GS1 Eco: os dois códigos da caixa, o endereço achado na busca e o pedido de início, sempre juntos. Com pedido,
     * guarda também o que estava em uso, para [undoEcoStart]; tentar de novo não troca o que já estava guardado, senão
     * um sensor que nunca começou passaria por "o anterior", e o antigo seria lido com o código dele.
     */
    suspend fun saveEcoSensor(transmitter: String, mac: String, sensorCode: String, start: EcoStartRequest?) = dataStore.edit {
        val source = it[KEY_DATA_SOURCE] ?: DataSourceType.GLUSYNC.id
        val retrying = start != null && it.canUndoEcoStart()
        if (!retrying) it.remove(KEY_ECO_BEFORE)
        // Autorização nova para encerrar = o transmissor acabou de mostrar um sensor em uso: o comando anterior não valeu.
        if (!retrying || start?.endSessionStart != null) it.remove(KEY_ECO_ENDED_OLD)
        if (start != null && !retrying) it[KEY_ECO_BEFORE] =
            listOf(source, it[KEY_ECO_TRANSMITTER].orEmpty(), it[KEY_ECO_MAC].orEmpty(), it[KEY_ECO_SENSOR_CODE].orEmpty()).joinToString("\n")
        it[KEY_ECO_TRANSMITTER] = transmitter
        it[KEY_ECO_MAC]         = mac
        it[KEY_ECO_SENSOR_CODE] = sensorCode
        it.forgetEcoStart()
        start?.let { s ->
            it[KEY_ECO_START_ASKED] = s.askedSecs
            it[KEY_ECO_START_CONFIRMED] = s.confirmedSecs
            s.endSessionStart?.let { old -> it[KEY_ECO_END_ALLOWED] = old }
        }
    }

    private fun MutablePreferences.forgetEcoStart() {
        remove(KEY_ECO_START_ASKED); remove(KEY_ECO_START_CONFIRMED); remove(KEY_ECO_END_ALLOWED)
    }

    /** O comando de encerrar o sensor antigo vai sair agora: a autorização não vale de novo, nem se o app fechar já. */
    suspend fun useEcoEndAllowed() = dataStore.edit { it.remove(KEY_ECO_END_ALLOWED); it[KEY_ECO_ENDED_OLD] = true }

    /** O sensor novo começou: dali em diante é só ler, e não há mais volta ao anterior. */
    suspend fun clearEcoStart() = dataStore.edit { it.forgetEcoStart(); it.remove(KEY_ECO_BEFORE); it.remove(KEY_ECO_ENDED_OLD) }

    /** Há um início de sensor do Eco que ainda não deu certo e pode ser desfeito. */
    val ecoStartUnfinished: Flow<Boolean> = dataStore.data.safeMap(false) { it.canUndoEcoStart() }

    private fun Preferences.canUndoEcoStart() = this[KEY_ECO_BEFORE] != null && this[KEY_ECO_START_ASKED] != null &&
        this[KEY_DATA_SOURCE] == DataSourceType.SIBIONICS_GS1_ECO.id

    /** A pessoa desistiu, mas o sensor novo pode já ter começado: o pedido passa a só conferir, sem enviar nada. */
    suspend fun expireEcoStart() = dataStore.edit {
        if (it[KEY_ECO_START_ASKED] != null) { it[KEY_ECO_START_CONFIRMED] = 0L; it.remove(KEY_ECO_END_ALLOWED) }
    }

    /**
     * Volta à fonte e ao sensor de antes do pedido de início. False = o novo já começou, ou não há o que desfazer.
     * Vale mesmo se o antigo foi encerrado: sem sensor, o transmissor não manda nada, e a tela diz isso.
     */
    suspend fun undoEcoStart(): Boolean {
        var undone = false
        dataStore.edit {
            undone = it.canUndoEcoStart()
            if (!undone) return@edit
            val (source, transmitter, mac, code) = it[KEY_ECO_BEFORE]!!.split("\n")
            it[KEY_DATA_SOURCE] = source
            it[KEY_ECO_TRANSMITTER] = transmitter
            it[KEY_ECO_MAC] = mac
            it[KEY_ECO_SENSOR_CODE] = code
            it.forgetEcoStart()
            it.remove(KEY_ECO_BEFORE)
            it.remove(KEY_ECO_ENDED_OLD)
        }
        return undone
    }

    /** Desde quando (ms) a glicemia do Eco foi recalculada e ainda não subiu de novo; 0 = nada a reenviar. */
    val ecoResendFrom: Flow<Long> = dataStore.data.safeMap(0L) { it[KEY_ECO_RESEND_FROM] ?: 0L }
    suspend fun clearEcoResend() = dataStore.edit { it.remove(KEY_ECO_RESEND_FROM) }

    /** O código do sensor estava errado: o que já foi ao GluSync desde [fromMs] precisa ser trocado. */
    suspend fun markEcoRecalculated(fromMs: Long) = dataStore.edit {
        it[KEY_ECO_RESEND_FROM] = minOf(it[KEY_ECO_RESEND_FROM] ?: fromMs, fromMs)
    }

    /** Esquece o sensor BLE configurado (MAC + serial + código + calibração + contexto algo). */
    suspend fun clearSibionicsSensor() = dataStore.edit {
        it.remove(KEY_SIBIONICS_MAC)
        it.remove(KEY_SIBIONICS_SERIAL)
        it.remove(KEY_SIBIONICS_CUSTOMER_ID)
        it.remove(KEY_SIBIONICS_CAL_FACTOR)
        it.remove(KEY_SIBIONICS_ALGO_CTX)
        it.remove(KEY_SIBIONICS_ALGO_IDX)
        it.remove(KEY_SIBIONICS_ALGO_CODE)
        it.remove(KEY_SIBIONICS_SENSOR_START)
        it.remove(KEY_SIBIONICS_BLE_NAME)
    }

    // ── FreeStyle Libre 2 Plus ─────────────────────────────────────────────────

    /**
     * Salva a sessão lida na ativação por NFC do Libre 2. Tudo que o streaming BLE headless
     * precisa para conectar, descriptografar e calibrar. Zera o contador de unlock só quando é um
     * sensor novo (UID diferente).
     *
     * [framTimeMs] é a hora em que [framHex] foi lida do sensor. Quem regrava a mesma FRAM sem ler o
     * sensor (0) não mexe na hora guardada; uma FRAM diferente sem hora apaga a anterior.
     */
    suspend fun saveLibre2Session(
        mac: String,
        serial: String,
        uidHex: String,
        patchInfoHex: String,
        sessionKeyHex: String,
        calibrationJson: String,
        framHex: String = "",
        sensorStartMs: Long,
        framTimeMs: Long = 0L,
        gen: Int = 2,
        blueStartSec: Long = 0L,
        euFramTimeSec: Long = 0L
    ) = dataStore.edit {
        val isNewSensor = it[KEY_LIBRE2_UID] != uidHex
        // Na mesma gravação do resto: o app fechado entre duas deixava o sensor novo com a geração do anterior.
        it[KEY_LIBRE2_GEN]          = gen
        it[KEY_LIBRE2_BLUE_START]   = blueStartSec
        if (gen == 1) {
            it[KEY_LIBRE2_EU_BLUETOOTH_ON] = 1
            it[KEY_LIBRE2_EU_FINISHED]     = false
            it[KEY_LIBRE2_EU_FRAM_TIME]    = euFramTimeSec
        }
        it[KEY_LIBRE2_MAC]          = mac
        it[KEY_LIBRE2_SERIAL]       = serial
        it[KEY_LIBRE2_UID]          = uidHex
        it[KEY_LIBRE2_PATCH_INFO]   = patchInfoHex
        it[KEY_LIBRE2_SESSION_KEY]  = sessionKeyHex
        // A sessão só fica reutilizável depois que o handshake BLE alcançar f002/ready.
        it[KEY_LIBRE2_STREAMING_VALID] = false
        it[KEY_LIBRE2_CALIBRATION]  = calibrationJson
        if (framHex.isNotBlank()) {
            if (framTimeMs > 0L) it[KEY_LIBRE2_FRAM_TIME] = framTimeMs
            else if (it[KEY_LIBRE2_FRAM] != framHex) it.remove(KEY_LIBRE2_FRAM_TIME)
            it[KEY_LIBRE2_FRAM] = framHex
        }
        it[KEY_LIBRE2_SENSOR_START] = sensorStartMs
        it.remove(KEY_LIBRE2_CAL_FACTOR)
        if (isNewSensor) it[KEY_LIBRE2_UNLOCK_COUNT] = 0
    }

    /** Persiste o contador de unlock do streaming (incrementa a cada reconexão de sessão). */
    suspend fun saveLibre2UnlockCount(count: Int) =
        dataStore.edit { it[KEY_LIBRE2_UNLOCK_COUNT] = count }

    /** Libre 2 europeu: a última FRAM lida por NFC do sensor salvo, com a hora da leitura. */
    suspend fun saveLibre2EuFram(framHex: String, framTimeSec: Long, sensorStartMs: Long) = dataStore.edit {
        it[KEY_LIBRE2_FRAM] = framHex
        it[KEY_LIBRE2_EU_FRAM_TIME] = framTimeSec
        if (sensorStartMs > 0L) it[KEY_LIBRE2_SENSOR_START] = sensorStartMs
    }

    /** Libre 2 europeu: `streamingIsEnabled` do Juggluco (0 = o NFC religa, 1 = ligado, 2 = sem streaming). */
    suspend fun saveLibre2EuBluetoothOn(value: Int) =
        dataStore.edit { it[KEY_LIBRE2_EU_BLUETOOTH_ON] = value }

    /** Libre 2 europeu: o sensor foi dado como terminado (o Bluetooth deixa de procurá-lo). */
    suspend fun saveLibre2EuFinished(value: Boolean) =
        dataStore.edit { it[KEY_LIBRE2_EU_FINISHED] = value }

    /** Libre 2 europeu: liga ou desliga a calibração do Juggluco. */
    suspend fun saveLibre2EuCalActive(value: Boolean) =
        dataStore.edit { it[KEY_LIBRE2_EU_CAL_ACTIVE] = value }

    /** Libre 2 europeu: "Change slope" da calibração do Juggluco. */
    suspend fun saveLibre2EuCalSlope(value: Boolean) =
        dataStore.edit { it[KEY_LIBRE2_EU_CAL_SLOPE] = value }

    /** Libre 2 europeu: tira ([excluded]) ou devolve uma ponta de dedo do Diário à calibração. */
    suspend fun setLibre2EuCalExcluded(uuid: String, excluded: Boolean) = dataStore.edit { prefs ->
        val ids = prefs[KEY_LIBRE2_EU_CAL_EXCLUDED].orEmpty().split(',').filter { it.isNotBlank() && it != uuid }
        prefs[KEY_LIBRE2_EU_CAL_EXCLUDED] = (if (excluded) ids + uuid else ids).takeLast(200).joinToString(",")
    }

    /** MAC do sensor achado pelo scan de Bluetooth (o resto da sessão não muda). */
    suspend fun saveLibre2Mac(mac: String) =
        dataStore.edit { it[KEY_LIBRE2_MAC] = mac }

    /** Atualiza a validade observada da sessão GATT persistida. */
    suspend fun saveLibre2StreamingValid(valid: Boolean) =
        dataStore.edit { it[KEY_LIBRE2_STREAMING_VALID] = valid }

    /** Esquece o sensor Libre 2 configurado (sessão + calibração). */
    suspend fun clearLibre2Sensor() = dataStore.edit {
        it.remove(KEY_LIBRE2_MAC)
        it.remove(KEY_LIBRE2_SERIAL)
        it.remove(KEY_LIBRE2_UID)
        it.remove(KEY_LIBRE2_PATCH_INFO)
        it.remove(KEY_LIBRE2_SESSION_KEY)
        it.remove(KEY_LIBRE2_STREAMING_VALID)
        it.remove(KEY_LIBRE2_UNLOCK_COUNT)
        it.remove(KEY_LIBRE2_CALIBRATION)
        it.remove(KEY_LIBRE2_FRAM)
        it.remove(KEY_LIBRE2_FRAM_TIME)
        it.remove(KEY_LIBRE2_SENSOR_START)
        it.remove(KEY_LIBRE2_CAL_FACTOR)
        it.remove(KEY_LIBRE2_GEN)
        it.remove(KEY_LIBRE2_BLUE_START)
        it.remove(KEY_LIBRE2_EU_BLUETOOTH_ON)
        it.remove(KEY_LIBRE2_EU_FINISHED)
        it.remove(KEY_LIBRE2_EU_FRAM_TIME)
    }

    // F6.1 — FreeStyle Libre 3 / Lingo

    /**
     * Libre 3 (plano 21, F6.1 refeita em 21/11/2026): sessão lida na ativação por NFC — tudo que o
     * Bluetooth precisa (o mesmo que o Juggluco guarda em `makelibre3sensorindex`). Sensor novo
     * (serial diferente) zera a autorização salva e os contadores de backfill.
     */
    suspend fun saveLibre3Session(
        serial: String,
        mac: String,
        pinHex: String,
        activationMs: Long,
        warmupMin: Int,
        wearMin: Int
    ) = dataStore.edit {
        val isNewSensor = it[KEY_LIBRE3_SERIAL] != serial
        it[KEY_LIBRE3_SERIAL]       = serial
        it[KEY_LIBRE3_MAC]          = mac
        it[KEY_LIBRE3_PIN]          = pinHex
        it[KEY_LIBRE3_SENSOR_START] = activationMs
        it[KEY_LIBRE3_WARMUP_MIN]   = warmupMin
        it[KEY_LIBRE3_WEAR_MIN]     = wearMin
        if (isNewSensor) {
            it.remove(KEY_LIBRE3_SAVED_AUTH)
            it.remove(KEY_LIBRE3_LAST_LIFECOUNT)
            it.remove(KEY_LIBRE3_LAST_HISTORIC)
            it.remove(KEY_LIBRE3_LAST_EVENT)
            it[KEY_LIBRE3_STREAMING_VALID] = false
        }
    }

    /** A hora do celular mudou: o mesmo sensor, com o início na hora certa. */
    suspend fun moveLibre3SensorStart(startMs: Long) = dataStore.edit { it[KEY_LIBRE3_SENSOR_START] = startMs }

    /** Autorização salva (kAuth, 149 bytes em hex) — vazia = fazer autorização nova no próximo contato. */
    suspend fun saveLibre3SavedAuth(hex: String) =
        dataStore.edit { if (hex.isBlank()) it.remove(KEY_LIBRE3_SAVED_AUTH) else it[KEY_LIBRE3_SAVED_AUTH] = hex }

    suspend fun saveLibre3StreamingValid(valid: Boolean) =
        dataStore.edit { it[KEY_LIBRE3_STREAMING_VALID] = valid }

    /** Contadores do backfill (Juggluco: lastLifeCountReceived / lastHistoricLifeCountReceived / lastEventReceived). */
    suspend fun saveLibre3Counters(lastLifeCount: Int? = null, lastHistoric: Int? = null, lastEvent: Int? = null) =
        dataStore.edit {
            lastLifeCount?.let { v -> if (v > (it[KEY_LIBRE3_LAST_LIFECOUNT] ?: -1)) it[KEY_LIBRE3_LAST_LIFECOUNT] = v }
            lastHistoric?.let { v -> if (v > (it[KEY_LIBRE3_LAST_HISTORIC] ?: -1)) it[KEY_LIBRE3_LAST_HISTORIC] = v }
            lastEvent?.let { v -> it[KEY_LIBRE3_LAST_EVENT] = v }
        }

    /**
     * ID de conta que o GluView manda na ativação/assunção do sensor (os 4 bytes do meio do comando
     * NFC). Sorteado uma vez e guardado: o sensor ativado pelo GluView só aceita ser assumido de novo
     * com o MESMO ID. Sensor ativado no app oficial pede o ID da conta LibreView ([KEY_LIBRE3_ACCOUNT_ID]
     * manual, na tela de ativação).
     */
    suspend fun libre3AccountIdOrCreate(): Long {
        var id = 0L
        dataStore.edit {
            val cur = it[KEY_LIBRE3_ACCOUNT_ID]
            id = if (cur != null && cur in 1L..0xFFFFFFFFL) cur
                 else (java.security.SecureRandom().nextInt().toLong() and 0x7FFFFFFFL).coerceAtLeast(1L).also { v -> it[KEY_LIBRE3_ACCOUNT_ID] = v }
        }
        return id
    }

    suspend fun saveLibre3AccountId(id: Long) = dataStore.edit { it[KEY_LIBRE3_ACCOUNT_ID] = id and 0xFFFFFFFFL }

    /** Esquece o sensor Libre 3 configurado (o ID de conta fica: serve para o próximo sensor). */
    suspend fun clearLibre3Sensor() = dataStore.edit {
        it.remove(KEY_LIBRE3_SERIAL)
        it.remove(KEY_LIBRE3_PATCH_INFO)
        it.remove(KEY_LIBRE3_SAVED_AUTH)
        it.remove(KEY_LIBRE3_SENSOR_START)
        it.remove(KEY_LIBRE3_BLE_ADDRESS)
        it.remove(KEY_LIBRE3_PIN)
        it.remove(KEY_LIBRE3_LINGO_VERSION)
        it.remove(KEY_LIBRE3_MAC)
        it.remove(KEY_LIBRE3_STREAMING_VALID)
        it.remove(KEY_LIBRE3_WARMUP_MIN)
        it.remove(KEY_LIBRE3_WEAR_MIN)
        it.remove(KEY_LIBRE3_LAST_LIFECOUNT)
        it.remove(KEY_LIBRE3_LAST_HISTORIC)
        it.remove(KEY_LIBRE3_LAST_EVENT)
    }

    /** Salva o fator de calibração da glicemia (recalculável ao longo da vida do sensor). */
    suspend fun saveSibionicsCalFactor(factor: Double) =
        dataStore.edit { it[KEY_SIBIONICS_CAL_FACTOR] = factor }

    // ── Accu-Chek SmartGuide ───────────────────────────────────────────────────

    /** Endereço do aparelho pareado (o endereço anunciado muda; o do pareamento não). */
    suspend fun saveAccuChekMac(mac: String) =
        dataStore.edit { it[KEY_ACCUCHEK_MAC] = mac }

    /** Serial da embalagem — o sensor anuncia como `AC-<serial>`. */
    suspend fun saveAccuChekSerial(serial: String) =
        dataStore.edit { it[KEY_ACCUCHEK_SERIAL] = serial }

    suspend fun saveAccuChekPin(pin: String) =
        dataStore.edit { it[KEY_ACCUCHEK_PIN] = pin }

    suspend fun saveAccuChekLastMinute(minute: Int) =
        dataStore.edit { it[KEY_ACCUCHEK_LAST_MINUTE] = minute }

    suspend fun saveAccuChekStartMs(startMs: Long) =
        dataStore.edit { it[KEY_ACCUCHEK_START_MS] = startMs }

    /**
     * Novo sensor configurado: grava serial/PIN e zera endereço, cursor e início do anterior.
     * Também apaga a chave do driver antigo.
     */
    suspend fun setAccuChekSensor(serial: String, pin: String) = dataStore.edit {
        it[KEY_ACCUCHEK_SERIAL] = serial
        it[KEY_ACCUCHEK_PIN] = pin
        it.remove(KEY_ACCUCHEK_MAC)
        it.remove(KEY_ACCUCHEK_LAST_MINUTE)
        it.remove(KEY_ACCUCHEK_START_MS)
        it.remove(KEY_ACCUCHEK_LAST_SEQUENCE_OLD)
    }

    /** Esquece o sensor Accu-Chek configurado (não desfaz o pareamento no Android). */
    suspend fun clearAccuChekSensor() = dataStore.edit {
        it.remove(KEY_ACCUCHEK_MAC)
        it.remove(KEY_ACCUCHEK_SERIAL)
        it.remove(KEY_ACCUCHEK_PIN)
        it.remove(KEY_ACCUCHEK_LAST_MINUTE)
        it.remove(KEY_ACCUCHEK_START_MS)
        it.remove(KEY_ACCUCHEK_LAST_SEQUENCE_OLD)
    }

    // ── Smart 2.0 (MedLevensohn) ───────────────────────────────────────────────

    /**
     * Salva o sensor (serial dos 10 últimos caracteres do nome BLE + endereço). Sensor diferente do
     * salvo zera chave-mestra, início e cursor; a chave de sessão antiga é sempre apagada.
     */
    suspend fun saveMedLevensohnSensor(serial: String, mac: String) = dataStore.edit {
        val isNewSensor = it[KEY_MEDLEVENSOHN_SERIAL] != serial
        it[KEY_MEDLEVENSOHN_SERIAL] = serial
        it[KEY_MEDLEVENSOHN_MAC] = mac
        it.remove(KEY_MEDLEVENSOHN_SESSION_KEY)
        if (isNewSensor) {
            it.remove(KEY_MEDLEVENSOHN_MASTER_KEY)
            it.remove(KEY_MEDLEVENSOHN_START_SEC)
            it.remove(KEY_MEDLEVENSOHN_CLOCK_OFFSET)
            it.remove(KEY_MEDLEVENSOHN_LAST_ID)
            it.remove(KEY_MEDLEVENSOHN_HAS_TIME)
        }
    }

    /** Chave-mestra recebida em f001 ("" = esquecer). */
    suspend fun saveMedLevensohnMasterKey(masterKeyHex: String) = dataStore.edit {
        if (masterKeyHex.isBlank()) it.remove(KEY_MEDLEVENSOHN_MASTER_KEY) else it[KEY_MEDLEVENSOHN_MASTER_KEY] = masterKeyHex
        it.remove(KEY_MEDLEVENSOHN_SESSION_KEY)
    }

    /** Estado que sobrevive entre conexões: início do sensor, último minuto gravado e se a hora é conhecida. */
    suspend fun saveMedLevensohnProgress(startSec: Long, lastId: Int, hasTime: Boolean) = dataStore.edit {
        it[KEY_MEDLEVENSOHN_START_SEC] = startSec
        it[KEY_MEDLEVENSOHN_LAST_ID] = lastId
        it[KEY_MEDLEVENSOHN_HAS_TIME] = hasTime
    }

    suspend fun saveMedLevensohnClockOffset(sec: Long) = dataStore.edit { it[KEY_MEDLEVENSOHN_CLOCK_OFFSET] = sec }

    /** Esquece o sensor Smart 2.0 configurado. */
    suspend fun clearMedLevensohnSensor() = dataStore.edit {
        it.remove(KEY_MEDLEVENSOHN_SERIAL)
        it.remove(KEY_MEDLEVENSOHN_MAC)
        it.remove(KEY_MEDLEVENSOHN_SESSION_KEY)
        it.remove(KEY_MEDLEVENSOHN_MASTER_KEY)
        it.remove(KEY_MEDLEVENSOHN_START_SEC)
        it.remove(KEY_MEDLEVENSOHN_LAST_ID)
        it.remove(KEY_MEDLEVENSOHN_HAS_TIME)
        it.remove(KEY_MEDLEVENSOHN_CLOCK_OFFSET)
    }

    // ── Dexcom G6 ──────────────────────────────────────────────────────────────

    /** Salva o Transmitter ID digitado pelo usuário (6 caracteres impressos no transmissor). */
    suspend fun saveDexcomG6TransmitterId(transmitterId: String) =
        dataStore.edit { it[KEY_DEXCOM_G6_TRANSMITTER_ID] = transmitterId }

    /** Salva o MAC do transmissor encontrado por scan. */
    suspend fun saveDexcomG6Mac(mac: String) =
        dataStore.edit { it[KEY_DEXCOM_G6_MAC] = mac }

    suspend fun saveDexcomG6TxStartMs(ms: Long) = dataStore.edit { it[KEY_DEXCOM_G6_TX_START] = ms }
    suspend fun saveDexcomG6LastReadingMs(ms: Long) = dataStore.edit { it[KEY_DEXCOM_G6_LAST_READING] = ms }

    /**
     * Transmitter ID digitado no assistente: o endereço é procurado de novo, e o relógio só vale para o mesmo ID.
     */
    suspend fun setDexcomG6Transmitter(transmitterId: String) = dataStore.edit {
        it.remove(KEY_DEXCOM_G6_MAC)
        if (it[KEY_DEXCOM_G6_TRANSMITTER_ID] == transmitterId) return@edit
        it[KEY_DEXCOM_G6_TRANSMITTER_ID] = transmitterId
        it.remove(KEY_DEXCOM_G6_TX_START)
    }

    /** Esquece o transmissor Dexcom G6 configurado. */
    suspend fun clearDexcomG6Sensor() = dataStore.edit {
        it.remove(KEY_DEXCOM_G6_TRANSMITTER_ID)
        it.remove(KEY_DEXCOM_G6_MAC)
        it.remove(KEY_DEXCOM_G6_TX_START)
        it.remove(KEY_DEXCOM_G6_LAST_READING)
    }

    // ── Pushover ──────────────────────────────────────────────────────────────
    suspend fun savePushover(enabled: Boolean, userKey: String, zonesJson: String) {
        saveSecret(SECRET_PUSHOVER, userKey.trim())
        dataStore.edit {
            it[KEY_PUSHOVER_ENABLED]    = enabled
            it[KEY_PUSHOVER_ZONES_JSON] = zonesJson
        }
    }

    // ── Avisar seguidores ─────────────────────────────────────────────────────
    suspend fun saveNotifyFollowers(enabled: Boolean, followerIdsJson: String) = dataStore.edit {
        it[KEY_NOTIFY_FOLLOWERS_ENABLED]  = enabled
        it[KEY_NOTIFY_FOLLOWERS_IDS_JSON] = followerIdsJson
    }

    suspend fun clearSession() {
        withContext(Dispatchers.IO) {
            synchronized(sessionLock) {
                securePrefs.edit()
                    .remove(SECURE_KEY_ACCESS_TOKEN)
                    .remove(SECURE_KEY_REFRESH_TOKEN)
                    .remove(SECURE_KEY_ACCESS_EXPIRES_AT)
                    .remove(SECURE_KEY_PENDING_REFRESH_REQUEST_ID)
                    .commit()
                securePrefs.settled()
            }
        }
        dataStore.edit { forgetSession(it) }
    }

    /** O que valia só para a sessão que acabou. */
    private fun forgetSession(it: MutablePreferences) {
        it.remove(KEY_MY_ROLES)
        it.remove(KEY_FOLLOWED_LAST_READING)
        it.remove(KEY_ACTIVE_FOLLOWED_PATIENT_ID)
        it.remove(KEY_ACTIVE_FOLLOWED_PATIENT_NAME)
        it.remove(KEY_LOCAL_ONLY_MODE)
        it.remove(KEY_CLOUD_SYNC_STATE)
        it.remove(KEY_CLOUD_STOPPED_AT)
        it.remove(KEY_DIARY_CLOUD_BLOCKED_UNTIL)
        it.remove(KEY_DIARY_LAST_PULL_MS)
        it.remove(KEY_DIARY_LAST_FULL_PULL_MS)
        it.remove(KEY_CLOUD_SYNC_CHECKED_AT)
    }

    /** De qual conta são os números de projeto dos visores salvos aqui ("" = ainda não anotado). */
    val watchFaceOwner: Flow<String> = dataStore.data.safeMap("") { it[KEY_WATCHFACE_OWNER] ?: "" }
    suspend fun saveWatchFaceOwner(email: String) = dataStore.edit { it[KEY_WATCHFACE_OWNER] = email }

    /** Pulseiras que ainda mostram o número de quem saiu e precisam receber o visor sem leitura. */
    val bandsToBlank: Flow<Set<String>> = dataStore.data.safeMap(emptySet()) { it[KEY_BANDS_TO_BLANK] ?: emptySet() }
    suspend fun markBandsToBlank() = dataStore.edit { it[KEY_BANDS_TO_BLANK] = setOf(BAND_HUAMI, BAND_XIAOMI) }
    suspend fun bandRefreshed(band: String) {
        if (band in bandsToBlank.first()) dataStore.edit { it[KEY_BANDS_TO_BLANK] = it[KEY_BANDS_TO_BLANK].orEmpty() - band }
    }

    // ── Backup ────────────────────────────────────────────────────────────────

    suspend fun toJsonString(): String {
        val p = dataStore.data.first()
        val o = JSONObject()
        o.put("version", 2)
        // Conexão (sem tokens por segurança)
        o.put("base_url",                  p[KEY_BASE_URL]              ?: "")
        // Display
        o.put("polling_interval_minutes",  p[KEY_POLLING_INTERVAL]      ?: 3)
        o.put("glucose_unit",              p[KEY_GLUCOSE_UNIT]          ?: "MG_DL")
        o.put("theme_mode",                p[KEY_THEME_MODE]            ?: "SYSTEM")
        o.put("graph_theme_mode",          p[KEY_GRAPH_THEME]           ?: GraphTheme.FOLLOW_APP)
        o.put("glucose_display_mode",      p[KEY_GLUCOSE_DISPLAY_MODE]  ?: "CONFIRMED_ONLY")
        o.put("time_format",               p[KEY_TIME_FORMAT]           ?: "H24")
        // Faixas
        val limits = limits(p)
        o.put("threshold_urgent_low",      limits.urgentLow)
        o.put("threshold_low",             limits.low)
        o.put("threshold_high",            limits.high)
        o.put("threshold_urgent_high",     limits.urgentHigh)
        // Preditivo + re-alarme
        o.put("predictive_enabled",        p[KEY_PREDICTIVE_ENABLED]    ?: true)
        o.put("predictive_minutes",        p[KEY_PREDICTIVE_MINUTES]    ?: 15)
        o.put("realarm_enabled",           p[KEY_REALARM_ENABLED]       ?: false)
        o.put("realarm_interval",          p[KEY_REALARM_INTERVAL]      ?: 5)
        o.put("alert_after_snooze",        p[KEY_ALERT_AFTER_SNOOZE]    ?: true)
        o.put("keep_low_alarm_no_signal",  p[KEY_KEEP_LOW_NO_SIGNAL]    ?: true)
        // TTS + silêncio noturno
        o.put("tts_enabled",               p[KEY_TTS_ENABLED]           ?: false)
        o.put("quiet_period_enabled",      p[KEY_QUIET_PERIOD_ENABLED]  ?: false)
        o.put("quiet_start_hour",          p[KEY_QUIET_START_HOUR]      ?: 23)
        o.put("quiet_end_hour",            p[KEY_QUIET_END_HOUR]        ?: 7)
        // Alerta por ligação
        o.put("call_alert_enabled",        p[KEY_CALL_ALERT_ENABLED]    ?: false)
        o.put("call_alert_phone",          p[KEY_CALL_ALERT_PHONE]      ?: "")
        o.put("call_alert_delay",          p[KEY_CALL_ALERT_DELAY]      ?: 5)
        // SMS
        o.put("sms_alert_enabled",         p[KEY_SMS_ALERT_ENABLED]     ?: false)
        o.put("sms_contact",               p[KEY_SMS_CONTACT]           ?: "")
        o.put("sms_message",               p[KEY_SMS_MESSAGE]           ?: "")
        // Dados + gráficos + logs
        o.put("data_retention_days",       p[KEY_DATA_RETENTION_DAYS]   ?: 100)
        o.put("home_graph_hours",          p[KEY_HOME_GRAPH_HOURS]      ?: 3)
        o.put("chart_range_hours",         p[KEY_CHART_RANGE_HOURS]     ?: 3)
        o.put("widget_graph_hours",        p[KEY_WIDGET_GRAPH_HOURS]    ?: 3)
        o.put("notif_graph_hours",         p[KEY_NOTIF_GRAPH_HOURS]     ?: 3)
        o.put("logs_enabled",              p[KEY_LOGS_ENABLED]          ?: false)
        // Android Auto
        o.put("auto_show_graph",           p[KEY_AUTO_SHOW_GRAPH]       ?: false)
        o.put("auto_graph_hours",          p[KEY_AUTO_GRAPH_HOURS]      ?: 3)
        o.put("auto_graph_theme",          p[KEY_AUTO_GRAPH_THEME]      ?: "AUTO")
        o.put("smart_meal_prompt",         p[KEY_SMART_MEAL_PROMPT]     ?: false)
        o.put("notif_quick_add",           p[KEY_NOTIF_QUICK_ADD]       ?: true)
        o.put("aaps_queue_notify",         p[KEY_AAPS_QUEUE_NOTIFY]     ?: true)
        o.put("notif_live_update",         p[KEY_NOTIF_LIVE_UPDATE]     ?: false)
        o.put("home_show_stats",           p[KEY_HOME_SHOW_STATS]       ?: true)
        o.put("home_show_diary",           p[KEY_HOME_SHOW_DIARY]       ?: true)
        p[KEY_FLOATING_CONFIG]?.let { o.put("floating_config", it) }
        p[KEY_BEDSIDE_CONFIG]?.let { o.put("bedside_config", it) }
        p[KEY_THERAPY_PROFILE]?.let { o.put("therapy_profile", it) }
        p[KEY_SMOOTHING]?.let { o.put("smoothing_method", it) }
        // Perfil do paciente (Plano 24)
        o.put("profile_target_low", p[KEY_TARGET_LOW] ?: 70f)
        o.put("profile_target_high", p[KEY_TARGET_HIGH] ?: 180f)
        p[KEY_PROFILE_DISPLAY_NAME]?.let { o.put("profile_display_name", it) }
        p[KEY_REPORT_PATIENT_NAME]?.let { o.put("report_patient_name", it) }
        p[KEY_PROFILE_DIABETES_TYPE]?.let { o.put("profile_diabetes_type", it) }
        p[KEY_PROFILE_DIAGNOSIS_YEAR]?.let { o.put("profile_diagnosis_year", it) }
        o.put("profile_wake_min", p[KEY_PROFILE_WAKE_MIN] ?: 390)
        o.put("profile_breakfast_min", p[KEY_PROFILE_BREAKFAST_MIN] ?: 420)
        o.put("profile_lunch_min", p[KEY_PROFILE_LUNCH_MIN] ?: 750)
        o.put("profile_dinner_min", p[KEY_PROFILE_DINNER_MIN] ?: 1170)
        o.put("profile_bed_min", p[KEY_PROFILE_BED_MIN] ?: 1380)
        o.put("profile_post_meal_hours", p[KEY_PROFILE_POST_MEAL_HOURS] ?: 2)
        o.put("calendar_color_by_mean", p[KEY_CALENDAR_COLOR_BY_MEAN] ?: false)
        // Toggles de alerta (21 chaves)
        val alertZones = listOf(GlucoseZone.URGENT_LOW, GlucoseZone.LOW, GlucoseZone.HIGH,
            GlucoseZone.URGENT_HIGH, GlucoseZone.STALE, GlucoseZone.QUICK_DROP)
        val alertObj = JSONObject()
        for (zone in alertZones) {
            for (type in AlertType.entries) {
                val key = "alert_${type.name.lowercase()}_${zone.name.lowercase()}"
                alertObj.put(key, p[alertKey(zone, type)] ?: defaultAlertEnabled(zone, type))
            }
        }
        o.put("alert_toggles", alertObj)
        return o.toString(2)
    }

    /** Confere o backup inteiro sem gravar nada. Lança [InvalidBackup] ou o erro do JSON se algo nele não serve. */
    suspend fun checkBackup(json: String) = applyBackup(dataStore.data.first().toMutablePreferences(), JSONObject(json))

    /** Tudo ou nada: com um valor que não serve, nenhum ajuste muda. */
    suspend fun fromJsonString(json: String) {
        val o = JSONObject(json)
        dataStore.edit { applyBackup(it, o) }
    }

    private fun applyBackup(p: MutablePreferences, o: JSONObject) {
        // O endereço do servidor é um só. O do arquivo não é aceito: um backup antigo deixaria o app
        // sem conta, e um adulterado mandaria o acesso e as glicemias para outro lugar.
        if (o.has("polling_interval_minutes"))  p[KEY_POLLING_INTERVAL]      = o.getInt("polling_interval_minutes")
        if (o.has("glucose_unit"))              p[KEY_GLUCOSE_UNIT]          = o.getString("glucose_unit")
        if (o.has("theme_mode"))                p[KEY_THEME_MODE]            = o.getString("theme_mode")
        if (o.has("graph_theme_mode"))           p[KEY_GRAPH_THEME]           = o.getString("graph_theme_mode")
        if (o.has("glucose_display_mode"))      p[KEY_GLUCOSE_DISPLAY_MODE]  = o.getString("glucose_display_mode")
        if (o.has("time_format"))               p[KEY_TIME_FORMAT]           = o.getString("time_format")
        if (o.has("threshold_urgent_low"))      p[KEY_THRESHOLD_URGENT_LOW]  = o.getDouble("threshold_urgent_low").toFloat()
        if (o.has("threshold_low"))             p[KEY_THRESHOLD_LOW]         = o.getDouble("threshold_low").toFloat()
        if (o.has("threshold_high"))            p[KEY_THRESHOLD_HIGH]        = o.getDouble("threshold_high").toFloat()
        if (o.has("threshold_urgent_high"))     p[KEY_THRESHOLD_URGENT_HIGH] = o.getDouble("threshold_urgent_high").toFloat()
        if (o.has("predictive_enabled"))        p[KEY_PREDICTIVE_ENABLED]    = o.getBoolean("predictive_enabled")
        if (o.has("predictive_minutes"))        p[KEY_PREDICTIVE_MINUTES]    = o.getInt("predictive_minutes")
        if (o.has("realarm_enabled"))           p[KEY_REALARM_ENABLED]       = o.getBoolean("realarm_enabled")
        if (o.has("realarm_interval"))          p[KEY_REALARM_INTERVAL]      = o.getInt("realarm_interval")
        if (o.has("alert_after_snooze"))        p[KEY_ALERT_AFTER_SNOOZE]    = o.getBoolean("alert_after_snooze")
        if (o.has("keep_low_alarm_no_signal"))  p[KEY_KEEP_LOW_NO_SIGNAL]    = o.getBoolean("keep_low_alarm_no_signal")
        if (o.has("tts_enabled"))               p[KEY_TTS_ENABLED]           = o.getBoolean("tts_enabled")
        if (o.has("quiet_period_enabled"))      p[KEY_QUIET_PERIOD_ENABLED]  = o.getBoolean("quiet_period_enabled")
        if (o.has("quiet_start_hour"))          p[KEY_QUIET_START_HOUR]      = o.getInt("quiet_start_hour")
        if (o.has("quiet_end_hour"))            p[KEY_QUIET_END_HOUR]        = o.getInt("quiet_end_hour")
        if (o.has("call_alert_enabled"))        p[KEY_CALL_ALERT_ENABLED]    = o.getBoolean("call_alert_enabled")
        if (o.has("call_alert_phone"))          p[KEY_CALL_ALERT_PHONE]      = o.getString("call_alert_phone")
        if (o.has("call_alert_delay"))          p[KEY_CALL_ALERT_DELAY]      = o.getInt("call_alert_delay")
        if (o.has("sms_alert_enabled"))         p[KEY_SMS_ALERT_ENABLED]     = o.getBoolean("sms_alert_enabled")
        if (o.has("sms_contact"))               p[KEY_SMS_CONTACT]           = o.getString("sms_contact")
        if (o.has("sms_message"))               p[KEY_SMS_MESSAGE]           = o.getString("sms_message")
        // Guardar menos dias que hoje apagaria leituras que podem existir só aqui: espera os 7 dias.
        if (o.has("data_retention_days")) o.getInt("data_retention_days").takeIf { it == -1 || it > 0 }
            ?.takeIf { it != (p[KEY_DATA_RETENTION_DAYS] ?: 100) }?.let { applyRetention(p, it) }
        if (o.has("home_graph_hours"))          p[KEY_HOME_GRAPH_HOURS]      = o.getInt("home_graph_hours")
        if (o.has("chart_range_hours"))         p[KEY_CHART_RANGE_HOURS]     = o.getInt("chart_range_hours")
        if (o.has("widget_graph_hours"))        p[KEY_WIDGET_GRAPH_HOURS]    = o.getInt("widget_graph_hours")
        if (o.has("notif_graph_hours"))         p[KEY_NOTIF_GRAPH_HOURS]     = o.getInt("notif_graph_hours")
        if (o.has("logs_enabled"))              p[KEY_LOGS_ENABLED]          = o.getBoolean("logs_enabled")
        if (o.has("auto_show_graph"))           p[KEY_AUTO_SHOW_GRAPH]       = o.getBoolean("auto_show_graph")
        if (o.has("auto_graph_hours"))          p[KEY_AUTO_GRAPH_HOURS]      = o.getInt("auto_graph_hours")
        if (o.has("auto_graph_theme"))          p[KEY_AUTO_GRAPH_THEME]      = o.getString("auto_graph_theme")
        if (o.has("smart_meal_prompt"))         p[KEY_SMART_MEAL_PROMPT]     = o.getBoolean("smart_meal_prompt")
        if (o.has("notif_quick_add"))           p[KEY_NOTIF_QUICK_ADD]       = o.getBoolean("notif_quick_add")
        if (o.has("aaps_queue_notify"))         p[KEY_AAPS_QUEUE_NOTIFY]     = o.getBoolean("aaps_queue_notify")
        if (o.has("notif_live_update"))         p[KEY_NOTIF_LIVE_UPDATE]     = o.getBoolean("notif_live_update")
        if (o.has("home_show_stats"))           p[KEY_HOME_SHOW_STATS]       = o.getBoolean("home_show_stats")
        if (o.has("home_show_diary"))           p[KEY_HOME_SHOW_DIARY]       = o.getBoolean("home_show_diary")
        // Perfil terapêutico vai no backup; a chave dos recursos de dose e o aceite do aviso NÃO
        // (no outro celular a pessoa lê o aviso e liga de novo).
        if (o.has("therapy_profile")) com.gluview.therapy.ProfileCodec.decode(o.getString("therapy_profile"))
            ?.let { p[KEY_THERAPY_PROFILE] = com.gluview.therapy.ProfileCodec.encode(it) }
        // Suavização vai no backup; calibração não (é por sensor, e o sensor é outro).
        if (o.has("smoothing_method")) p[KEY_SMOOTHING] = o.getString("smoothing_method")
        // Janela flutuante: volta DESLIGADA no outro celular (a permissão de sobrepor não vem
        // junto no backup; quem quiser liga de novo e concede ali).
        if (o.has("floating_config")) p[KEY_FLOATING_CONFIG] =
            com.gluview.app.overlay.FloatingConfig.decode(o.getString("floating_config")).copy(enabled = false).encode()
        // Modo cabeceira: "abrir sozinho" volta desligado (depende da permissão de sobrepor) e a
        // fonte volta a automática (o par do espelho é deste celular).
        if (o.has("bedside_config")) p[KEY_BEDSIDE_CONFIG] = com.gluview.app.bedside.BedsideConfig
            .decode(o.getString("bedside_config")).copy(autoOpenOnCharge = false, returnAfterRestart = false,
                source = com.gluview.app.bedside.BedsideConfig.SOURCE_AUTO).encode()
        if (o.has("profile_target_low")) p[KEY_TARGET_LOW] = o.getDouble("profile_target_low").toFloat()
        if (o.has("profile_target_high")) p[KEY_TARGET_HIGH] = o.getDouble("profile_target_high").toFloat()
        if (o.has("profile_display_name")) p[KEY_PROFILE_DISPLAY_NAME] = o.getString("profile_display_name")
        if (o.has("report_patient_name")) p[KEY_REPORT_PATIENT_NAME] = o.getString("report_patient_name")
        if (o.has("profile_diabetes_type")) p[KEY_PROFILE_DIABETES_TYPE] = o.getString("profile_diabetes_type")
        if (o.has("profile_diagnosis_year")) p[KEY_PROFILE_DIAGNOSIS_YEAR] = o.getInt("profile_diagnosis_year")
        if (o.has("profile_wake_min")) p[KEY_PROFILE_WAKE_MIN] = o.getInt("profile_wake_min")
        if (o.has("profile_breakfast_min")) p[KEY_PROFILE_BREAKFAST_MIN] = o.getInt("profile_breakfast_min")
        if (o.has("profile_lunch_min")) p[KEY_PROFILE_LUNCH_MIN] = o.getInt("profile_lunch_min")
        if (o.has("profile_dinner_min")) p[KEY_PROFILE_DINNER_MIN] = o.getInt("profile_dinner_min")
        if (o.has("profile_bed_min")) p[KEY_PROFILE_BED_MIN] = o.getInt("profile_bed_min")
        if (o.has("profile_post_meal_hours")) p[KEY_PROFILE_POST_MEAL_HOURS] = o.getInt("profile_post_meal_hours")
        if (o.has("calendar_color_by_mean")) p[KEY_CALENDAR_COLOR_BY_MEAN] = o.getBoolean("calendar_color_by_mean")
        // Toggles de alerta
        if (o.has("alert_toggles")) {
            val at = o.getJSONObject("alert_toggles")
            val alertZones = listOf(GlucoseZone.URGENT_LOW, GlucoseZone.LOW, GlucoseZone.HIGH,
                GlucoseZone.URGENT_HIGH, GlucoseZone.STALE, GlucoseZone.QUICK_DROP)
            for (zone in alertZones) {
                for (type in AlertType.entries) {
                    val key = "alert_${type.name.lowercase()}_${zone.name.lowercase()}"
                    if (at.has(key)) p[alertKey(zone, type)] = at.getBoolean(key)
                }
            }
            // Alertas vindos de outro ajuste: a ciência dada aqui não vale para eles.
            p.remove(KEY_URGENT_LOW_OFF_ACK)
        }
        SettingsBackupCheck.requireValid(o, p[KEY_THRESHOLD_URGENT_LOW], p[KEY_THRESHOLD_LOW], p[KEY_THRESHOLD_HIGH], p[KEY_THRESHOLD_URGENT_HIGH])
    }

    // ── Android Auto — gráfico ────────────────────────────────────────────────
    suspend fun saveAutoShowGraph(enabled: Boolean) = dataStore.edit { it[KEY_AUTO_SHOW_GRAPH] = enabled }
    suspend fun saveAutoGraphHours(hours: Int)      = dataStore.edit { it[KEY_AUTO_GRAPH_HOURS] = hours.coerceIn(1, 6) }
    suspend fun saveAutoGraphTheme(theme: String)   = dataStore.edit { it[KEY_AUTO_GRAPH_THEME] = theme }

    // ── IFTTT Webhooks ────────────────────────────────────────────────────────
    suspend fun saveIftttEnabled(enabled: Boolean) = dataStore.edit { it[KEY_IFTTT_ENABLED] = enabled }
    suspend fun saveIftttApiKey(key: String)        = saveSecret(SECRET_IFTTT, key)
    suspend fun saveIftttEventPrefix(prefix: String) = dataStore.edit { it[KEY_IFTTT_EVENT_PREFIX] = prefix }
    suspend fun setIftttZoneEnabled(zone: GlucoseZone, enabled: Boolean) =
        dataStore.edit { it[iftttZoneKey(zone)] = enabled }
    suspend fun setIftttPredictiveEnabled(enabled: Boolean) =
        dataStore.edit { it[KEY_IFTTT_ZONE_PREDICTIVE] = enabled }
}

/**
 * Idioma do aparelho (não o do app): Resources.getSystem() não é afetado pelo
 * AppCompatDelegate.setApplicationLocales, então reflete o idioma escolhido no celular.
 */
internal fun deviceLanguage(): String =
    com.gluview.app.util.appLanguageFor(android.content.res.Resources.getSystem().configuration.locales[0]?.language)

/** O que o GluView troca com o Health Connect (plano 17, Fase 3). Tudo começa desligado. */
data class HealthConnectToggles(
    val writeGlucose: Boolean = false,
    val readGlucose: Boolean = false,
    val readExercise: Boolean = false,
    val readSleep: Boolean = false,
    val readCycle: Boolean = false,
    val writeNutrition: Boolean = false,
    val readNutrition: Boolean = false,
    /** Passos e calorias ativas de hoje na Home (lidos só com o app aberto). */
    val readActivity: Boolean = false
) {
    val any: Boolean get() = writeGlucose || readGlucose || readExercise || readSleep || readCycle || writeNutrition || readNutrition || readActivity
    val anyRead: Boolean get() = readGlucose || readExercise || readSleep || readCycle || readNutrition || readActivity
    /** Leituras que o worker faz com o app fechado (passos/calorias não entram). */
    val anyBackgroundRead: Boolean get() = readGlucose || readExercise || readSleep || readCycle || readNutrition
}
