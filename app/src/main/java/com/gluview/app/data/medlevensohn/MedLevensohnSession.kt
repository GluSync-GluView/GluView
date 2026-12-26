package com.gluview.app.data.medlevensohn

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Comandos que o app escreve em f002 (texto claro — o BLE manager cifra com a chave de sessão).
 * Todos levam CRC16-CCITT-false little-endian no fim (`aidexx/crc.cpp: addcrc16`). Os bytes fixos
 * citados no Juggluco (`aidexx/java.cpp`) são a prova do montador: ver `MedLevensohnSessionTest`, e a
 * conferência com uma segunda implementação (T1DMDROID) em `MedLevensohnCrossCheckTest`.
 *
 * Nomes pela FUNÇÃO do comando (plano 27, B2); o nome do Juggluco fica no comentário. O sensor
 * responde com o mesmo código + 0x100 (status 01 = ok, 00 = falhou):
 *
 * | Envia        | Nome aqui              | Juggluco                  | Resposta                          |
 * |--------------|------------------------|---------------------------|-----------------------------------|
 * | 10           | DEVICE_INFO            | cmd0x10                   | 0x110 modelo, versão, dias de vida|
 * | 11           | GET_BROADCAST          | resposta a 0x134          | 0x111 última leitura (LastPast)   |
 * | 20 + hora    | setNewSensor()         | writeTime                 | 0x120 só confirma (ack)           |
 * | 21           | GET_START_TIME         | {0x21,0xb3,0xd5}          | 0x121 hora de início              |
 * | 22           | GET_LAST_ID            | askLastID                 | 0x122 último ID guardado          |
 * | 23 + id      | getHistory()           | askHistory                | 0x123 pedaço do histórico         |
 * | 31 01        | PREPARE_NEW_SENSOR     | resposta a 0x110, time0=1 | 0x131 só confirma (ack)           |
 * | 34 01        | SET_AUTO_UPDATE        | resposta a 0x135          | 0x134 só confirma (ack)           |
 * | 35 01        | SET_DYNAMIC_ADV_MODE   | cmd0x35                   | 0x135 só confirma (ack)           |
 * | F2           | UNPAIR                 | unpaircmd                 | 0x1F2 ok / 0x0F2 falhou           |
 * | F3           | CLEAR                  | clearCMD                  | 0x1F3 ok / 0x0F3 falhou           |
 *
 * 0x120, 0x131, 0x134 e 0x135 não trazem dado: são só a confirmação do comando, e quem decide o
 * próximo passo é a cadeia do Juggluco em [MedLevensohnSession.onMain].
 */
object MedLevensohnCommands {
    fun withCrc(payload: ByteArray): ByteArray {
        val crc = MedLevensohnCrc.crc16CcittFalse(payload)
        return payload + byteArrayOf((crc and 0xFF).toByte(), (crc ushr 8).toByte())
    }

    private fun cmd(vararg b: Int) = withCrc(ByteArray(b.size) { b[it].toByte() })

    /** Pede modelo, versão e dias de vida (Juggluco `cmd0x10`) — início de sessão sem hora conhecida. */
    val DEVICE_INFO = cmd(0x10)
    /** Liga o anúncio dinâmico (Juggluco `cmd0x35`) — início com hora conhecida e resposta a uma hora de início nova. */
    val SET_DYNAMIC_ADV_MODE = cmd(0x35, 0x01)
    /** Pede a hora de início (`0x21`). */
    val GET_START_TIME = cmd(0x21)
    /** Pede o último ID guardado no sensor (Juggluco `askLastID`, `0x22`). */
    val GET_LAST_ID = cmd(0x22)
    /** Prepara o sensor novo para receber a hora (Juggluco: resposta a 0x110 quando `time0 == 1`). */
    val PREPARE_NEW_SENSOR = cmd(0x31, 0x01)
    /** Pede a última leitura (Juggluco: resposta a 0x134). */
    val GET_BROADCAST = cmd(0x11)
    /** Liga o envio automático das leituras em f003 (Juggluco: resposta a 0x135). */
    val SET_AUTO_UPDATE = cmd(0x34, 0x01)
    /** Desparear (Juggluco `unpaircmd`; o T1DMDROID chama de "disconnect"). */
    val UNPAIR = cmd(0xF2)
    /** Limpar o sensor (Juggluco `clearCMD`). */
    val CLEAR = cmd(0xF3)

