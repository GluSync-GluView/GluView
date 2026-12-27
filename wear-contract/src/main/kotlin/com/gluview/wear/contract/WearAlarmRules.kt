package com.gluview.wear.contract

/** O que o relógio já avisou (guardado no relógio, sobrevive a reinício). */
data class WearAlarmState(
    /** Hora da medição da última leitura cuja falta já foi avisada: um aviso por interrupção. */
    val noSignalForMs: Long = 0L,
    /** Última vez que o celular avisou "sem sinal". */
    val phoneStaleAtMs: Long = 0L,
    /** Faixa já avisada (pelo relógio ou pelo celular) e quando. */
    val zone: SnapshotZone? = null,
    val zoneAtMs: Long = 0L,
    /** Buscas seguidas na nuvem que falharam (espaça as próximas). */
    val cloudFailures: Int = 0,
    /** Já avisou que o acesso à nuvem venceu. */
    val credentialWarned: Boolean = false,
    /** Último alerta do celular mostrado aqui (tipo e hora), para a notificação sair quando ele deixar de valer. */
    val phoneAlertKind: String? = null,
    val phoneAlertAtMs: Long = 0L,
)

/**
 * Quando o relógio avisa por conta própria. Regras puras: o celular tem prioridade, e o relógio só fala
 * quando o celular não falou. Na dúvida (sem configuração, sem leitura anterior) não toca nada.
 */
object WearAlarmRules {
    /** O celular avisa no limite; o relógio espera mais isto antes de avisar no lugar dele. */
    const val GRACE_MIN = 2
    /** Leitura do celular mais velha que isto: confere se ele ainda está por perto. */
    const val PHONE_QUIET_MIN = 7
    private const val PHONE_NEAR_RECHECK_MIN = 10
    private const val MIN = 60_000L
    private const val FUTURE_TOLERANCE_MS = 5 * MIN
    private val LOW_ZONES = setOf(SnapshotZone.URGENT_LOW, SnapshotZone.LOW)
    private val HIGH_ZONES = setOf(SnapshotZone.HIGH, SnapshotZone.URGENT_HIGH)

    /** [alarm] = avisar agora; [checkAtMs] = quando conferir de novo (null = nada a esperar). */
    data class NoSignal(val alarm: Boolean, val checkAtMs: Long?)

    fun noSignal(cfg: WearAlarmConfig?, last: WatchFaceSnapshot?, state: WearAlarmState, nowMs: Long): NoSignal {
        if (cfg == null || !cfg.noSignal || last == null) return NoSignal(false, null)
        if (state.noSignalForMs == last.measuredAtMs || state.phoneStaleAtMs > last.measuredAtMs) return NoSignal(false, null)
        // Relógio com hora errada: não dá para medir a idade; confere mais tarde.
        if (last.measuredAtMs > nowMs + FUTURE_TOLERANCE_MS) return NoSignal(false, nowMs + 30 * MIN)
        val due = maxOf(last.measuredAtMs + (last.staleAfterMin + GRACE_MIN) * MIN, cfg.silencedUntilMs, cfg.warmupUntilMs)
        return if (nowMs < due) NoSignal(false, due) else NoSignal(true, null)
    }

    /** Faixa a avisar agora com uma leitura da NUVEM, ou null. A do celular é ele quem avisa. */
    fun lowHigh(cfg: WearAlarmConfig?, last: WatchFaceSnapshot?, state: WearAlarmState, nowMs: Long, hourOfDay: Int): SnapshotZone? {
        if (cfg == null || !cfg.lowHigh || last == null) return null
        if (last.source != SnapshotSource.CLOUD || last.isStale(nowMs) || nowMs < cfg.silencedUntilMs) return null
        val current = zoneOf(cfg, last)
        // Já baixo e caindo rápido: vale também o que a pessoa ligou em "Queda rápida".
        val bands = if (current in LOW_ZONES && last.direction == SnapshotZone.FAST_DROP) listOf(current, SnapshotZone.QUICK_DROP)
            else listOf(current)
        val zone = bands.firstOrNull { it != SnapshotZone.NORMAL && it.name in cfg.vibrations && !cfg.isQuiet(it.name, hourOfDay) }
            ?: return null
        // A mesma baixa pode ter sido avisada como "baixa" (pelo celular) ou como "queda rápida": é um episódio só.
        if (zone != state.zone && current != state.zone) return zone
        return zone.takeIf { cfg.repeatMin > 0 && nowMs - state.zoneAtMs >= cfg.repeatMin * MIN }
    }

