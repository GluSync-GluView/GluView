package com.gluview.app.data.datastore

import androidx.datastore.preferences.core.*
import com.gluview.app.alert.AlertType
import com.gluview.app.domain.model.GlucoseZone

/**
 * Nomes e padrões de tudo que o app guarda no DataStore. Herdado pelo companion de [AppPreferences]:
 * o resto do código continua escrevendo `AppPreferences.KEY_...`.
 *
 * O texto de cada chave é o que está gravado no celular de quem já usa o app: mudar um deles faz a
 * pessoa perder aquele ajuste.
 */
abstract class AppPreferenceKeys internal constructor() {
    // ── Conexão / Conta ───────────────────────────────────────────────────
    val KEY_BASE_URL              = stringPreferencesKey("base_url")
    val KEY_USER_EMAIL            = stringPreferencesKey("user_email")
    // Pedido de acesso ao app ainda sem decisão — ID devolvido por POST /access-requests,
    // salvo aqui (antes só vivia em LoginUiState, perdido ao fechar o app) pra dar pra
    // consultar o status depois (AccessRequestStatusScreen). Limpo quando o pedido é decidido
    // (a pessoa já loga normal a partir daí) ou quando uma nova candidatura é criada.
    val KEY_PENDING_APP_ACCESS_REQUEST_ID = stringPreferencesKey("pending_app_access_request_id")

    // ── Display ───────────────────────────────────────────────────────────
    val KEY_POLLING_INTERVAL      = intPreferencesKey("polling_interval_minutes")
    val KEY_GLUCOSE_UNIT          = stringPreferencesKey("glucose_unit")
    val KEY_THEME_MODE            = stringPreferencesKey("theme_mode")
    // Tema do gráfico (Home/widgets/notificação) — separado do tema geral do app; ver GraphTheme.
    val KEY_GRAPH_THEME           = stringPreferencesKey("graph_theme_mode")
    // Modos de leitura Sibionics: ALL / CONFIRMED_ONLY / ALL_WITH_MARKERS — ver GlucoseDisplayMode.
    val KEY_GLUCOSE_DISPLAY_MODE  = stringPreferencesKey("glucose_display_mode")
    // Formato do horário da medição (Home/widgets/Mi Band) — "H24" (padrão) ou "H12" (AM/PM). Ver TimeFormat.
    val KEY_TIME_FORMAT           = stringPreferencesKey("time_format")

    // ── Faixas ────────────────────────────────────────────────────────────
    val KEY_THRESHOLD_URGENT_LOW  = floatPreferencesKey("threshold_urgent_low")
    val KEY_THRESHOLD_LOW         = floatPreferencesKey("threshold_low")
    val KEY_THRESHOLD_HIGH        = floatPreferencesKey("threshold_high")
    val KEY_THRESHOLD_URGENT_HIGH = floatPreferencesKey("threshold_urgent_high")

    // ── S13 — Alert toggles (gerados por zona + tipo) ─────────────────────
    fun alertKey(zone: GlucoseZone, type: AlertType) =
        booleanPreferencesKey("alert_${type.name.lowercase()}_${zone.name.lowercase()}")

    fun defaultAlertEnabled(zone: GlucoseZone, type: AlertType): Boolean = when {
        // PT-5: "vibrar no Não Perturbe" nasce desligado — sem mudar o que já acontecia (a
        // faixa que respeita o DND fica muda) até a pessoa escolher.
        type == AlertType.DND_VIBRATE -> false
        else -> defaultZoneAlertEnabled(zone, type)
    }

    private fun defaultZoneAlertEnabled(zone: GlucoseZone, type: AlertType): Boolean = when (zone) {
        GlucoseZone.URGENT_LOW  -> true
        GlucoseZone.LOW         -> type == AlertType.NOTIFICATION
        GlucoseZone.HIGH        -> type == AlertType.NOTIFICATION
        GlucoseZone.URGENT_HIGH -> type != AlertType.DND
        GlucoseZone.STALE       -> type == AlertType.NOTIFICATION
        GlucoseZone.QUICK_DROP  -> type != AlertType.DND
        else                    -> false
    }

    // ── S14 — Preditivo + re-alarme ───────────────────────────────────────
    val KEY_PREDICTIVE_ENABLED    = booleanPreferencesKey("predictive_enabled")
    val KEY_PREDICTIVE_MINUTES    = intPreferencesKey("predictive_threshold_minutes")
    val KEY_REALARM_ENABLED       = booleanPreferencesKey("realarm_enabled")
    val KEY_REALARM_INTERVAL      = intPreferencesKey("realarm_interval_minutes")
    // Auditoria 24/12/2026: cada comportamento de alarme tem a sua chave, para quem não quer.
    val KEY_ALERT_AFTER_SNOOZE    = booleanPreferencesKey("alert_after_snooze")
    val KEY_KEEP_LOW_NO_SIGNAL    = booleanPreferencesKey("keep_low_alarm_without_signal")

    // ── S15 — TTS + silêncio noturno ──────────────────────────────────────
    val KEY_TTS_ENABLED           = booleanPreferencesKey("tts_enabled")
    val KEY_QUIET_PERIOD_ENABLED  = booleanPreferencesKey("quiet_period_enabled")
    val KEY_QUIET_START_HOUR      = intPreferencesKey("quiet_start_hour")
    val KEY_QUIET_END_HOUR        = intPreferencesKey("quiet_end_hour")