    /** Pede o histórico a partir do ID [fromId] (Juggluco `askHistory`: `0x23` + u16 LE, mínimo 1). */
    fun getHistory(fromId: Int): ByteArray {
        val id = fromId.coerceIn(1, 0xFFFF)
        return withCrc(byteArrayOf(0x23, (id and 0xFF).toByte(), (id ushr 8).toByte()))
    }

    /** Grava a hora de início = agora (Juggluco `writeTime`, resposta a 0x131): `0x20` + [LocalStartTime]. */
    fun setNewSensor(nowMs: Long, zone: ZoneId): ByteArray =
        withCrc(byteArrayOf(0x20) + LocalStartTime.fromEpoch(nowMs, zone).toBytes())
}

/**
 * Hora local com fuso e horário de verão em quartos de hora (`LocalStartTime` do Juggluco).
 * Layout: ano u16 LE, mês, dia, hora, min, seg, fuso (s8, quartos de hora, sem o verão), verão (u8).
 */
data class LocalStartTime(
    val year: Int, val month: Int, val day: Int,
    val hour: Int, val minute: Int, val second: Int,
    val timeZoneQuarterHours: Int, val dstQuarterHours: Int
) {
    /** Epoch em segundos; 0 quando o sensor ainda não tem hora (ano < 2010). */
    fun epochSeconds(): Long {
        if (year < 2010) return 0L
        val wall = runCatching { LocalDateTime.of(year, month, day, hour, minute, second) }.getOrNull() ?: return 0L
        val offsetMin = 15 * (timeZoneQuarterHours + dstQuarterHours)
        return wall.toEpochSecond(ZoneOffset.UTC) - offsetMin * 60L
    }

    fun toBytes(): ByteArray = byteArrayOf(
        (year and 0xFF).toByte(), (year ushr 8).toByte(), month.toByte(), day.toByte(),
        hour.toByte(), minute.toByte(), second.toByte(), timeZoneQuarterHours.toByte(), dstQuarterHours.toByte()
    )

    companion object {
        const val SIZE = 9

        fun parse(b: ByteArray, offset: Int): LocalStartTime? {
            if (b.size < offset + SIZE) return null
            return LocalStartTime(
                year = (b[offset].toInt() and 0xFF) or ((b[offset + 1].toInt() and 0xFF) shl 8),
                month = b[offset + 2].toInt() and 0xFF, day = b[offset + 3].toInt() and 0xFF,
                hour = b[offset + 4].toInt() and 0xFF, minute = b[offset + 5].toInt() and 0xFF,
                second = b[offset + 6].toInt() and 0xFF,
                timeZoneQuarterHours = b[offset + 7].toInt(), // com sinal
                dstQuarterHours = b[offset + 8].toInt() and 0xFF
            )
        }

        /** `from_t_time`: hora local do aparelho, verão = 4 quartos de hora quando ativo. */
        fun fromEpoch(epochMs: Long, zone: ZoneId): LocalStartTime {
            val instant = Instant.ofEpochMilli(epochMs)
            val local = LocalDateTime.ofInstant(instant, zone)
            val rules = zone.rules
            val dst = if (rules.isDaylightSavings(instant)) 4 else 0
            val totalQuarters = rules.getOffset(instant).totalSeconds / (15 * 60)
            return LocalStartTime(local.year, local.monthValue, local.dayOfMonth, local.hour, local.minute, local.second,
                totalQuarters - dst, dst)
        }
    }
}

/** Leitura que a sessão manda gravar. [id] = minutos desde o início do sensor. */
data class MedLevReading(
    val id: Int,
    val mgdl: Int,
    /** Tendência em décimos de mg/dL/min (null no histórico). */
    val trendTenths: Int?,
    /** Veio da leitura ao vivo (f003) ou da última leitura (0x111). */
    val live: Boolean
)

enum class MedLevNotice {
    SENSOR_ENDED, UNPAIRED, UNPAIR_FAILED, CLEARED, CLEAR_FAILED, START_TIME_CHANGED,
    /** O sensor pediu para ser ativado de novo (sem hora), mas já tinha hora de início neste celular. */
    ACTIVATION_REFUSED,
    /** O sensor diz ter começado antes do que este celular guardou: as leituras dele não casam com as gravadas. */
    START_TIME_OLDER
}

/**
 * Estado da sessão com o sensor (o que o Juggluco guarda em `aidexXstream` + `aidexXdat`).
 * [startSec] e [lastReceivedId] são persistidos entre conexões; o resto vale por conexão.
 */