    /** Sempre com os limites que a pessoa escolheu no celular, nunca com um padrão. */
    fun zoneOf(cfg: WearAlarmConfig, s: WatchFaceSnapshot): SnapshotZone =
        SnapshotZone.classify(s.sgvMgdl, cfg.urgentLowMgdl, cfg.lowMgdl, cfg.highMgdl, cfg.urgentHighMgdl, s.direction)

    /** Leitura nova (de onde vier): se voltou ao normal, a próxima baixa ou alta avisa de novo. */
    fun afterReading(cfg: WearAlarmConfig?, s: WatchFaceSnapshot, state: WearAlarmState, nowMs: Long): WearAlarmState {
        if (cfg == null) return state
        val zone = zoneOf(cfg, s)
        return when {
            zone == SnapshotZone.NORMAL -> state.copy(zone = null, zoneAtMs = 0L)
            // O celular está vivo e já tratou esta faixa.
            s.source == SnapshotSource.PHONE && zone != state.zone -> state.copy(zone = zone, zoneAtMs = nowMs)
            else -> state
        }
    }

    /** O celular avisou [kind]: o relógio não repete o mesmo aviso. */
    fun afterPhoneAlert(kind: String, state: WearAlarmState, nowMs: Long): WearAlarmState = when {
        kind == WearAlarmConfig.KIND_STALE -> state.copy(phoneStaleAtMs = nowMs)
        else -> SnapshotZone.entries.firstOrNull { it.name == kind && it != SnapshotZone.NORMAL }
            ?.let { state.copy(zone = it, zoneAtMs = nowMs) } ?: state
    }

    /**
     * O alerta do celular na tela do relógio já não vale? Só uma leitura MEDIDA depois dele decide; "sem sinal" acaba
     * com qualquer leitura recente. Previsão de baixa e avisos gerais ficam até a pessoa dispensar.
     */
    fun phoneAlertOver(state: WearAlarmState, s: WatchFaceSnapshot, nowMs: Long): Boolean {
        val kind = state.phoneAlertKind ?: return false
        if (s.isStale(nowMs)) return false
        if (kind == WearAlarmConfig.KIND_STALE) return true
        if (s.measuredAtMs <= state.phoneAlertAtMs) return false
        return when (SnapshotZone.entries.firstOrNull { it.name == kind }) {
            SnapshotZone.LOW, SnapshotZone.URGENT_LOW -> s.zone !in LOW_ZONES
            SnapshotZone.QUICK_DROP -> s.zone !in LOW_ZONES && s.zone != SnapshotZone.QUICK_DROP
            SnapshotZone.HIGH, SnapshotZone.URGENT_HIGH -> s.zone !in HIGH_ZONES
            else -> false
        }
    }

    /** Só busca na nuvem com o celular longe e calado. */
    fun shouldFetch(cfg: WearAlarmConfig?, last: WatchFaceSnapshot?, phoneNear: Boolean, nowMs: Long): Boolean =
        cfg != null && cfg.lowHigh && !phoneNear &&
            (last == null || last.source == SnapshotSource.CLOUD || nowMs - last.measuredAtMs >= PHONE_QUIET_MIN * MIN)

    /** Próxima conferência para baixa e alta: 5 min com o celular longe, 10 e 15 se a nuvem falha. */
    fun nextCloudCheck(cfg: WearAlarmConfig?, last: WatchFaceSnapshot?, state: WearAlarmState, phoneNear: Boolean, nowMs: Long): Long? {
        if (cfg == null || !cfg.lowHigh) return null
        if (last != null && last.source == SnapshotSource.PHONE) {
            val quiet = last.measuredAtMs + PHONE_QUIET_MIN * MIN
            if (quiet > nowMs && last.measuredAtMs <= nowMs + FUTURE_TOLERANCE_MS) return quiet
        }
        if (phoneNear) return nowMs + PHONE_NEAR_RECHECK_MIN * MIN
        return nowMs + when (state.cloudFailures) { 0, 1 -> 5; 2 -> 10; else -> 15 } * MIN
    }
}