    // ── S16 — Alerta por ligação ──────────────────────────────────────────
    val KEY_CALL_ALERT_ENABLED    = booleanPreferencesKey("call_alert_enabled")
    val KEY_CALL_ALERT_PHONE      = stringPreferencesKey("call_alert_phone")
    val KEY_CALL_ALERT_DELAY      = intPreferencesKey("call_alert_delay_minutes")

    // ── S17 — SMS emergência ──────────────────────────────────────────────
    val KEY_SMS_ALERT_ENABLED     = booleanPreferencesKey("sms_alert_enabled")
    val KEY_SMS_CONTACT           = stringPreferencesKey("sms_contact")
    val KEY_SMS_MESSAGE           = stringPreferencesKey("sms_message")

    // ── S29 — Retenção de dados local ─────────────────────────────────────
    val KEY_DATA_RETENTION_DAYS   = intPreferencesKey("data_retention_days")
    // Período de arrependimento (7 dias): redução de retenção fica pendente antes de
    // apagar dado de verdade. "0" em KEY_PENDING_RETENTION_AT_MS = nada pendente.
    val KEY_PENDING_RETENTION_DAYS  = intPreferencesKey("pending_retention_days")
    val KEY_PENDING_RETENTION_AT_MS = longPreferencesKey("pending_retention_at_ms")
    val KEY_LAST_CLEANUP_MS         = longPreferencesKey("last_cleanup_ms")

    // ── S35 — Onboarding (primeira execução) ──────────────────────────────
    val KEY_ONBOARDING_DONE       = booleanPreferencesKey("onboarding_done")

    // ── F7 — Termos de uso (aceite: versão + data + usuário) ───────────────
    val KEY_TERMS_VERSION         = intPreferencesKey("terms_accepted_version")
    val KEY_TERMS_ACCEPTED_AT     = longPreferencesKey("terms_accepted_at")
    val KEY_TERMS_ACCEPTED_EMAIL  = stringPreferencesKey("terms_accepted_email")
    val KEY_WATCHFACE_OWNER       = stringPreferencesKey("watchface_owner")
    val KEY_BANDS_TO_BLANK        = stringSetPreferencesKey("bands_to_blank")
    val KEY_TERMS_RECORDED_VERSION = intPreferencesKey("terms_recorded_version") // já registrado no GluSync

    // ── Gráficos — horas exibidas por contexto ────────────────────────────
    val KEY_HOME_GRAPH_HOURS      = intPreferencesKey("home_graph_hours")
    val KEY_CHART_RANGE_HOURS     = intPreferencesKey("chart_range_hours")
    val KEY_WIDGET_GRAPH_HOURS    = intPreferencesKey("widget_graph_hours")
    val KEY_NOTIF_GRAPH_HOURS     = intPreferencesKey("notif_graph_hours")

    // ── Diagnóstico — logs de homologação ─────────────────────────────────
    val KEY_LOGS_ENABLED          = booleanPreferencesKey("logs_enabled")

    // ── T85 — Passkeys (beta), default off. NÃO entra em clearSession(): a flag e as
    // passkeys cadastradas (servidor) têm que sobreviver ao logout, senão o botão de
    // login sem senha sumiria da tela toda vez que o usuário saísse da conta.
    val KEY_PASSKEYS_ENABLED      = booleanPreferencesKey("passkeys_enabled")

    // ── API Keys — integração com outros apps/serviços, default off ────────
    val KEY_API_KEYS_ENABLED      = booleanPreferencesKey("api_keys_enabled")

    // ── Background — isenção de bateria ───────────────────────────────────
    val KEY_BATTERY_OPT_ASKED     = booleanPreferencesKey("battery_opt_asked")

    // ── F6 — Acompanhamento: dedupe de notificações locais (convite recebido/aceito) ──
    val KEY_NOTIFIED_INVITES_RECEIVED = stringPreferencesKey("notified_invites_received")
    val KEY_NOTIFIED_INVITES_ACCEPTED = stringPreferencesKey("notified_invites_accepted")

