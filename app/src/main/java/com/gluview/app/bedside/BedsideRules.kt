package com.gluview.app.bedside

import com.gluview.app.domain.model.GlucoseZone

/** Por onde a leitura chega ao celular da cabeceira (linha de "saúde" da tela). */
enum class BedsideSource {
    /** Sensor lido por este mesmo celular (Bluetooth/NFC/notificação). */
    SENSOR,
    /** Conta de paciente lendo do GluSync (pela internet). */
    GLUSYNC,
    /** Conta de seguidor: o paciente ativo, pelo GluSync (pela internet). */
    FOLLOWER,
    /** Espelho na rede de casa, sem servidor (plano 21, F2). */
    MIRROR,
    /** Nightscout, Juggluco ou xDrip+ lidos direto por este celular; só para ver. */
    DIRECT
}

/** Situação da ligação com o celular do paciente. NA = não se aplica (sensor neste celular). */
enum class LinkHealth { OK, DOWN, NA }

/**
 * O que faz o modo cabeceira tocar, na ordem de importância: só um toca por vez, o mais importante.
 * Hipo e queda rápida vêm antes de "sem conexão"; sem conexão vem antes de "sem leitura" porque diz
 * o porquê (e as leituras param junto).
 */
enum class BedsideAlarm {
    URGENT_LOW, LOW, QUICK_DROP, NO_LINK, NO_DATA, URGENT_HIGH, HIGH, BATTERY_LOW, CHARGER_OFF;

    val isGlucose: Boolean get() = this in GLUCOSE

    companion object {
        private val GLUCOSE = setOf(URGENT_LOW, LOW, QUICK_DROP, URGENT_HIGH, HIGH)

        fun ofZone(zone: GlucoseZone): BedsideAlarm? = when (zone) {
            GlucoseZone.URGENT_LOW -> URGENT_LOW
            GlucoseZone.LOW -> LOW
            GlucoseZone.QUICK_DROP -> QUICK_DROP
            GlucoseZone.HIGH -> HIGH
            GlucoseZone.URGENT_HIGH -> URGENT_HIGH
            else -> null
        }
    }
}

/** Tudo que a regra precisa saber agora, já resolvido (puro, para teste). */
data class BedsideInput(
    val nowMs: Long,
    /** Hora da leitura mais nova (0 = nenhuma). */
    val readingAtMs: Long,
    val zone: GlucoseZone?,
    /** Faixas que podem tocar (as que têm algum alerta ligado em Alertas). */
    val zonesAllowed: Set<GlucoseZone>,
    val link: LinkHealth,
    /** Quando a tela abriu: sem leitura nenhuma, "sem leitura" conta a partir daqui. */
    val openedAtMs: Long,
    val charging: Boolean?,
    val batteryPct: Int?,
    val night: Boolean,
    /** Seta ↓↓: já baixo e caindo rápido, a faixa "Queda rápida" também vale. */
    val fastDrop: Boolean = false
)

object BedsideRules {
    /** Bateria deste celular que já pede carregador. */
    const val BATTERY_LOW_PCT = 15
    /** Toque na tela durante o alarme cala ESTE alarme por este tempo (se continuar, volta). */
    const val ACK_MIN = 5
    /** Seguidor/GluSync: sem contato com a nuvem há este tempo = sem conexão. */
    const val LINK_DOWN_MIN = 10

    /** Minuto do dia dentro da noite [start, end). Atravessa a meia-noite quando start > end. */
    fun isNight(minuteOfDay: Int, start: Int, end: Int): Boolean = when {
        start == end -> false
        start < end -> minuteOfDay in start until end
        else -> minuteOfDay >= start || minuteOfDay < end
    }

    /** Idade da leitura em minutos inteiros (sem leitura: desde que a tela abriu). */
    fun ageMinutes(input: BedsideInput): Long {
        val since = if (input.readingAtMs > 0) input.readingAtMs else input.openedAtMs
        return ((input.nowMs - since).coerceAtLeast(0L)) / 60_000L
    }