data class MedLevState(
    val hasTime: Boolean = false,
    /** Início do sensor (epoch s), vindo do 0x121. 0 = desconhecido. */
    val startSec: Long = 0L,
    /**
     * Quanto a hora deste celular está à frente da que o sensor recebeu ao ser ativado. [startSec] é o do sensor (ele
     * o repete a cada conexão) e não muda com o relógio do celular.
     */
    val clockOffsetSec: Long = 0L,
    /** 0 = normal; 1 = sensor sem hora (0x121 com ano < 2010); 2 = depois de 0x120. */
    val time0: Int = 0,
    /** Sessão aberta sem chave salva + pareamento (`keywhenconnecting == false`). */
    val unbonded: Boolean = true,
    /** Último ID gravado (histórico contínuo). -1 = nenhum. */
    val lastReceivedId: Int = -1,
    /** Recebidos depois de um buraco: [lastReceivedId] passa por cima deles quando o histórico o preenche. */
    val ahead: Set<Int> = emptySet(),
    /** Último ID que o sensor diz ter (0x122/0x111). */
    val lastHistoricPos: Int = 0,
    val unpairPending: Boolean = false,
    val clearPending: Boolean = false
) {
    /** Início do sensor na hora deste celular. */
    val phoneStartSec: Long get() = startSec + clockOffsetSec

    /** [id] chegou: o cursor anda até o fim do trecho sem buracos. */
    fun received(id: Int): MedLevState {
        if (id <= lastReceivedId) return this
        val known = ahead + id
        var last = lastReceivedId
        while (last + 1 in known) last++
        return copy(lastReceivedId = last, ahead = known.filterTo(HashSet()) { it > last })
    }
}

/**
 * Resposta 0x110 (Juggluco `deviceInfo`: só vai para o log, não muda o fluxo). Layout igual nos dois
 * códigos: modelo u16, versão em 4 bytes, dias de vida, modelo 2 e nome com até 10 caracteres.
 */
data class MedLevDeviceInfo(val model: Int, val firmware: String, val lifeDays: Int, val model2: Int, val name: String) {
    companion object {
        /** [plain] como chega de f002, com o CRC16 no fim; null se não for um 0x110 íntegro. */
        fun parse(plain: ByteArray): MedLevDeviceInfo? {
            if (plain.size < 12 || !MedLevensohnSession.crcOk(plain)) return null
            if ((plain[0].toInt() and 0xFF) != 0x10 || (plain[1].toInt() and 0xFF) != 0x01) return null
            fun b(i: Int) = plain[i].toInt() and 0xFF
            val nameEnd = minOf(20, plain.size - 2)
            val name = (10 until nameEnd).map { plain[it] }.takeWhile { it != 0.toByte() }
                .toByteArray().toString(Charsets.US_ASCII).trimEnd()
            return MedLevDeviceInfo(b(2) or (b(3) shl 8), "${b(4)}.${b(5)}.${b(6)}.${b(7)}", b(8), b(9), name)
        }
    }
}

/**
 * Vigia de conexão muda (plano 27, B5) — porte do Juggluco: sem glicemia por `Notify.glucosetimeout`
 * (30 × 11 s = 330 s), o alarme de perda (`GlucoseAlarms.handlealarm`) chama
 * `SensorBluetooth.reconnectall()`, e `SuperGattCallback.reconnect` derruba e refaz a conexão aberta há
 * mais de 60 s. Só a leitura ao vivo (f003) conta, como no Juggluco (`handleGlucoseResult`). Antes o
 * GluView esperava para sempre numa conexão que ficasse de pé sem mandar nada.
 */
object MedLevWatchdog {
    const val NO_LIVE_MS = 330_000L
    const val MIN_CONNECTED_MS = 60_000L

    /** [connectedAtMs] 0 = sem conexão; [lastLiveAtMs] 0 = nenhuma f003 nesta conexão. Mesmo relógio nos três. */
    fun shouldReconnect(nowMs: Long, connectedAtMs: Long, lastLiveAtMs: Long): Boolean {
        if (connectedAtMs <= 0L || nowMs - connectedAtMs <= MIN_CONNECTED_MS) return false
        return nowMs - maxOf(lastLiveAtMs, connectedAtMs) >= NO_LIVE_MS
    }
}