    // ── Modo 100% local — sem GluSync, tudo no aparelho ─────────────────────
    val KEY_LOCAL_ONLY_MODE = booleanPreferencesKey("local_only_mode")
    // ADR-0030 — "agora não" da conta (só instalações antigas sem conta) e liberação da nuvem
    val KEY_ACCOUNT_PROMPT_POSTPONED_AT = longPreferencesKey("account_prompt_postponed_at")
    val KEY_CLOUD_SYNC_STATE            = stringPreferencesKey("cloud_sync_state")
    val KEY_CLOUD_SYNC_CHECKED_AT       = longPreferencesKey("cloud_sync_checked_at")
    // Plano 17 — diário e lembretes (GluView first; nuvem só com liberação).
    val KEY_DIARY_CLOUD_BLOCKED_UNTIL   = longPreferencesKey("diary_cloud_blocked_until")
    val KEY_DIARY_LAST_PULL_MS          = longPreferencesKey("diary_last_pull_ms")
    val KEY_DIARY_LAST_FULL_PULL_MS     = longPreferencesKey("diary_last_full_pull_ms")
    val KEY_DIARY_LAST_SYNC_MS          = longPreferencesKey("diary_last_sync_ms")
    val KEY_SMART_MEAL_PROMPT           = booleanPreferencesKey("smart_meal_prompt")
    val KEY_SMART_MEAL_PROMPT_LAST_AT   = longPreferencesKey("smart_meal_prompt_last_at")
    val KEY_NOTIF_QUICK_ADD             = booleanPreferencesKey("notif_quick_add")
    // PT-6: notificação fixa como Live Update (Android 16). Desligado por padrão: promovida, ela
    // perde o gráfico (o Android não promove notificação com layout próprio).
    val KEY_NOTIF_LIVE_UPDATE           = booleanPreferencesKey("notif_live_update")
    // Ajustes › Home (15/11/2026): o que aparece na tela inicial além da glicemia e do gráfico.
    val KEY_HOME_SHOW_STATS             = booleanPreferencesKey("home_show_stats")
    val KEY_HOME_SHOW_DIARY             = booleanPreferencesKey("home_show_diary")
    // Plano 21, F1: ajustes da janela flutuante de glicemia (FloatingConfig.encode()).
    val KEY_FLOATING_CONFIG             = stringPreferencesKey("floating_config")
    val KEY_BEDSIDE_CONFIG              = stringPreferencesKey("bedside_config")
    // Plano 21, F4: perfil terapêutico (ProfileCodec) e a chave geral dos recursos de dose
    // (calculadora/previsão), DESLIGADA por padrão; o aceite do aviso guarda a hora.
    val KEY_THERAPY_PROFILE             = stringPreferencesKey("therapy_profile")
    val KEY_DOSE_FEATURES               = booleanPreferencesKey("dose_features")
    val KEY_DOSE_INTRO_ACCEPTED_AT      = longPreferencesKey("dose_intro_accepted_at")
    // Plano 21, F3: calibração com glicemia capilar (desligada) e suavização da curva (OFF).
    val KEY_CALIBRATION_ENABLED         = booleanPreferencesKey("calibration_enabled")
    val KEY_CALIBRATION_PAIRS           = stringPreferencesKey("calibration_pairs")
    val KEY_SMOOTHING                   = stringPreferencesKey("smoothing_method")
    // PT-7 Fase A: envio local no formato do xDrip, só para os apps escolhidos.
    val KEY_LOCAL_BROADCAST_ENABLED     = booleanPreferencesKey("local_broadcast_enabled")
    val KEY_LOCAL_BROADCAST_PACKAGES    = stringSetPreferencesKey("local_broadcast_packages")
    // Broadcast do xDrip+ recebido: o app escolhido, a origem que ele declara e a nova, à espera de confirmação.
    val KEY_XDRIP_IN_APP                = stringPreferencesKey("xdrip_in_app")
    val KEY_XDRIP_IN_DECLARED           = stringPreferencesKey("xdrip_in_declared")
    val KEY_XDRIP_IN_CHANGED_TO         = stringPreferencesKey("xdrip_in_changed_to")
    // Plano 25, L1 — integração com o AndroidAPS deste celular (desligada por padrão).
    val KEY_AAPS_INTEGRATION            = booleanPreferencesKey("aaps_integration")
    val KEY_AAPS_LAST_STATUS            = stringPreferencesKey("aaps_last_status_json")
    val KEY_AAPS_LAST_HEARD             = longPreferencesKey("aaps_last_heard_ms")
    // A fila de registros por enviar ao AAPS (AapsOutbox) e o interruptor do aviso dela.
    val KEY_AAPS_OUTBOX                 = stringPreferencesKey("aaps_outbox")
    val KEY_AAPS_QUEUE_NOTIFY           = booleanPreferencesKey("aaps_queue_notify")
    // Plano 17, Fase 3 — Health Connect (tudo desligado por padrão; cada tipo liga separado).
    val KEY_HC_WRITE_GLUCOSE            = booleanPreferencesKey("hc_write_glucose")
    val KEY_HC_READ_GLUCOSE             = booleanPreferencesKey("hc_read_glucose")
    val KEY_HC_READ_EXERCISE            = booleanPreferencesKey("hc_read_exercise")
    val KEY_HC_READ_SLEEP               = booleanPreferencesKey("hc_read_sleep")
    val KEY_HC_READ_CYCLE               = booleanPreferencesKey("hc_read_cycle")
    val KEY_HC_WRITE_NUTRITION          = booleanPreferencesKey("hc_write_nutrition")
    val KEY_HC_READ_NUTRITION           = booleanPreferencesKey("hc_read_nutrition")
    val KEY_HC_READ_ACTIVITY            = booleanPreferencesKey("hc_read_activity")
    val KEY_HC_GLUCOSE_WRITTEN_UNTIL    = longPreferencesKey("hc_glucose_written_until")
    /** Até que gravação as leituras atrasadas do sensor já foram para o Health Connect. */
    val KEY_HC_LATE_FROM_MS             = longPreferencesKey("hc_late_from_ms")
    val KEY_HC_LAST_READ_MS             = longPreferencesKey("hc_last_read_ms")
    val KEY_HC_LAST_SYNC_MS             = longPreferencesKey("hc_last_sync_ms")
    val KEY_HC_LAST_ERROR               = stringPreferencesKey("hc_last_error")
    val KEY_HC_BACKFILL_DAYS            = intPreferencesKey("hc_backfill_days")
    // Variante do sensor por modelo e região (SensorVariantCatalog); "" = padrão da fonte
    val KEY_SENSOR_VARIANT_ID           = stringPreferencesKey("sensor_variant_id")
    // Plano 27, A4: pacote do app oficial cuja notificação a fonte NOTIFICATION_APP lê; "" = nenhum
    val KEY_NOTIFICATION_APP_PACKAGE    = stringPreferencesKey("notification_app_package")

