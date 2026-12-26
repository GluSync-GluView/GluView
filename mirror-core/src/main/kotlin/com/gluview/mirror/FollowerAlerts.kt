package com.gluview.mirror

/**
 * Alertas no celular do SEGUIDOR para uma pessoa seguida pelo espelho. Uma condição por vez, na
 * ordem de gravidade da informação que falta:
 *  1. link caído (não chega nada do celular do paciente) — não dá para saber a glicemia;
 *  2. link ok mas sem leitura nova do sensor;
 *  3. faixa da glicemia, com a MESMA regra do app do paciente (o valor do limite conta como fora).
 * Avisa ao entrar na condição e repete a cada [FollowerAlertPrefs.repeatMin] enquanto durar.
 */
enum class FollowerAlertKind { LINK_DOWN, NO_SENSOR_DATA, URGENT_LOW, LOW, HIGH, URGENT_HIGH }

data class FollowerAlertPrefs(
    val enabled: Set<FollowerAlertKind> = FollowerAlertKind.entries.toSet(),
    val repeatMin: Int = 30,
    val linkTimeoutMin: Int = 10,
    val noSignalMin: Int = 20
)

class FollowerAlerts {
    private var activeKind: FollowerAlertKind? = null
    private var lastFiredMs = 0L

    /** A última conferência viu tudo bem: link de pé, leitura atual e dentro da faixa. O aviso na tela já pode sair. */
    @get:Synchronized var isClear = false
        private set

    /** Condição atual (ou null se tudo bem). */
    fun condition(nowMs: Long, latest: MirrorReading?, lastAliveMs: Long, thresholds: MirrorThresholds,
                  prefs: FollowerAlertPrefs, startedMs: Long = 0L): FollowerAlertKind? {
        when (FollowerState.linkStatus(nowMs, lastAliveMs, prefs.linkTimeoutMin)) {
            // Acabou de ligar: a última conexão é de antes, e o celular ainda está tentando a primeira.
            LinkStatus.DOWN -> return FollowerAlertKind.LINK_DOWN.takeUnless { connecting(nowMs, lastAliveMs, startedMs) }
            LinkStatus.NEVER -> return null // ainda não conectou nenhuma vez: a tela mostra, sem alarme
            LinkStatus.OK -> Unit
        }
        // Ligou e ainda não falou com o outro celular (o "ok" é de antes), ou o histórico está a caminho: não dá
        // para dizer que falta leitura. Se a conexão não vier, quem avisa é o link caído.
        if (latest == null && (startedMs >= lastAliveMs || justStarted(nowMs, startedMs))) return null
        if (latest == null || nowMs - latest.epochMs >= prefs.noSignalMin * 60_000L) return FollowerAlertKind.NO_SENSOR_DATA
        val v = latest.sgvMgDl
        return when {
            v <= thresholds.urgentLow -> FollowerAlertKind.URGENT_LOW
            v <= thresholds.low -> FollowerAlertKind.LOW
            v >= thresholds.urgentHigh -> FollowerAlertKind.URGENT_HIGH
            v >= thresholds.high -> FollowerAlertKind.HIGH
            else -> null
        }
    }

    /** Hora do celular que voltou para antes de [startedMs] não conta: seguraria o aviso por horas. */
    private fun justStarted(nowMs: Long, startedMs: Long) = nowMs - startedMs in 0 until CONNECT_GRACE_MS

    private fun connecting(nowMs: Long, lastAliveMs: Long, startedMs: Long) =
        startedMs > lastAliveMs && justStarted(nowMs, startedMs)

    /**
     * Quando conferir de novo mesmo que nada chegue: link caído, falta de leitura ou repetição. Null = nada
     * a esperar (tudo desligado, ou nunca conectou).
     */
    @Synchronized
    fun nextCheckMs(nowMs: Long, latest: MirrorReading?, lastAliveMs: Long, prefs: FollowerAlertPrefs, startedMs: Long = 0L): Long? {
        if (prefs.enabled.isEmpty() || lastAliveMs <= 0L) return null
        return listOfNotNull(
            (lastAliveMs + prefs.linkTimeoutMin * 60_000L).takeIf { FollowerAlertKind.LINK_DOWN in prefs.enabled },
            (startedMs + CONNECT_GRACE_MS).takeIf { FollowerAlertKind.LINK_DOWN in prefs.enabled && connecting(nowMs, lastAliveMs, startedMs) },
            (startedMs + CONNECT_GRACE_MS).takeIf { FollowerAlertKind.NO_SENSOR_DATA in prefs.enabled && latest == null && justStarted(nowMs, startedMs) },
            latest?.let { it.epochMs + prefs.noSignalMin * 60_000L }?.takeIf { FollowerAlertKind.NO_SENSOR_DATA in prefs.enabled },
            (lastFiredMs + prefs.repeatMin * 60_000L).takeIf { activeKind in prefs.enabled }
        ).filter { it > nowMs }.minOrNull()
    }

    /** O alerta a disparar agora, ou null. [startedMs]: quando este celular começou a tentar a conexão. */
    @Synchronized
    fun evaluate(nowMs: Long, latest: MirrorReading?, lastAliveMs: Long, thresholds: MirrorThresholds,
                 prefs: FollowerAlertPrefs, startedMs: Long = 0L): FollowerAlertKind? {
        val kind = condition(nowMs, latest, lastAliveMs, thresholds, prefs, startedMs)
        // Sem condição porque ainda não conectou não quer dizer que normalizou.
        isClear = kind == null && latest != null && FollowerState.linkStatus(nowMs, lastAliveMs, prefs.linkTimeoutMin) == LinkStatus.OK
        if (kind == null) { activeKind = null; return null }
        val fire = kind != activeKind || nowMs - lastFiredMs >= prefs.repeatMin * 60_000L
        activeKind = kind
        if (!fire || kind !in prefs.enabled) return null
        lastFiredMs = nowMs
        return kind
    }

    companion object {
        /** Tempo para a primeira conexão depois de ligar o celular, antes de dizer que o link caiu. */
        const val CONNECT_GRACE_MS = 3 * 60_000L

        fun isUrgent(k: FollowerAlertKind) = k == FollowerAlertKind.URGENT_LOW || k == FollowerAlertKind.URGENT_HIGH ||
            k == FollowerAlertKind.LINK_DOWN
    }
}
