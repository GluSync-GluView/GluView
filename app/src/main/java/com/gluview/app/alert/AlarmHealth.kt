package com.gluview.app.alert

import com.gluview.app.data.datastore.SettingsRecovery

/** Quanto o problema atrapalha. A ordem é a de exibição. */
enum class AlarmSeverity { CRITICAL, HIGH, MEDIUM, INFO }

/**
 * O que, no celular ou nos ajustes, pode impedir um alerta de ser ouvido. Cada item é uma condição
 * que o app consegue conferir; a lista não prova que o alarme vai tocar (alto-falante com defeito,
 * fone ligado, aparelho desligado), e a tela diz isso.
 */
enum class AlarmIssue(val severity: AlarmSeverity) {
    /** As notificações do GluView estão desligadas no Android: nenhum alerta aparece nem toca. */
    NOTIFICATIONS_OFF(AlarmSeverity.CRITICAL),
    /** Um canal de som alto (alarme ou “ignora o Não perturbe”) em uso está bloqueado no Android. */
    LOUD_CHANNEL_OFF(AlarmSeverity.CRITICAL),
    /** A faixa urgente baixa não tem nenhum tipo de alerta ligado. */
    URGENT_LOW_OFF(AlarmSeverity.CRITICAL),
    /** O arquivo de ajustes estragou e voltou a última cópia: os limites e alertas podem não ser os de agora. */
    SETTINGS_RESTORED(AlarmSeverity.CRITICAL),
    /** O arquivo de ajustes estragou e não havia cópia: limites, alertas e sensor voltaram ao padrão de fábrica. */
    SETTINGS_LOST(AlarmSeverity.CRITICAL),
    /** O serviço que lê o sensor e dispara os alertas está parado. */
    SERVICE_STOPPED(AlarmSeverity.HIGH),
    /** Volume de alarme do celular em zero ou quase. */
    ALARM_VOLUME_LOW(AlarmSeverity.HIGH),
    /** O Não perturbe está ligado agora e barra a urgente baixa. */
    DND_BLOCKING(AlarmSeverity.HIGH),
    /** O uso em segundo plano está restrito: o Android pode parar o app. */
    BACKGROUND_RESTRICTED(AlarmSeverity.HIGH),
    /** O canal dos alertas comuns, em uso por alguma faixa, está bloqueado. */
    ALERT_CHANNEL_OFF(AlarmSeverity.HIGH),
    /** A ligação na baixa urgente está ligada, mas falta a permissão de Telefone. */
    CALL_NOT_ALLOWED(AlarmSeverity.HIGH),
    /** O SMS na baixa está ligado, mas falta a permissão de SMS. */
    SMS_NOT_ALLOWED(AlarmSeverity.HIGH),
    /** O último SMS de baixa não saiu (sem sinal, sem crédito, sem chip). */
    SMS_FAILED(AlarmSeverity.HIGH),
    /** Algum canal em uso foi posto em “silencioso” no Android: aparece, mas não faz som. */
    CHANNEL_SILENT(AlarmSeverity.MEDIUM),
    /** Sem "Alarmes e lembretes" no Android: repetição, ligação e "Sem sinal" podem atrasar com o celular parado. */
    EXACT_ALARM_OFF(AlarmSeverity.MEDIUM),
    /** A economia de bateria vale para o GluView: o Android pode atrasar as leituras de madrugada. */
    BATTERY_OPTIMIZED(AlarmSeverity.MEDIUM),
    /** A pessoa silenciou os alertas até certa hora. */
    SILENCED(AlarmSeverity.INFO)
}

/** Os canais de notificação dos alertas, sem depender do Android (para o teste). */
enum class AlarmChannel(val type: AlertType) { ALERT(AlertType.NOTIFICATION), ALARM(AlertType.ALARM), DND(AlertType.DND) }

enum class ChannelSound { OK, SILENT, BLOCKED }

/** Estado do aparelho e dos ajustes num instante, já resolvido. */
data class AlarmHealthState(
    val notificationsEnabled: Boolean = true,
    val channels: Map<AlarmChannel, ChannelSound> = emptyMap(),
    /** Tipos de alerta ligados em pelo menos uma faixa. */
    val typesInUse: Set<AlertType> = setOf(AlertType.NOTIFICATION, AlertType.ALARM, AlertType.DND),
    /** A urgente baixa tem notificação, alarme ou “ignora o Não perturbe”. */
    val urgentLowEnabled: Boolean = true,
    /** O arquivo de ajustes estragou e a pessoa ainda não conferiu o que voltou. */
    val settingsRecovery: SettingsRecovery? = null,
    val serviceRunning: Boolean = true,
    /** O serviço deveria estar rodando (app configurado). */
    val serviceExpected: Boolean = true,
    /** Volume de alarme de 0 a 1; null = o aparelho não informou. */
    val alarmVolume: Float? = null,
    /** O que o Não perturbe faria com a urgente baixa agora. */
    val urgentLowDnd: DndOutcome = DndOutcome.NORMAL,
    val backgroundRestricted: Boolean = false,
    val batteryExempt: Boolean = true,
    /** O Android deixa marcar alarme na hora exata ("Alarmes e lembretes"). */
    val exactAlarmsAllowed: Boolean = true,
    /** Ligação e SMS: false só quando a opção está ligada e o Android não deixa. */
    val callAllowed: Boolean = true,
    val smsAllowed: Boolean = true,
    /** O SMS está ligado e o último não saiu. */
    val smsFailed: Boolean = false,
    val silencedUntilMs: Long = 0L,
    val nowMs: Long = 0L
)