    // ── Idioma do app — "pt" (padrão) | "en" ─────────────────────────────────
    val KEY_APP_LANGUAGE = stringPreferencesKey("app_language")

    // ── Modo Seguidor — papéis da conta (cache do login) + paciente ativo na Home ──
    val KEY_MY_ROLES                      = stringPreferencesKey("my_roles")
    val KEY_ACTIVE_FOLLOWED_PATIENT_ID    = stringPreferencesKey("active_followed_patient_id")
    val KEY_ACTIVE_FOLLOWED_PATIENT_NAME  = stringPreferencesKey("active_followed_patient_name")
    // Última leitura recebida do paciente acompanhado (FollowedReading). Fora do backup: é dado de outra pessoa.
    val KEY_FOLLOWED_LAST_READING         = stringPreferencesKey("followed_last_reading")

    // ── Fase 3 — Fonte de dados + saúde do sensor ─────────────────────────
    val KEY_DATA_SOURCE           = stringPreferencesKey("data_source")
    val KEY_SENSOR_WARN_ENABLED   = booleanPreferencesKey("sensor_warn_enabled")
    val KEY_SENSOR_AGING_DAYS     = intPreferencesKey("sensor_aging_warn_days")
    val KEY_SENSOR_NOSIGNAL_MIN   = intPreferencesKey("sensor_nosignal_warn_min")
    val KEY_WEAR_OWN_NO_SIGNAL    = booleanPreferencesKey("wear_own_no_signal")
    val KEY_WEAR_OWN_LOW_HIGH     = booleanPreferencesKey("wear_own_low_high")
    val KEY_SENSOR_END_REMINDER   = booleanPreferencesKey("sensor_end_reminder")
    val KEY_SENSOR_END_STATE      = stringPreferencesKey("sensor_end_state")
    // BLE Sibionics (Frente B)
    val KEY_SIBIONICS_MAC         = stringPreferencesKey("sibionics_mac")
    val KEY_SIBIONICS_SERIAL      = stringPreferencesKey("sibionics_serial")
    val KEY_SIBIONICS_CUSTOMER_ID = stringPreferencesKey("sibionics_customer_id")
    // (Legado) fator de calibração — NÃO é mais aplicado à leitura. Mantido só para
    // não quebrar telas antigas; a glicemia agora é a saída pura do algoritmo de fábrica.
    val KEY_SIBIONICS_CAL_FACTOR  = doublePreferencesKey("sibionics_cal_factor")
    // Estado serializado do algoritmo JNI (v1.1.2). Salvo após cada índice e restaurado no
    // reinício do processo para manter o filtro "quente". O CÓDIGO (连接码) é guardado junto:
    // o contexto só é restaurado se o código bater (evita estado de outro sensor/lixo).
    val KEY_SIBIONICS_ALGO_CTX    = stringPreferencesKey("sibionics_algo_ctx")
    val KEY_SIBIONICS_ALGO_IDX    = intPreferencesKey("sibionics_algo_idx")
    val KEY_SIBIONICS_ALGO_CODE   = stringPreferencesKey("sibionics_algo_code")
    // Âncora de início do sensor (epoch ms), reconstruída do índice na 1ª leitura e persistida
    // daí em diante — sem isto, cada reinício de processo perdia a âncora em memória e
    // reancorava usando o índice do primeiro pacote de BACKFILL (sempre atrasado em relação
    // ao "ao vivo"), empurrando todas as leituras (dateMs) para o futuro.
    val KEY_SIBIONICS_SENSOR_START = longPreferencesKey("sibionics_sensor_start_ms")
    val KEY_SIBIONICS_REUSE_TRANSMITTER = booleanPreferencesKey("sibionics_reuse_transmitter")
    val KEY_SIBIONICS_GS3_ACCOUNT_ID = stringPreferencesKey("sibionics_gs3_account_id")
    // Nome anunciado pelo sensor no ar. Guardado junto do endereço porque é ele que carrega a
    // IDENTIDADE do sensor (os 4 últimos caracteres batem com o código da embalagem) — o
    // endereço sozinho não diz de qual sensor é, e foi exatamente isso que permitiu o app
    // ficar conectado ao rádio do sensor anterior sem perceber.
    val KEY_SIBIONICS_BLE_NAME     = stringPreferencesKey("sibionics_ble_name")
    // GS1 Eco: nome (= código) e endereço do transmissor, e código de 14 letras do sensor. O início e o último
    // registro ficam no banco, junto dos registros (EcoRecordDatabase).
    val KEY_ECO_TRANSMITTER       = stringPreferencesKey("eco_transmitter")
    val KEY_ECO_MAC               = stringPreferencesKey("eco_mac")
    val KEY_ECO_SENSOR_CODE       = stringPreferencesKey("eco_sensor_code")
    // Sensor novo a iniciar (EcoStartRequest): quando a pessoa pediu, quando confirmou por último e o início do antigo
    // que ela aceitou encerrar. eco_before = o que estava em uso antes (fonte e sensor), até o novo começar;
    // eco_ended_old = o comando de encerrar já saiu nesta tentativa.
    val KEY_ECO_START_ASKED       = longPreferencesKey("eco_start_asked")
    val KEY_ECO_START_CONFIRMED   = longPreferencesKey("eco_start_confirmed")
    val KEY_ECO_END_ALLOWED       = longPreferencesKey("eco_end_allowed")
    val KEY_ECO_BEFORE            = stringPreferencesKey("eco_before")
    val KEY_ECO_ENDED_OLD         = booleanPreferencesKey("eco_ended_old")
    // Código do sensor corrigido: a glicemia desde esta hora (ms) foi recalculada e precisa subir de novo.
    val KEY_ECO_RESEND_FROM       = longPreferencesKey("eco_resend_from")
    // BLE FreeStyle Libre 2 Plus — sessão derivada na ativação por NFC + âncora de calibração.
    // A sessão (UID + patchInfo + chave BLE + params de calibração da FRAM) é lida UMA vez ao
    // encostar o sensor no celular; depois o streaming BLE roda headless (como o Sibionics).
    val KEY_LIBRE2_MAC            = stringPreferencesKey("libre2_mac")
    val KEY_LIBRE2_SERIAL         = stringPreferencesKey("libre2_serial")
    val KEY_LIBRE2_UID            = stringPreferencesKey("libre2_uid")            // hex do UID (8 bytes)
    val KEY_LIBRE2_PATCH_INFO     = stringPreferencesKey("libre2_patch_info")     // hex do patchInfo (6 bytes)
    val KEY_LIBRE2_SESSION_KEY    = stringPreferencesKey("libre2_session_key")    // hex do material de chave BLE
    val KEY_LIBRE2_STREAMING_VALID = booleanPreferencesKey("libre2_streaming_valid") // handshake BLE concluído
    val KEY_LIBRE2_UNLOCK_COUNT   = intPreferencesKey("libre2_unlock_count")      // contador de unlock do streaming
    val KEY_LIBRE2_CALIBRATION    = stringPreferencesKey("libre2_calibration")    // params de calibração (JSON) da FRAM
    val KEY_LIBRE2_FRAM           = stringPreferencesKey("libre2_fram")           // FRAM 344B para reconstruir scanstate
    val KEY_LIBRE2_FRAM_TIME      = longPreferencesKey("libre2_fram_time_ms")     // Gen2: hora (ms) em que a FRAM salva foi lida
    val KEY_LIBRE2_SENSOR_START   = longPreferencesKey("libre2_sensor_start_ms")  // ativação (epoch ms) p/ idade
    val KEY_LIBRE2_CAL_FACTOR     = doublePreferencesKey("libre2_cal_factor")     // só para apagar: nunca valeu, a calibração é a geral
    val KEY_LIBRE2_GEN            = intPreferencesKey("libre2_gen")               // 1 = EU (Gen1/7F), 2 = EUA/BR (Gen2)
    // F8.3 — envio ao Dexcom Share (API não oficial; desligado por padrão; senha em securePrefs)
    val KEY_DEXCOM_UP_ENABLED     = booleanPreferencesKey("dexcom_upload_enabled")
    val KEY_DEXCOM_UP_USER        = stringPreferencesKey("dexcom_upload_user")
    val KEY_DEXCOM_UP_SERIAL      = stringPreferencesKey("dexcom_upload_receiver_serial")
    val KEY_DEXCOM_UP_US          = booleanPreferencesKey("dexcom_upload_us")
    val KEY_DEXCOM_UP_STATUS_MS   = longPreferencesKey("dexcom_upload_status_ms")
    val KEY_DEXCOM_UP_STATUS_TXT  = stringPreferencesKey("dexcom_upload_status_text")
    val KEY_DEXCOM_UP_STATUS_OK   = booleanPreferencesKey("dexcom_upload_status_ok")
    // Plano 27, bloco E — Nightscout próprio (em paralelo ao GluSync; segredo/token em securePrefs)
    val KEY_OWN_NS_ENABLED        = booleanPreferencesKey("own_ns_enabled")
    val KEY_OWN_NS_URL            = stringPreferencesKey("own_ns_url")
    val KEY_OWN_NS_AUTH           = stringPreferencesKey("own_ns_auth")
    val KEY_OWN_NS_SEND_GLUCOSE   = booleanPreferencesKey("own_ns_send_glucose")
    val KEY_OWN_NS_SEND_DIARY     = booleanPreferencesKey("own_ns_send_diary")
    val KEY_OWN_NS_CURSOR_MS      = longPreferencesKey("own_ns_cursor_ms")
    val KEY_OWN_NS_HANDLED_MS     = longPreferencesKey("own_ns_handled_ms")
    val KEY_OWN_NS_CURSOR_URL     = stringPreferencesKey("own_ns_cursor_url")
    val KEY_OWN_NS_DIARY_URL      = stringPreferencesKey("own_ns_diary_url")
    val KEY_OWN_NS_LAST_OK_MS     = longPreferencesKey("own_ns_last_ok_ms")
    val KEY_OWN_NS_LAST_ERROR     = stringPreferencesKey("own_ns_last_error")
    val KEY_OWN_NS_LAST_ERROR_MS  = longPreferencesKey("own_ns_last_error_ms")
    val KEY_LIBRE2_BLUE_START     = longPreferencesKey("libre2_blue_start_s")     // EU: hora do enable streaming (s)
    // Libre 2 europeu, fluxo do Juggluco (só o caminho europeu usa; o Gen2 não lê nem grava):
    val KEY_LIBRE2_EU_BLUETOOTH_ON = intPreferencesKey("libre2_eu_bluetooth_on")  // streamingIsEnabled 0/1/2
    val KEY_LIBRE2_EU_FINISHED    = booleanPreferencesKey("libre2_eu_finished")   // sensor dado como terminado
    val KEY_LIBRE2_EU_FRAM_TIME   = longPreferencesKey("libre2_eu_fram_time_s")   // hora (s) da FRAM salva
    // Libre 2 europeu: calibração do Juggluco (opções globais, como no Juggluco).
    val KEY_LIBRE2_EU_CAL_ACTIVE   = booleanPreferencesKey("libre2_eu_cal_active")   // "Active" (DoCalibrate)
    val KEY_LIBRE2_EU_CAL_SLOPE    = booleanPreferencesKey("libre2_eu_cal_slope")    // "Change slope"
    val KEY_LIBRE2_EU_CAL_EXCLUDED = stringPreferencesKey("libre2_eu_cal_excluded")  // uuids do Diário, por vírgula

