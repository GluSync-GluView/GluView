package com.gluview.app.ui.navigation

sealed class Screen(val route: String) {
    data object Login         : Screen("login")
    data object Home          : Screen("home")
    data object Settings      : Screen("settings")
    // Aba principal da barra inferior (só paciente) — fonte de dados/BLE/NFC do sensor em si.
    data object SettingsSensor  : Screen("settings_sensor")
    // Submenu de Ajustes — preferências gerais (unidade, formato, idioma, tema, acesso).
    data object SettingsGeneral : Screen("settings_general")
    // Submenu de Ajustes — envio ao GluSync, polling, retenção, horas dos gráficos.
    data object SettingsSync    : Screen("settings_sync")
    data object SettingsSupport : Screen("settings_support")
    // Submenu de Ajustes — servidor/conta/nome de exibição, troca de senha, URL do backend.
    data object SettingsAccount : Screen("settings_account")
    // Plano OTA (E6/E7) — atualização do app sem cabo.
    data object SettingsUpdates : Screen("settings_updates")
    // Doação via Pix (plano 09_doacao_pix_plano.md) — entrada em Ajustes > Ajuda.
    data object Donation        : Screen("donation")
    data object AlertSettings : Screen("alert_settings")
    /** Sub-telas de Alertas (decisão 5.5 #2). */
    data object AlertIfttt    : Screen("alert_ifttt")
    data object AlertPushover : Screen("alert_pushover")
    data object AlertHistory  : Screen("alert_history")
    // Sprint 4 — Histórico unificado: Gráfico/TIR/Padrão viraram abas de uma tela só.
    data object Chart : Screen("chart?tab={tab}") {
        fun createRoute(tab: String = "chart") = "chart?tab=$tab"
    }
    // Plano 17 — diário completo (substitui o "log de eventos"); type = registro rápido de um tipo;
    // insulin = uuid da insulina do lembrete tocado.
    data object Diary         : Screen("diary?type={type}&insulin={insulin}") {
        fun createRoute(type: String? = null, insulin: String? = null) = when {
            type.isNullOrBlank() -> "diary"
            insulin.isNullOrBlank() -> "diary?type=$type"
            else -> "diary?type=$type&insulin=$insulin"
        }
    }
    data object MealEditor    : Screen("diary_meal?uuid={uuid}") {
        fun createRoute(uuid: String? = null) = if (uuid.isNullOrBlank()) "diary_meal" else "diary_meal?uuid=$uuid"
    }
    data object DiaryCatalog  : Screen("diary_catalog")
    data object Reminders     : Screen("reminders")
    // Plano 17, Fase 3 — Health Connect e cruzamentos.
    data object HealthConnect : Screen("health_connect")
    data object Patterns      : Screen("patterns")
    data object Diagnostic    : Screen("diagnostic")
    data object Report        : Screen("report")
    // Ajustes › Home: linhas da tela inicial (15/11/2026)
    data object SettingsHome  : Screen("settings_home")
    // Plano 21, F1 — janela flutuante de glicemia
    data object SettingsFloating : Screen("settings_floating")
    // Plano 27, Bloco D — Ajustes › Modo cabeceira.
    data object SettingsBedside : Screen("settings_bedside")
    // Plano 21, F2 — espelhamento sem servidor e servidor web local
    data object Mirror : Screen("mirror")
    // Plano 21, F4 — calculadora de bolus e perfil de terapia
    data object Bolus : Screen("bolus")
    data object TherapyProfile : Screen("therapy_profile")
    // Plano 24, P1 — perfil do paciente. wizard=true: passo do primeiro uso, depois vai para [next].
    data object Profile : Screen("profile?wizard={wizard}&next={next}") {
        fun createRoute(wizard: Boolean = false, next: String? = null) =
            if (!wizard) "profile" else "profile?wizard=true&next=${android.net.Uri.encode(next ?: Home.route)}"
    }
    // Plano 21, F3 — calibração com ponta de dedo e suavização
    data object Calibration : Screen("calibration")
    // Plano 21, F5 — painel Nightscout (idades, bomba/alça) e relatórios
    data object NightscoutHub : Screen("nightscout_hub")
    data object NightscoutReports : Screen("nightscout_reports")
    // PT-4 — Perfil Ambulatorial de Glicose (AGP)
    data object Agp           : Screen("agp")
    // 1.8.3 — Glicemias por horário (tabela mensal em PDF para o médico)
    data object HourlyGrid    : Screen("hourly_grid")
    // Sprint 6
    data object Onboarding    : Screen("onboarding")
    // Fluxo guiado de configuração/troca de sensor (caminho principal)
    data object SensorSetup   : Screen("sensor_setup")
    // Fase 3 — BLE Sibionics (Frente B). Caminho avançado: lista de dispositivos, código/serial
    // manuais e calibração. Fica acessível a partir de Ajustes > Sensor e do próprio fluxo guiado.
    data object SensorScanner : Screen("sensor_scanner") {
        /** Vinda do assistente, leva o modelo escolhido nele. */
        const val PATTERN = "sensor_scanner?type={type}"
        fun createRoute(type: String?) = if (type == null) "sensor_scanner" else "sensor_scanner?type=$type"
    }
    // Libre 2 Plus — ativação por NFC + calibração
    data object Libre2Activation : Screen("libre2_activation")
    data object Libre3Activation : Screen("libre3_activation")
    // F7 — Termos de uso
    data object Terms         : Screen("terms")
    // F1/T08 — Logs do app
    data object AppLogs       : Screen("app_logs")
    data object WatchFaces    : Screen("watch_faces")
    // Aba "AAPS" na barra inferior: só existe com a integração com o AndroidAPS ligada em Ajustes.
    // Substitui a antiga aba "Bomba" (candidatura ao beta, ADR-0029), que saiu do app.
    data object Aaps          : Screen("aaps")
    // Ajustes › AndroidAPS: ligar a integração (faz a aba aparecer) e parear como cliente.
    data object AapsSettings  : Screen("aaps_settings")
    // F8 — Mi Band (pareamento + teste de conexão/autenticação Huami)
    data object MiBand        : Screen("miband")
    // Plano 21, F7.1 — alertas no pulso/relógio com a vibração de cada alerta configurável
    data object WearableAlerts : Screen("wearable_alerts")
    // F5 — API Keys (integração)
    data object ApiKeys       : Screen("api_keys")
    // Integrações externas (Dexcom Share, LibreLinkUp)
    data object ExternalIntegrations : Screen("external_integrations")
    // Plano 27, E3 — Integrações › Nightscout próprio
    data object OwnNightscout : Screen("own_nightscout")
    // T85 — Passkeys (beta)
    data object Passkeys     : Screen("passkeys")
    // F6 — Acompanhamento (paciente ↔ seguidor)
    data object Caregiver     : Screen("caregiver")
    data object FollowedPatient : Screen("followed_patient/{patientId}?name={name}") {
        fun createRoute(patientId: String, name: String) =
            "followed_patient/$patientId?name=${android.net.Uri.encode(name)}"
    }
    data object WatchFaceEditor : Screen("watch_face_editor?faceId={faceId}") {
        fun createRoute(faceId: Long = 0L) = "watch_face_editor?faceId=$faceId"
    }
    // Fase 6 — vitrine da loja dentro do app (antes só existia no GluWebView).
    data object WatchfaceStore : Screen("watchface_store")
    // Achado 2026-09-26 — histórico de candidaturas (bomba/sensor beta) pra quem já tem conta.
    data object MyAccessRequests : Screen("my_access_requests")
    // Status do pedido de acesso ao app (ainda sem conta) — reachável direto do Login.
    data object AccessRequestStatus : Screen("access_request_status")
}