object AlarmHealth {
    /** Abaixo disto o alarme quase não se ouve (o Android costuma ir de 1 a 7: 1 passo é 14%). */
    const val MIN_ALARM_VOLUME = 0.15f

    /** Tipos que avisam neste celular (Pushover é do servidor; vibrar no Não perturbe é só um complemento). */
    val PHONE_ALERT_TYPES: Set<AlertType> = AlarmChannel.entries.map { it.type }.toSet()

    /** Problemas de agora, do mais grave para o menos grave. Vazio = nada encontrado. */
    fun evaluate(s: AlarmHealthState): List<AlarmIssue> = buildList {
        fun used(vararg c: AlarmChannel) = c.filter { it.type in s.typesInUse }.map { s.channels[it] ?: ChannelSound.OK }
        if (!s.notificationsEnabled) add(AlarmIssue.NOTIFICATIONS_OFF)
        else {
            // Com tudo desligado, listar também cada canal só repetiria o mesmo problema.
            if (used(AlarmChannel.ALARM, AlarmChannel.DND).any { it == ChannelSound.BLOCKED }) add(AlarmIssue.LOUD_CHANNEL_OFF)
            if (used(AlarmChannel.ALERT).any { it == ChannelSound.BLOCKED }) add(AlarmIssue.ALERT_CHANNEL_OFF)
            if (used(*AlarmChannel.entries.toTypedArray()).any { it == ChannelSound.SILENT }) add(AlarmIssue.CHANNEL_SILENT)
        }
        if (!s.urgentLowEnabled) add(AlarmIssue.URGENT_LOW_OFF)
        when (s.settingsRecovery) {
            SettingsRecovery.RESTORED -> add(AlarmIssue.SETTINGS_RESTORED)
            SettingsRecovery.LOST -> add(AlarmIssue.SETTINGS_LOST)
            null -> Unit
        }
        if (s.serviceExpected && !s.serviceRunning) add(AlarmIssue.SERVICE_STOPPED)
        if (s.alarmVolume != null && s.alarmVolume < MIN_ALARM_VOLUME) add(AlarmIssue.ALARM_VOLUME_LOW)
        if (s.urgentLowEnabled && s.urgentLowDnd in DND_BLOCKED) add(AlarmIssue.DND_BLOCKING)
        if (!s.callAllowed) add(AlarmIssue.CALL_NOT_ALLOWED)
        if (!s.smsAllowed) add(AlarmIssue.SMS_NOT_ALLOWED)
        else if (s.smsFailed) add(AlarmIssue.SMS_FAILED)
        if (s.backgroundRestricted) add(AlarmIssue.BACKGROUND_RESTRICTED)
        else if (!s.batteryExempt) add(AlarmIssue.BATTERY_OPTIMIZED)
        if (!s.exactAlarmsAllowed && s.typesInUse.isNotEmpty()) add(AlarmIssue.EXACT_ALARM_OFF)
        if (s.silencedUntilMs > s.nowMs) add(AlarmIssue.SILENCED)
    }.sortedBy { it.severity }

    /**
     * O que a tela inicial mostra: o que impede os alertas de vez, e a ligação ou o SMS que a pessoa ligou e não
     * vai chegar a quem ela conta que seja avisado. Com [urgentLowOffAcknowledged] a
     * pessoa já deu ciência da urgente baixa sem alerta, e só esse aviso sai da Home: os outros
     * continuam, e a lista em Configurar alertas mostra todos.
     */
    fun homeNotice(issues: List<AlarmIssue>, urgentLowOffAcknowledged: Boolean = false): AlarmIssue? = issues.firstOrNull {
        (it.severity == AlarmSeverity.CRITICAL || it in FAMILY_WARNING_BROKEN) && !(urgentLowOffAcknowledged && it == AlarmIssue.URGENT_LOW_OFF)
    }

    private val FAMILY_WARNING_BROKEN = setOf(AlarmIssue.CALL_NOT_ALLOWED, AlarmIssue.SMS_NOT_ALLOWED, AlarmIssue.SMS_FAILED)

    /**
     * Aceitam ciência a urgente baixa sem alerta, que é uma escolha feita no próprio app, e os ajustes que voltaram, que
     * só a pessoa pode conferir. Os outros críticos são bloqueios do Android, que calam alertas que ela deixou ligados.
     */
    fun canAcknowledge(issue: AlarmIssue): Boolean = issue == AlarmIssue.URGENT_LOW_OFF || issue in SETTINGS_CAME_BACK

    val SETTINGS_CAME_BACK = setOf(AlarmIssue.SETTINGS_RESTORED, AlarmIssue.SETTINGS_LOST)

    private val DND_BLOCKED = setOf(DndOutcome.SUPPRESSED, DndOutcome.VIBRATE_ONLY,
        DndOutcome.BYPASS_UNAVAILABLE, DndOutcome.TOTAL_SILENCE_BLOCKED)
}