    // F6.1 — FreeStyle Libre 3 / Lingo (porte fiel Juggluco GPLv3)
    // whitebox crypto, fresh/saved auth, kAuth 149B, NFC activation, BLE streaming
    val KEY_LIBRE3_SERIAL          = stringPreferencesKey("libre3_serial")
    val KEY_LIBRE3_PATCH_INFO      = stringPreferencesKey("libre3_patch_info")
    val KEY_LIBRE3_SAVED_AUTH      = stringPreferencesKey("libre3_saved_auth")      // hex do kAuth (149 bytes)
    val KEY_LIBRE3_SENSOR_START    = longPreferencesKey("libre3_sensor_start_ms")   // ativação (epoch ms) p/ idade
    val KEY_LIBRE3_BLE_ADDRESS     = stringPreferencesKey("libre3_ble_address")     // hex do device address (6 bytes)
    val KEY_LIBRE3_PIN             = stringPreferencesKey("libre3_pin")             // hex do PIN (4 bytes)
    val KEY_LIBRE3_LINGO_VERSION   = intPreferencesKey("libre3_lingo_version")      // 0=Libre 3, 3=Lingo v3
    val KEY_LIBRE3_MAC             = stringPreferencesKey("libre3_mac")             // MAC salvo para conexão BLE
    val KEY_LIBRE3_STREAMING_VALID = booleanPreferencesKey("libre3_streaming_valid") // handshake BLE concluído
    val KEY_LIBRE3_WARMUP_MIN      = intPreferencesKey("libre3_warmup_min")
    val KEY_LIBRE3_WEAR_MIN        = intPreferencesKey("libre3_wear_min")
    val KEY_LIBRE3_LAST_LIFECOUNT  = intPreferencesKey("libre3_last_lifecount")
    val KEY_LIBRE3_LAST_HISTORIC   = intPreferencesKey("libre3_last_historic")
    val KEY_LIBRE3_LAST_EVENT      = intPreferencesKey("libre3_last_event")
    val KEY_LIBRE3_ACCOUNT_ID      = longPreferencesKey("libre3_account_id")