    /** O alarme mais importante agora, ou null. Não olha silêncio (isso é [shouldRing]). */
    fun evaluate(input: BedsideInput, cfg: BedsideConfig): BedsideAlarm? {
        val found = mutableListOf<BedsideAlarm>()
        val age = ageMinutes(input)
        val fresh = input.readingAtMs > 0 && age < cfg.noDataMin
        // Faixa só com leitura recente: uma hipo de 40 min atrás não é a glicemia de agora.
        if (cfg.alarmGlucose && fresh) {
            val bands = listOfNotNull(input.zone, GlucoseZone.QUICK_DROP.takeIf { input.fastDrop })
            bands.firstOrNull { it in input.zonesAllowed }?.let(BedsideAlarm::ofZone)?.let(found::add)
        }
        if (cfg.alarmNoLink && input.link == LinkHealth.DOWN) found += BedsideAlarm.NO_LINK
        if (cfg.alarmNoData && age >= cfg.noDataMin) found += BedsideAlarm.NO_DATA
        if (cfg.alarmPower) {
            val pct = input.batteryPct
            if (input.charging == false && pct != null && pct <= BATTERY_LOW_PCT) found += BedsideAlarm.BATTERY_LOW
            // De dia tirar do carregador é normal; à noite, o celular da cabeceira desliga sozinho.
            if (input.charging == false && input.night) found += BedsideAlarm.CHARGER_OFF
        }
        return found.minByOrNull { it.ordinal }
    }

    /**
     * Toca agora? Não com o silêncio geral ligado (botões 15/30 min, também o da Home e da pulseira),
     * nem com ESTE alarme reconhecido por toque há menos de [ACK_MIN] min.
     */
    fun shouldRing(alarm: BedsideAlarm?, nowMs: Long, silencedUntilMs: Long, ack: Ack?): Boolean {
        if (alarm == null) return false
        if (nowMs < silencedUntilMs) return false
        if (ack != null && ack.alarm == alarm && nowMs < ack.untilMs) return false
        return true
    }

    /** Início e fim da noite: do perfil (dormir → acordar) ou o horário próprio do modo. */
    fun nightWindow(cfg: BedsideConfig, bedTimeMin: Int, wakeTimeMin: Int): Pair<Int, Int> =
        if (cfg.nightFromProfile) bedTimeMin to wakeTimeMin else cfg.nightStartMin to cfg.nightEndMin

    /**
     * Ligou no carregador: abre a cabeceira sozinha? Só com a opção ligada (vem desligada), dentro da
     * noite e com "sobrepor a outros apps" concedido — sem ela o Android não deixa abrir tela a partir
     * do serviço.
     */
    fun shouldAutoOpen(cfg: BedsideConfig, bedTimeMin: Int, wakeTimeMin: Int, minuteOfDay: Int, canDrawOverlays: Boolean): Boolean {
        if (!cfg.autoOpenOnCharge || !canDrawOverlays) return false
        val (start, end) = nightWindow(cfg, bedTimeMin, wakeTimeMin)
        return isNight(minuteOfDay, start, end)
    }

    /** Quanto esperar antes de cada tentativa de reabrir (o Android recém-ligado ainda está ocupado). */
    val REOPEN_DELAYS_SEC = listOf(5, 30, 120)
    /** Cabeceira vista há mais tempo que isto não volta: já é outra noite. */
    const val REOPEN_MAX_AGE_MS = 24 * 3_600_000L

    enum class Reopen { NO, NOTIFY, OPEN }

    /**
     * O serviço acabou de subir (celular reiniciou, app atualizou ou o Android matou o processo): a
     * cabeceira deve voltar? Só com a opção ligada e se ela estava aberta sem a pessoa ter saído. Sem
     * "sobrepor a outros apps" ou fora do carregador o app avisa em vez de abrir sozinho.
     */
    fun shouldReopen(cfg: BedsideConfig, wasOpen: Boolean, lastSeenMs: Long, nowMs: Long,
                     canDrawOverlays: Boolean, pluggedIn: Boolean): Reopen = when {
        !cfg.returnAfterRestart || !wasOpen -> Reopen.NO
        nowMs - lastSeenMs > REOPEN_MAX_AGE_MS -> Reopen.NO
        canDrawOverlays && pluggedIn -> Reopen.OPEN
        else -> Reopen.NOTIFY
    }

    /** Brilho da janela: alarme acende tudo; noite no mínimo; dia segue o sistema (null). */
    fun brightness(night: Boolean, ringing: Boolean): Float? = when {
        ringing -> 1f
        night -> MIN_BRIGHTNESS
        else -> null
    }

    /** O menor brilho que ainda deixa o número legível no escuro (0 apaga a tela em alguns aparelhos). */
    const val MIN_BRIGHTNESS = 0.02f

    data class Ack(val alarm: BedsideAlarm, val untilMs: Long)
}