/** Resultado de processar uma mensagem: novo estado, resposta (texto claro), leituras e avisos. */
data class MedLevStep(
    val state: MedLevState,
    val reply: ByteArray? = null,
    val disconnect: Boolean = false,
    val readings: List<MedLevReading> = emptyList(),
    val notice: MedLevNotice? = null,
    /** Apagar a chave-mestra (depois de "limpar" o sensor). */
    val forgetKey: Boolean = false
)

/**
 * Máquina de estados do canal f002 e da leitura ao vivo f003 — porte fiel de
 * `aidexx/java.cpp` (`aidexXprocessHistoryData`, `aidexXprocessCurrentData`, `aidexXstartCommand`
 * e auxiliares `deviceInfo`, `onceOld`, `receiveLocalStarttime`, `lastValue`, `getPastValues`,
 * `writeTime`, `whenPresent`). Pura: sem Bluetooth, sem relógio próprio (recebe [nowMs]).
 */
object MedLevensohnSession {
    const val LOWEST_MGDL = 18   // aidexXlowest
    const val HIGHEST_MGDL = 800 // aidexXhighest
    private const val CURRENT_SIZE = 15

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)

    /**
     * Glicemia que pode ser gravada: válida E dentro de 18–800 mg/dL (`validGlucose` do Juggluco).
     * O Juggluco só aplica a faixa no histórico; ao vivo e no 0x111 aceita qualquer valor válido abaixo
     * de 1023. Plano 27, B5: aqui a faixa vale nos três (falha fechada, como no T1DMDROID) — um 10 ou
     * um 900 "válido" é defeito do sensor, não leitura, e não pode virar alarme nem valor atual.
     */
    private fun plausible(valid: Boolean, mgdl: Int) = valid && mgdl in LOWEST_MGDL..HIGHEST_MGDL

    /** true quando os 2 últimos bytes são o CRC16 (LE) do resto. */
    fun crcOk(plain: ByteArray): Boolean {
        if (plain.size < 3) return false
        val n = plain.size - 2
        return MedLevensohnCrc.crc16CcittFalse(plain, 0, n) == u16(plain, n)
    }

    /**
     * Comando depois de derivar a chave de sessão (`aidexXstartCommand`). [hasKey] = a conexão começou
     * com chave-mestra salva E pareado (`keywhenconnecting`).
     */
    fun startCommand(state: MedLevState, hasKey: Boolean): Pair<MedLevState, ByteArray> {
        val next = state.copy(unbonded = !hasKey)
        val cmd = when {
            state.clearPending -> MedLevensohnCommands.CLEAR
            state.unpairPending -> MedLevensohnCommands.UNPAIR
            hasKey && state.hasTime -> MedLevensohnCommands.SET_DYNAMIC_ADV_MODE
            else -> MedLevensohnCommands.DEVICE_INFO
        }
        return next to cmd
    }

    /** Uma mensagem decifrada de f002. [bondedNow] = o Android já tem o pareamento. */
    fun onMain(plain: ByteArray, state: MedLevState, bondedNow: Boolean, nowMs: Long, zone: ZoneId): MedLevStep {
        // CRC errado: o Juggluco devolve nullptr, e a camada Java desconecta.
        if (plain.size < 2 || !crcOk(plain)) return MedLevStep(state, disconnect = true)
        return when (u16(plain, 0)) {
            0x110 -> deviceInfo(state)
            0x111 -> onceOld(plain, state)
            0x020, 0x120 -> MedLevStep(state.copy(time0 = 2), reply = MedLevensohnCommands.GET_START_TIME)
            0x121 -> receiveStartTime(plain, state, bondedNow)
            0x122 -> lastValue(plain, state)
            0x123 -> pastValues(plain, state)
            0x124 -> MedLevStep(state)
            0x131 -> if (state.startSec > 0) refuseActivation(state)
                     else MedLevStep(state, reply = MedLevensohnCommands.setNewSensor(nowMs, zone))
            0x134 -> MedLevStep(state, reply = MedLevensohnCommands.GET_BROADCAST)
            0x135 -> MedLevStep(state, reply = MedLevensohnCommands.SET_AUTO_UPDATE)
            0x1F2 -> MedLevStep(state.copy(unpairPending = false), disconnect = true, notice = MedLevNotice.UNPAIRED)
            0x0F2 -> MedLevStep(state.copy(unpairPending = false), disconnect = true, notice = MedLevNotice.UNPAIR_FAILED)
            0x1F3 -> MedLevStep(state.copy(clearPending = false, hasTime = false), disconnect = true,
                notice = MedLevNotice.CLEARED, forgetKey = true)
            0x0F3 -> MedLevStep(state.copy(clearPending = false), disconnect = true, notice = MedLevNotice.CLEAR_FAILED)
            else -> MedLevStep(state) // opcode desconhecido: sizeZero (não responde, segue conectado)
        }
    }

    /** `deviceInfo` (0x110). */
    private fun deviceInfo(s: MedLevState): MedLevStep = when {
        s.time0 == 1 && s.startSec > 0 -> refuseActivation(s)
        s.time0 == 1 -> MedLevStep(s, reply = MedLevensohnCommands.PREPARE_NEW_SENSOR)
        s.time0 == 0 && s.hasTime && !s.unbonded -> MedLevStep(s, reply = MedLevensohnCommands.SET_DYNAMIC_ADV_MODE)
        else -> MedLevStep(s, reply = MedLevensohnCommands.GET_START_TIME)
    }

    /**
     * Plano 27, B3 — proteção do GluView (o Juggluco não tem; o T1DMDROID tem a mesma regra): um sensor
     * que já teve hora de início neste celular ([MedLevState.startSec] > 0) NUNCA recebe 0x31 nem 0x20,
     * que o reiniciariam como sensor novo. Uma resposta "sem hora" de um sensor em uso é tratada como
     * dúvida: não responde, avisa e desconecta; [MedLevState.time0] volta a 0 para a próxima conexão
     * perguntar a hora de novo. Sensor novo de verdade tem outro serial e chega com `startSec == 0`.
     */
    private fun refuseActivation(s: MedLevState) =
        MedLevStep(s.copy(time0 = 0), disconnect = true, notice = MedLevNotice.ACTIVATION_REFUSED)

    /** Pede o próximo pedaço do histórico, se houver (`whenPresent`). */
    private fun whenPresent(s: MedLevState): ByteArray? {
        val nextId = s.lastReceivedId + 1
        return if (nextId < s.lastHistoricPos) MedLevensohnCommands.getHistory(nextId) else null
    }

    /** `onceOld` (0x111): última leitura guardada no sensor. */
    private fun onceOld(plain: ByteArray, state: MedLevState): MedLevStep {
        val cur = LastPastGlucose.parse(plain, 2) ?: return MedLevStep(state, disconnect = true)
        val id = cur.minFromStart
        var s = state
        val readings = mutableListOf<MedLevReading>()
        if (id > s.lastReceivedId) {
            if (s.hasTime && plausible(cur.valid, cur.glucoseMgDl)) {
                readings += MedLevReading(id, cur.glucoseMgDl, cur.trend, live = true)
                s = s.received(id)
            }
            s = s.copy(lastHistoricPos = id)
        } else if (id < s.lastReceivedId) {
            s = s.copy(hasTime = false) // sensor andou para trás: pede a hora de novo
        } else {
            s = s.copy(lastHistoricPos = id)
        }
        if (cur.minFromStart == 0 && s.hasTime) return MedLevStep(s, disconnect = true, readings = readings)
        if (!s.hasTime) return MedLevStep(s, reply = MedLevensohnCommands.GET_START_TIME, readings = readings)
        return MedLevStep(s, reply = whenPresent(s), readings = readings)
    }

    /** `receiveLocalStarttime` (0x121). */
    private fun receiveStartTime(plain: ByteArray, state: MedLevState, bondedNow: Boolean): MedLevStep {
        val lst = LocalStartTime.parse(plain, 2) ?: return MedLevStep(state, disconnect = true)
        val newStart = lst.epochSeconds()
        if (newStart == 0L) return MedLevStep(state.copy(time0 = 1), disconnect = true)
        var s = state.copy(time0 = 0)
        var newTime = false
        var notice: MedLevNotice? = null
        when {
            s.startSec == newStart -> Unit
            s.startSec == 0L || s.lastReceivedId < 0 -> {
                s = s.copy(startSec = newStart, ahead = emptySet()); newTime = true
            }
            s.startSec < newStart -> {
                // Sensor recontou a partir de um início mais novo: os IDs passam a valer a partir dele.
                val shift = ((newStart - s.startSec) / 60).toInt()
                s = s.copy(
                    startSec = newStart,
                    lastReceivedId = (s.lastReceivedId - shift).coerceAtLeast(-1),
                    ahead = emptySet(),
                    lastHistoricPos = (s.lastHistoricPos - shift).coerceAtLeast(0)
                )
                newTime = true; notice = MedLevNotice.START_TIME_CHANGED
            }
            else -> return MedLevStep(s, disconnect = true, notice = MedLevNotice.START_TIME_OLDER)
        }
        s = s.copy(hasTime = true)
        if (s.unbonded && bondedNow) return MedLevStep(s, disconnect = true, notice = notice)
        return MedLevStep(s, reply = if (newTime) MedLevensohnCommands.SET_DYNAMIC_ADV_MODE else MedLevensohnCommands.GET_LAST_ID, notice = notice)
    }

    /** `lastValue` (0x122): quantos IDs o sensor guarda. */
    private fun lastValue(plain: ByteArray, state: MedLevState): MedLevStep {
        if (plain.size < 8) return MedLevStep(state)
        val mid = u16(plain, 2) or (u16(plain, 4) shl 16)
        if (mid != 0x10001) return MedLevStep(state)
        val lastOnSensor = u16(plain, plain.size - 4)
        val s = state.copy(lastHistoricPos = lastOnSensor)
        return MedLevStep(s, reply = whenPresent(s))
    }

    /** `getPastValues` (0x123): um pedaço do histórico (1 valor por minuto a partir de startID). */
    private fun pastValues(plain: ByteArray, state: MedLevState): MedLevStep {
        if (plain.size < 6) return MedLevStep(state)
        val startId = u16(plain, 2)
        val count = (plain.size - 6) / 2
        var curId = startId
        if (curId <= state.lastReceivedId) {
            return if (startId != 0) MedLevStep(state) else MedLevStep(state.copy(hasTime = false), disconnect = true)
        }
        val readings = mutableListOf<MedLevReading>()
        for (i in 0 until count) {
            val word = u16(plain, 4 + i * 2)
            val valid = (word shr 15) and 1 != 0
            val mgdl = word and 0x3FF
            if (state.hasTime && plausible(valid, mgdl)) {
                readings += MedLevReading(curId, mgdl, null, live = false)
            }
            curId++
        }
        // Os que já tinham chegado ao vivo depois do buraco não são pedidos outra vez.
        val s = state.copy(lastReceivedId = curId - 2, ahead = state.ahead.filterTo(HashSet()) { it > curId - 1 }).received(curId - 1)
        return MedLevStep(s, reply = whenPresent(s), readings = readings)
    }

    /**
     * Leitura ao vivo decifrada de f003 (`aidexXprocessCurrentData` + `saveCurrent` + `saveGlucose`).
     * Desconecta quando o CRC não bate, quando não há hora de início (o Juggluco faz o mesmo) e quando
     * o sensor avisa que acabou (tipo 3).
     */
    fun onCurrent(plain: ByteArray, state: MedLevState, nowMs: Long): MedLevStep {
        if (plain.size < 2 || !crcOk(plain)) return MedLevStep(state, disconnect = true)
        val type = plain[0].toInt() and 0xFF
        if (type != 1 && type != 3) return MedLevStep(state)
        if (plain.size - 2 != CURRENT_SIZE) return MedLevStep(state)
        val cur = CurrentGlucose.parse(plain) ?: return MedLevStep(state)
        if (!state.hasTime) return MedLevStep(state, disconnect = true)
        // "No futuro" = a hora do celular está atrás da do sensor: a leitura vale, com a hora de agora
        // ([readingTimeMs]), e a fonte acerta a diferença. Descartada, o app ficava sem glicemia nenhuma.
        var s = state
        val readings = mutableListOf<MedLevReading>()
        if (plausible(cur.valid, cur.glucoseMgDl)) {
            readings += MedLevReading(cur.minFromStart, cur.glucoseMgDl, cur.trend, live = true)
            s = s.received(cur.minFromStart)
        }
        return if (type == 3) MedLevStep(s, disconnect = true, readings = readings, notice = MedLevNotice.SENSOR_ENDED)
        else MedLevStep(s, readings = readings)
    }

    /** Hora de uma leitura: início + minutos, nunca mais que 30 s no futuro (`saveGlucose`). */
    fun readingTimeMs(state: MedLevState, id: Int, nowMs: Long): Long =
        minOf((state.phoneStartSec + id * 60L) * 1000L, nowMs)
}