    // F6.4 - leitores acoplados ao Libre (MiaoMiao/Tomato, Bubble, Atom). Sem teste com hardware.
    val KEY_LIBRE_BRIDGE_MAC      = stringPreferencesKey("libre_bridge_mac")
    val KEY_LIBRE_BRIDGE_KIND     = stringPreferencesKey("libre_bridge_kind")   // MIAOMIAO|BUBBLE|ATOM
    // BLE Accu-Chek SmartGuide — serviço CGM padrão (0x181F), sem cripto proprietária. O
    // histórico vem pelo RACP filtrado por MINUTO desde o início do sensor (ver AccuChekSource).
    val KEY_ACCUCHEK_MAC           = stringPreferencesKey("accuchek_mac")       // endereço do aparelho pareado
    val KEY_ACCUCHEK_SERIAL        = stringPreferencesKey("accuchek_serial")    // serial da embalagem (nome AC-<serial>)
    val KEY_ACCUCHEK_PIN           = stringPreferencesKey("accuchek_pin")       // PIN de 6 dígitos da tampa (re-parear)
    val KEY_ACCUCHEK_LAST_MINUTE   = intPreferencesKey("accuchek_last_minute")  // minuto da última leitura salva
    val KEY_ACCUCHEK_START_MS      = longPreferencesKey("accuchek_start_ms")    // início do sensor (epoch ms)
    // Chave do driver antigo (perfil 0x1808, cursor por sequência) — só para apagar.
    val KEY_ACCUCHEK_LAST_SEQUENCE_OLD = intPreferencesKey("accuchek_last_sequence")
    // BLE Smart 2.0 (MedLevensohn / Microtech MD AiDEX X-LinX-Lumi) — cripto própria
    // (MD5+AES-CFB128 derivados do serial). sessionKey é derivada no handshake; persistida
    // pra pular o handshake completo na próxima conexão (ver MedLevensohnBleManager).
    val KEY_MEDLEVENSOHN_SERIAL      = stringPreferencesKey("medlevensohn_serial")
    val KEY_MEDLEVENSOHN_MAC         = stringPreferencesKey("medlevensohn_mac")
    // Chave antiga: guardava a chave de SESSÃO (errado — ela muda a cada conexão). Só para apagar.
    val KEY_MEDLEVENSOHN_SESSION_KEY = stringPreferencesKey("medlevensohn_session_key")
    // Chave-mestra (f001) — é ela que se guarda; a sessão é derivada de novo a cada conexão (Juggluco).
    val KEY_MEDLEVENSOHN_MASTER_KEY  = stringPreferencesKey("medlevensohn_master_key")
    val KEY_MEDLEVENSOHN_CLOCK_OFFSET = longPreferencesKey("medlevensohn_clock_offset_sec") // hora do celular − hora do sensor
    val KEY_MEDLEVENSOHN_START_SEC   = longPreferencesKey("medlevensohn_start_sec")    // início do sensor (0x121)
    val KEY_MEDLEVENSOHN_LAST_ID     = intPreferencesKey("medlevensohn_last_id")       // último minuto gravado
    val KEY_MEDLEVENSOHN_HAS_TIME    = booleanPreferencesKey("medlevensohn_has_time")
    // BLE Dexcom G6 — handshake desafio-resposta AES-128 (chave derivada do Transmitter ID,
    // sem troca de chave). Transmitter ID é digitado pelo usuário (6 caracteres impressos no
    // transmissor), não descoberto por scan/NFC. Ver DexcomG6Source/DexcomG6BleManager.
    val KEY_DEXCOM_G6_TRANSMITTER_ID = stringPreferencesKey("dexcom_g6_transmitter_id")
    val KEY_DEXCOM_G6_MAC            = stringPreferencesKey("dexcom_g6_mac")
    val KEY_DEXCOM_G6_TX_START       = longPreferencesKey("dexcom_g6_tx_start_ms")
    val KEY_DEXCOM_G6_LAST_READING   = longPreferencesKey("dexcom_g6_last_reading_ms")
    // PT-3 — Dexcom G7: código de pareamento (4 dígitos), MAC e a chave da última autenticação
    // (hex, 16 bytes; pula as rodadas do EC-JPAKE na reconexão).
    val KEY_DEXCOM_G7_CODE           = stringPreferencesKey("dexcom_g7_code")
    val KEY_DEXCOM_G7_MAC            = stringPreferencesKey("dexcom_g7_mac")
    val KEY_DEXCOM_G7_OLD_MAC            = stringPreferencesKey("dexcom_g7_old_mac")
    val KEY_DEXCOM_G7_LIFETIME           = stringPreferencesKey("dexcom_g7_lifetime")
    val KEY_DEXCOM_GAP                   = stringPreferencesKey("dexcom_gap")
    val KEY_DEXCOM_G7_KEY            = stringPreferencesKey("dexcom_g7_key")
    // F8 — pareamento da Mi Band para envio do visor (auth key Huami + MAC)
    val KEY_MIBAND_MAC            = stringPreferencesKey("miband_mac")
    val KEY_MIBAND_AUTH_KEY       = stringPreferencesKey("miband_auth_key")
    /** F7.2: modelo Huami/Amazfit (id do HuamiLegacyModel); vazio = Mi Band 6, o de sempre. */
    val KEY_MIBAND_MODEL          = stringPreferencesKey("miband_model")
    val KEY_MIBAND_DRAWN_FACE     = stringPreferencesKey("miband_drawn_face")
    /** F7.4: pulseira Xiaomi nova (Mi Band 8) para levar os alertas. */
    val KEY_XIAOMI_MAC            = stringPreferencesKey("xiaomi_band_mac")
    val KEY_XIAOMI_KEY            = stringPreferencesKey("xiaomi_band_key")
    val KEY_XIAOMI_ALERTS         = booleanPreferencesKey("xiaomi_band_alerts")
    /** F7.1: soneca (min) quando a pessoa a pede na pulseira/relógio (ex.: recusa a "chamada"). */
    val KEY_WEARABLE_SNOOZE_MIN   = intPreferencesKey("wearable_snooze_min")
    /** F7.4: glicemia com gráfico no visor da Xiaomi nova; modelo (mb8/mb9/mb9active); id do visor ativo. */
    val KEY_XIAOMI_FACE           = booleanPreferencesKey("xiaomi_band_face")
    val KEY_XIAOMI_MODEL          = stringPreferencesKey("xiaomi_band_model")
    val KEY_XIAOMI_FACE_ACTIVE_ID = stringPreferencesKey("xiaomi_face_active_id")
    /** F7.1: ajustes de alerta de cada tipo de aparelho (WearableAlertSettings.encode). */
    fun keyWearableAlerts(family: String) = stringPreferencesKey("wearable_alerts_$family")
    val KEY_MIBAND_AUTO_SEND      = booleanPreferencesKey("miband_auto_send")
    // Agendamento do envio automático — período especial (ex.: madrugada) com intervalo
    // próprio; fora dele usa o intervalo padrão. Horários em minutos desde 00:00 (permite
    // granularidade de minuto, ex. 00:30, não só hora cheia).
    val KEY_MIBAND_DAY_INTERVAL_MIN   = intPreferencesKey("miband_day_interval_min")
    val KEY_MIBAND_NIGHT_INTERVAL_MIN = intPreferencesKey("miband_night_interval_min")
    val KEY_MIBAND_NIGHT_START_MIN    = intPreferencesKey("miband_night_start_min")
    val KEY_MIBAND_NIGHT_END_MIN      = intPreferencesKey("miband_night_end_min")
    val KEY_MIBAND_UPDATE_EVERY_READING = booleanPreferencesKey("miband_update_every_reading")
    // Envio ao GluSync via WS — date (ms) da última leitura enviada com sucesso (cursor)
    val KEY_WS_LAST_UPLOADED_MS   = longPreferencesKey("ws_last_uploaded_ms")
    // Plano OTA (E7) — soneca dos alarmes persistida: o processo morre ao atualizar o app e a
    // soneca não pode sumir junto (antes vivia só na memória do AlertManager).
    val KEY_ALERT_SILENCED_UNTIL_MS = longPreferencesKey("alert_silenced_until_ms")
    val KEY_URGENT_LOW_OFF_ACK = booleanPreferencesKey("urgent_low_off_ack")
    // Migração de banco (2026-07-23) — e-mails de conta que já receberam o backfill único do
    // histórico local (evita repetir a cada login futuro).
    val KEY_HISTORY_BACKFILL_DONE_EMAILS = stringPreferencesKey("history_backfill_done_emails")
    val KEY_HISTORY_BACKFILL_EMAIL = stringPreferencesKey("history_backfill_email")
    val KEY_HISTORY_BACKFILL_UNTIL = longPreferencesKey("history_backfill_until_ms")
    val KEY_CLOUD_STOPPED_AT = longPreferencesKey("cloud_stopped_at_ms")
    val KEY_WS_LATE_FROM_MS = longPreferencesKey("ws_late_from_ms")
    // Política de rede do envio ao GluSync: permite dados móveis? com que intervalo (min)
    // de reenvio em lote enquanto em dados móveis (por Wi-Fi o envio é sempre ao vivo).
    val KEY_UPLOAD_OVER_MOBILE_DATA    = booleanPreferencesKey("upload_over_mobile_data")
    val KEY_UPLOAD_MOBILE_INTERVAL_MIN = intPreferencesKey("upload_mobile_interval_min")

    // ── IFTTT Webhooks ────────────────────────────────────────────────────
    val KEY_IFTTT_ENABLED         = booleanPreferencesKey("ifttt_enabled")
    val KEY_IFTTT_API_KEY         = stringPreferencesKey("ifttt_api_key")
    val KEY_IFTTT_EVENT_PREFIX    = stringPreferencesKey("ifttt_event_prefix")
    val KEY_IFTTT_ZONE_PREDICTIVE = booleanPreferencesKey("ifttt_zone_predictive")
    fun iftttZoneKey(zone: GlucoseZone) = booleanPreferencesKey("ifttt_zone_${zone.name.lowercase()}")

    // ── Android Auto — gráfico ────────────────────────────────────────────
    // Tema "AUTO" = usa CarContext.isDarkMode (padrão); "DARK"/"LIGHT" = fixo.
    val KEY_AUTO_SHOW_GRAPH  = booleanPreferencesKey("auto_show_graph")
    val KEY_AUTO_GRAPH_HOURS = intPreferencesKey("auto_graph_hours")
    val KEY_AUTO_GRAPH_THEME = stringPreferencesKey("auto_graph_theme")

    // ── Pushover — notificações push ricas (via GluSync) ─────────────────
    val KEY_PUSHOVER_ENABLED  = booleanPreferencesKey("pushover_enabled")
    val KEY_PUSHOVER_USER_KEY = stringPreferencesKey("pushover_user_key")
    // JSON array de nomes de GlucoseZone habilitados para Pushover (ex.: ["URGENT_LOW","LOW"])
    val KEY_PUSHOVER_ZONES_JSON = stringPreferencesKey("pushover_zones_json")

    // ── Avisar seguidores ─────────────────────────────────────────────────
    val KEY_NOTIFY_FOLLOWERS_ENABLED  = booleanPreferencesKey("notify_followers_enabled")
    // JSON array de UUIDs (String) de seguidores específicos; vazio = notifica todos
    val KEY_NOTIFY_FOLLOWERS_IDS_JSON = stringPreferencesKey("notify_followers_ids_json")
    /** Entrou uma conta que este celular ainda não conhecia: falta ler os avisos dela antes de enviar os daqui. */
    val KEY_ACCOUNT_ALERTS_PENDING = booleanPreferencesKey("account_alerts_pending")
    val KEY_ALERTS_UNSENT_AT = longPreferencesKey("alerts_unsent_at_ms")

    // ── Plano 24 — Perfil do paciente + Calendário ────────────────────────
    val KEY_TARGET_LOW                = floatPreferencesKey("profile_target_low")
    val KEY_TARGET_HIGH               = floatPreferencesKey("profile_target_high")
    val KEY_PROFILE_DISPLAY_NAME      = stringPreferencesKey("profile_display_name")
    val KEY_PROFILE_DIABETES_TYPE     = stringPreferencesKey("profile_diabetes_type")
    val KEY_PROFILE_DIAGNOSIS_YEAR    = intPreferencesKey("profile_diagnosis_year")
    val KEY_PROFILE_WAKE_MIN          = intPreferencesKey("profile_wake_min")
    val KEY_PROFILE_BREAKFAST_MIN     = intPreferencesKey("profile_breakfast_min")
    val KEY_PROFILE_LUNCH_MIN         = intPreferencesKey("profile_lunch_min")
    val KEY_PROFILE_DINNER_MIN        = intPreferencesKey("profile_dinner_min")
    val KEY_PROFILE_BED_MIN           = intPreferencesKey("profile_bed_min")
    val KEY_PROFILE_POST_MEAL_HOURS   = intPreferencesKey("profile_post_meal_hours")
    val KEY_PROFILE_OPENED            = booleanPreferencesKey("profile_opened")
    val KEY_PROFILE_WIZARD_DONE       = booleanPreferencesKey("profile_wizard_done")
    val KEY_CALENDAR_COLOR_BY_MEAN    = booleanPreferencesKey("calendar_color_by_mean")
    // 1.8.3 — nome que sai no cabeçalho do PDF "Glicemias por horário" (vazio = usa o do perfil)
    val KEY_REPORT_PATIENT_NAME       = stringPreferencesKey("report_patient_name")
}
