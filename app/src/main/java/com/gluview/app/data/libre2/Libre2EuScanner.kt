package com.gluview.app.data.libre2

import android.content.Context
import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.NfcV
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.sibionics.SibionicsSensorStatus
import com.gluview.app.util.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Código do scan NFC do Libre 2 europeu, com o significado do `nfcdata` do Juggluco (g.cpp):
 * `status << 16 | mg/dL`, e no aquecimento `minutos que faltam << 24`. Vem de [Libre2Native.euProcessScan].
 */
data class Libre2EuScanResult(
    val code: Int,
    /** Glicemia com a taxa da Abbott (só quando [mgdl] != 0). */
    val reading: Libre2Reading?,
    val sensorStartMs: Long
) {
    /** `ret & 0xFF` do ScanNfcV: o caso do switch (inclui o bit 0x80). */
    val status: Int get() = (code ushr 16) and 0xFF
    /** O caso sem o bit 0x80. */
    val kind: Int get() = status and 0x7F
    /** 0x85/0x87: ligar o streaming antes de mostrar o resultado. */
    val enableStreaming: Boolean get() = (status and 0x80) != 0
    /** `value` do ScanNfcV: glicemia em mg/dL (0 = sem glicemia). */
    val mgdl: Int get() = code and 0xFFFF
    /** Aquecimento (status 5): minutos que faltam. */
    val warmupMinutesLeft: Int get() = code ushr 24

    companion object {
        const val GLUCOSE = 0             // glicemia; streaming já ligado
        const val PROCESSING_ERROR = 2    // "Data processing Error"
        const val NEEDS_ACTIVATION = 3    // sensor novo: ativar e ligar o streaming
        const val ENDED = 4               // "Sensor has definitely ended"
        const val WARMUP = 5              // "Sensor ready in %d minutes"
        const val SENSOR_ERROR = 6        // "Sensor Error (373)"
        const val INITIALIZED = 7         // "New Sensor initialized"
        const val GLUCOSE_ENABLE = 8      // glicemia; religar o streaming
        const val REPLACE_SENSOR = 13     // SAS_SENSOR_TERMINATED, "Replace Sensor (365)"
        const val SENSOR_REMOVED = 14     // SAS_SENSOR_REMOVED, "Replace Sensor (368)"

        fun fromNative(values: LongArray): Libre2EuScanResult? {
            if (values.size < 3) return null
            val code = values[0].toInt()
            return Libre2EuScanResult(
                code = code,
                reading = if ((code and 0xFFFF) != 0) decodeLibre2EuReading(values[1]) else null,
                sensorStartMs = if (values[2] > 0) values[2] * 1000L else 0L
            )
        }
    }
}

/**
 * Glicemia empacotada pelo nativo europeu (Juggluco g.cpp `glucoselong`): bits 0-31 = mg/dL×10,
 * bits 32-47 = taxa×1000 (short com sinal), bits 48+ = alarme. Taxa -32768 = o algoritmo ainda não tem
 * tendência (marcador do Juggluco) → NaN, sem seta. 0 = sem glicemia.
 */
internal fun decodeLibre2EuReading(res: Long): Libre2Reading? {
    val glumgL = (res and 0xFFFFFFFFL).toInt()
    if (glumgL <= 0) return null
    val rate16 = ((res shr 32) and 0xFFFFL).toShort()
    val rate = if (rate16 == Short.MIN_VALUE) Float.NaN else rate16 / 1000.0f
    val alarm = ((res shr 48) and 0xFFL).toInt()
    return Libre2Reading(mgdl = Math.round(glumgL / 10.0f), rate = rate, alarm = alarm)
}

/**
 * Seta pela taxa da Abbott (mg/dL por minuto), com os limites do Juggluco (glucose.cpp getdeltaindex):
 * ≥ 3 ↑↑, ≥ 2 ↑, ≥ 1 ↗, > -1 →, > -2 ↘, > -3 ↓, senão ↓↓; sem taxa (NaN) não há seta.
 * O Juggluco compara `rate > 3` onde a tabela pede `rate > -3`, e por isso nunca mostra ↓ (vai direto
 * a ↓↓ abaixo de -2); aqui vale a simetria que a tabela pretende.
 */
internal fun libre2EuArrow(rate: Float): String = when {
    rate.isNaN() -> ""
    rate >= 3f   -> "↑↑"
    rate >= 2f   -> "↑"
    rate >= 1f   -> "↗"
    rate > -1f   -> "→"
    rate > -2f   -> "↘"
    rate > -3f   -> "↓"
    else         -> "↓↓"
}

/**
 * Início suposto de um sensor cujo início ninguém guardou: o Libre 2 só mede depois da primeira hora, então a
 * glicemia de [atMs] prova que o aquecimento acabou. Supor "começou agora" faria a calculadora esperar uma hora.
 */
internal fun libre2OldestStart(atMs: Long): Long = atMs - SibionicsSensorStatus.WARMUP_MINUTES * 60_000L

/** O resultado de encostar o celular num Libre 2 europeu — o que o `ScanNfcV` do Juggluco mostra. */
data class Libre2EuScanOutcome(
    val kind: Kind,
    val serial: String,
    /** Glicemia desta leitura, com a taxa da Abbott (só em [Kind.GLUCOSE]). */
    val reading: Libre2Reading? = null,
    /** [Kind.WARMUP]: minutos até a primeira glicemia. */
    val warmupMinutesLeft: Int = 0,
    val sensorStartMs: Long = 0L,
    /** É o sensor que o GluView acompanha (o salvo, ou o que passou a ser agora). */
    val activeSensor: Boolean = false,
    /** O streaming foi ligado agora por NFC e a sessão salva: o serviço tem de reconectar. */
    val streamingEnabled: Boolean = false,
    /** Tentou ligar o streaming e o sensor não confirmou. */
    val streamingFailed: Boolean = false,
    /** O sensor não tem streaming (a biblioteca não deu o payload; Juggluco bluetoothOn = 2). */
    val noStreaming: Boolean = false,
    /** [Kind.REPLACE_SENSOR]: o código da Abbott (365 = LSA detectado, 368 = sensor removido). */
    val replaceCode: Int = 0,
    /** A sessão do Bluetooth mudou (streaming ligado agora, ou o sensor passou a terminado): reiniciar o serviço. */
    val restartService: Boolean = false,
    /** Código do processScan (diagnóstico). */
    val code: Int = 0,
    /** [Kind.NEW_SENSOR]: o que a confirmação da pessoa vai ativar. */
    val uidHex: String = ""
) {
    enum class Kind {
        GLUCOSE,            // glicemia
        NEW_SENSOR,         // sensor novo, ainda não ativado: a pessoa confirma e encosta de novo
        ACTIVATED,          // sensor novo ativado agora: encostar de novo
        ACTIVATION_FAILED,  // o sensor não confirmou a ativação
        WARMUP,             // aquecendo ("Sensor ready in %d minutes")
        INITIALIZED,        // algoritmo inicializado agora ("New Sensor initialized")
        ENDED,              // "Sensor has definitely ended"
        SENSOR_ERROR,       // sem glicemia nesta leitura ("Sensor Error (373)")
        REPLACE_SENSOR,     // "Replace Sensor (365/368)"
        PROCESSING_ERROR    // "Data processing Error"
    }
}

/**
 * A tabela do `ScanNfcV.scan` do Juggluco: o que fazer com o código de [Libre2EuScanResult].
 * ```
 *   8      glicemia; ligar o streaming (mayEnablestreaming)
 *   4      sensor terminou
 *   3      sensor novo (sem glicemia): AlgNfcV.activate = ativação + ligar o streaming
 *   0x85   ligar o streaming, depois o caso 5 (aquecendo)
 *   0x87   ligar o streaming, depois o caso 7 (inicializado)
 *   outros glicemia se houver valor; senão a mensagem de erro do código
 * ```
 */
object Libre2EuScanPolicy {
    data class Plan(
        val kind: Libre2EuScanOutcome.Kind,
        val activate: Boolean = false,
        val enableStreaming: Boolean = false
    )

    fun plan(result: Libre2EuScanResult): Plan = when (result.status) {
        Libre2EuScanResult.GLUCOSE_ENABLE -> Plan(Libre2EuScanOutcome.Kind.GLUCOSE, enableStreaming = true)
        Libre2EuScanResult.ENDED -> Plan(Libre2EuScanOutcome.Kind.ENDED)
        Libre2EuScanResult.NEEDS_ACTIVATION ->
            if (result.mgdl == 0) Plan(Libre2EuScanOutcome.Kind.ACTIVATED, activate = true)
            else Plan(Libre2EuScanOutcome.Kind.GLUCOSE)
        0x80 or Libre2EuScanResult.WARMUP -> Plan(Libre2EuScanOutcome.Kind.WARMUP, enableStreaming = true)
        Libre2EuScanResult.WARMUP -> Plan(Libre2EuScanOutcome.Kind.WARMUP)
        0x80 or Libre2EuScanResult.INITIALIZED -> Plan(Libre2EuScanOutcome.Kind.INITIALIZED, enableStreaming = true)
        Libre2EuScanResult.INITIALIZED -> Plan(Libre2EuScanOutcome.Kind.INITIALIZED)
        else -> if (result.mgdl != 0) Plan(Libre2EuScanOutcome.Kind.GLUCOSE) else Plan(errorKind(result.kind))
    }

    private fun errorKind(kind: Int): Libre2EuScanOutcome.Kind = when (kind) {
        Libre2EuScanResult.SENSOR_ERROR -> Libre2EuScanOutcome.Kind.SENSOR_ERROR
        Libre2EuScanResult.REPLACE_SENSOR, Libre2EuScanResult.SENSOR_REMOVED -> Libre2EuScanOutcome.Kind.REPLACE_SENSOR
        else -> Libre2EuScanOutcome.Kind.PROCESSING_ERROR
    }

    /**
     * Juggluco `sensor->finished` depois do scan: terminou (4) ou foi removido (14) → true; glicemia,
     * aquecimento, erro 6 e LSA (13) → false; inicialização e falhas (2, 3, 7) não mudam (null).
     */
    fun finishedAfter(result: Libre2EuScanResult): Boolean? = when {
        result.kind == Libre2EuScanResult.ENDED || result.kind == Libre2EuScanResult.SENSOR_REMOVED -> true
        result.mgdl != 0 -> false
        result.kind == Libre2EuScanResult.WARMUP || result.kind == Libre2EuScanResult.SENSOR_ERROR ||
            result.kind == Libre2EuScanResult.REPLACE_SENSOR -> false
        else -> null
    }
}

/**
 * Leitura NFC do FreeStyle Libre 2 / 2 Plus EUROPEU ("Gen1", inclui a família 7F) — **o fluxo do
 * `ScanNfcV.scan` do Juggluco**. O [Libre2NfcActivator] lê o `patchInfo` e manda para cá só o sensor
 * europeu; o Gen2 (EUA/Brasil) continua lá, sem mudança.
 *   1. a FRAM (`AlgNfcV.readNfcTag`: leitura comum `02 23`);
 *   2. o algoritmo da Abbott (`Natives.nfcdata` → [Libre2Native.euProcessScan]) devolve o código que diz
 *      o que fazer ([Libre2EuScanPolicy]): mostrar a glicemia, ativar um sensor novo (ativação + ligar
 *      o streaming, e o usuário encosta de novo) ou ligar o streaming (payload da Abbott com a hora
 *      atual, `02 A1 07 <payload>` → endereço Bluetooth), guardando a hora do enable para o desbloqueio.
 *
 * Sem sensor europeu no projeto: sem teste com sensor real.
 * Referência: `tk.glucodata.ScanNfcV`, `AlgNfcV` (Java) e `g.cpp nfcdata` do Juggluco (GPLv3).
 */
@Singleton
class Libre2EuScanner @Inject constructor(
    private val preferences: AppPreferences,
    private val appLogger: AppLogger,
    @ApplicationContext private val context: Context
) {
    /** Resultado de ligar o streaming: o endereço Bluetooth e a hora usada, ou o motivo de não ter ligado. */
    private class EnableResult(
        val address: ByteArray? = null,
        val blueStartSec: Long = 0L,
        val noStreaming: Boolean = false
    )

    /**
     * Lê o sensor europeu já identificado ([uid], [patchInfo], [serial]) e faz o que o código do
     * algoritmo pede. Salva a sessão quando o streaming é ligado agora; com o sensor já acompanhado,
     * salva a FRAM e o estado do streaming. Falhas de leitura saem como exceção (o ativador as mostra).
     * [activateUid]: o sensor novo que a pessoa confirmou ativar; ativar não tem volta, e o Juggluco ativa o que encostar.
     */
    suspend fun scan(tag: Tag, uid: ByteArray, patchInfo: ByteArray, serial: String, activateUid: String? = null): Libre2Session {
        Libre2Native.euSetStateDir(File(context.filesDir, Libre2Native.EU_STATE_DIR))
        val uidHex = uid.toHex()
        LibrePatchInfo.detectedVariantId(patchInfo, preferences.sensorVariantId.first())?.let {
            appLogger.usage(LOG, "Variante detectada (EU)", mapOf("variante" to it, "regiao" to LibrePatchInfo.regionByte(patchInfo)))
            preferences.saveSensorVariantId(it)
        }

        // AlgNfcV.readNfcTag → readpatchdata: no europeu, a leitura comum `02 23`.
        val fram = withNfcV(tag, "read sensor memory") { readOnceData(it, FRAM_START, FRAM_LEN) }
            ?: error("Could not read sensor memory; keep the phone against the sensor and try again")
        val scanTimeSec = System.currentTimeMillis() / 1000L

        val known = preferences.libre2Uid.first().equals(uidHex, ignoreCase = true)
        val bluetoothOn = if (known) preferences.libre2EuBluetoothOn.first() else 0
        val finished = known && preferences.libre2EuFinished.first()
        val result = Libre2Native.euProcessScan(uid, patchInfo, fram, scanTimeSec, bluetoothOn, finished)
            ?: error("Abbott processScan could not process the NFC reading")
        val history = decodeLibre2History(Libre2Native.consumeHistory())
        val plan = Libre2EuScanPolicy.plan(result)
        appLogger.usage(LOG, "EU processScan",
            mapOf("codigo" to "0x%08x".format(result.code), "status" to "0x%02x".format(result.status),
                  "mgdl" to result.mgdl, "historico" to history.size, "conhecido" to known, "bluetoothOn" to bluetoothOn,
                  "terminado" to finished, "plano" to plan.kind, "ativar" to plan.activate,
                  "ligarStreaming" to plan.enableStreaming))

        var kind = plan.kind
        if (plan.activate && !uidHex.equals(activateUid, ignoreCase = true)) {
            kind = Libre2EuScanOutcome.Kind.NEW_SENSOR
        } else if (plan.activate) {
            // AlgNfcV.activate: nfctry, ativação e enableStreaming. O sensor ainda não tem estado do
            // algoritmo, então nada é guardado: o próximo encostar inicializa o estado (5/7 | 0x80) e
            // liga o streaming de vez.
            val ok = activate(tag, uid, patchInfo)
            appLogger.usage(LOG, "EU ativacao", mapOf("ok" to ok))
            kind = if (ok) Libre2EuScanOutcome.Kind.ACTIVATED else Libre2EuScanOutcome.Kind.ACTIVATION_FAILED
        }

        var enabled: EnableResult? = null
        if (plan.enableStreaming) {
            enabled = enableStreaming(tag, uid, patchInfo)
            appLogger.usage(LOG, "EU ligar streaming",
                mapOf("ok" to (enabled.address != null), "semStreaming" to enabled.noStreaming))
        }
        val address = enabled?.address
        val finishedNow = Libre2EuScanPolicy.finishedAfter(result)
        val sensorStartMs = result.sensorStartMs.takeIf { it > 0L }
            ?: if (known) preferences.libre2SensorStartMs.first() else 0L
        val calibration = Libre2Calibration.fromFram(fram)
        var bleMac = if (known) preferences.libre2Mac.first() else ""

        if (enabled != null && address != null) {
            // Juggluco enabledStreaming(…, 1, addr): o sensor passa a ser o acompanhado, com o endereço
            // Bluetooth e a hora do enable (base do desbloqueio de cada conexão).
            bleMac = bytesToMac(address).ifBlank { bleMac }
            preferences.saveLibre2Session(
                mac = bleMac,
                serial = serial,
                uidHex = uidHex,
                patchInfoHex = patchInfo.toHex(),
                sessionKeyHex = "",
                calibrationJson = calibration.toJson(),
                framHex = fram.toHex(),
                sensorStartMs = sensorStartMs,
                gen = 1,
                blueStartSec = enabled.blueStartSec,
                euFramTimeSec = scanTimeSec
            )
            appLogger.usage(LOG, "EU streaming ligado e sessao salva",
                mapOf("mac" to bleMac, "blueStart" to enabled.blueStartSec))
        } else if (known) {
            preferences.saveLibre2EuFram(fram.toHex(), scanTimeSec, sensorStartMs)
            if (enabled != null) {
                // Não ligou: sem payload fica em 2 ("não tentar de novo"); senão 0, para o próximo NFC
                // tentar de novo.
                preferences.saveLibre2EuBluetoothOn(if (enabled.noStreaming) 2 else 0)
            }
            finishedNow?.let { preferences.saveLibre2EuFinished(it) }
        }
        val finishedChanged = known && address == null && finishedNow != null && finishedNow != finished

        val outcome = Libre2EuScanOutcome(
            kind = kind,
            serial = serial,
            reading = if (kind == Libre2EuScanOutcome.Kind.GLUCOSE) result.reading else null,
            warmupMinutesLeft = if (kind == Libre2EuScanOutcome.Kind.WARMUP) result.warmupMinutesLeft else 0,
            sensorStartMs = sensorStartMs,
            activeSensor = known || address != null,
            streamingEnabled = address != null,
            streamingFailed = enabled != null && address == null && !enabled.noStreaming,
            noStreaming = enabled?.noStreaming == true,
            replaceCode = if (kind != Libre2EuScanOutcome.Kind.REPLACE_SENSOR) 0
                else if (result.kind == Libre2EuScanResult.REPLACE_SENSOR) 365 else 368,
            restartService = address != null || finishedChanged,
            code = result.code,
            uidHex = uidHex
        )
        return Libre2Session(
            serial = serial,
            uidHex = uidHex,
            patchInfoHex = patchInfo.toHex(),
            streamingAuthHex = "",
            bleMac = bleMac,
            calibration = calibration,
            framHex = fram.toHex(),
            sensorStartMs = sensorStartMs,
            streamingEnabled = address != null,
            scanReading = outcome.reading,
            history = history,
            eu = outcome
        )
    }

    /** AlgNfcV.activate (europeu): nfctry, o comando de ativação da Abbott e enableStreaming (não guardado). */
    private fun activate(tag: Tag, uid: ByteArray, patchInfo: ByteArray): Boolean {
        if (nfcCommand(tag, byteArrayOf(0x26, 0x01, 0x00)) == null) {
            appLogger.error(LOG, "EU activate: nfctry sem resposta"); return false
        }
        val cmd = Libre2Native.euActivationCommand(patchInfo)
        val payload = Libre2Native.euActivationPayload(uid, patchInfo)
        if (cmd == null || payload == null ||
            nfcCommand(tag, byteArrayOf(0x02, cmd.toByte(), 0x07) + payload) == null) {
            appLogger.error(LOG, "EU activate: a ativacao falhou", mapOf("cmd" to (cmd ?: -1)))
            return false
        }
        return enableStreaming(tag, uid, patchInfo).address != null
    }

    /**
     * AlgNfcV.EUenableStreaming: payload da Abbott com a hora atual, `02 A1 07 <payload>` → os 6 bytes do
     * endereço Bluetooth. Sem payload, o sensor não tem streaming (Juggluco enabledStreaming(…, 2)).
     */
    private fun enableStreaming(tag: Tag, uid: ByteArray, patchInfo: ByteArray): EnableResult {
        val blueStartSec = System.currentTimeMillis() / 1000L
        val payload = Libre2Native.euEnableStreamingPayload(uid, patchInfo, blueStartSec)
            ?: return EnableResult(noStreaming = true)
        val addr = nfcCommand(tag, byteArrayOf(0x02, ABB, 0x07) + payload)
        if (addr == null || addr.size < 6) return EnableResult()
        return EnableResult(address = addr.copyOfRange(0, 6), blueStartSec = blueStartSec)
    }

    // ── Transporte NfcV (Juggluco AlgNfcV.issuenfc / goodnfc / nfccmd) ──────────────

    /**
     * Juggluco `nfccmdtimes` (wholenfccmdtimes): até [times] conexões, cada uma com até [times]
     * transceive no prazo de leitura; tag perdida desiste na hora. Devolve a resposta sem o byte de
     * status, ou null.
     */
    private fun nfcCommand(tag: Tag, cmd: ByteArray, times: Int = 10): ByteArray? {
        repeat(times) {
            val nfc = NfcV.get(tag) ?: return null
            try {
                nfc.connect()
                val end = System.currentTimeMillis() + NFC_TIMEOUT_MS
                var left = times
                do {
                    val data = try {
                        nfc.transceive(cmd)
                    } catch (e: TagLostException) {
                        return null
                    } catch (e: SecurityException) {
                        return null
                    } catch (e: Throwable) {
                        if (System.currentTimeMillis() > end) return null
                        null
                    }
                    if (data != null && goodnfc(data)) return data.copyOfRange(1, data.size)
                } while (--left != 0)
                return null
            } catch (e: TagLostException) {
                return null
            } catch (e: SecurityException) {
                return null
            } catch (e: Exception) {
                // nova conexão na próxima volta
            } finally {
                runCatching { nfc.close() }
            }
        }
        return null
    }

    /** goodnfc: resposta válida = não-nula, não-vazia e com bit 0 do status zerado. */
    private fun goodnfc(data: ByteArray?): Boolean =
        data != null && data.isNotEmpty() && (data[0].toInt() and 1) == 0

    /** Abre e fecha o NfcV em volta de cada operação, como o Juggluco. */
    private inline fun <T> withNfcV(tag: Tag, step: String, block: (NfcV) -> T): T {
        val nfc = NfcV.get(tag) ?: error("Tag is not NfcV (ISO 15693), so it is not a Libre 2 sensor")
        try {
            runCatching { nfc.connect() }.getOrElse { e ->
                error("Could not $step (${e::class.simpleName}); keep the phone against the sensor")
            }
            return block(nfc)
        } finally {
            runCatching { nfc.close() }
        }
    }

    /** issuenfc: transceive com até 5 tentativas dentro do prazo; devolve null se falhar. */
    private fun issuenfc(nfc: NfcV, cmd: ByteArray): ByteArray? {
        val start = System.currentTimeMillis()
        for (i in 0 until NFC_RETRIES) {
            try {
                val data = nfc.transceive(cmd)
                if (goodnfc(data)) return data
            } catch (e: Throwable) {
                if (System.currentTimeMillis() > start + NFC_TIMEOUT_MS) {
                    appLogger.usage(LOG, "issuenfc timeout", mapOf("cmd" to cmd.toHex()))
                    return null
                }
            }
        }
        return null
    }

    /** Juggluco `readoncedata`: leitura NFC comum, até 3 blocos de 8 bytes por comando `02 23 <bloco> <n-1>`. */
    private fun readOnceData(nfc: NfcV, start: Int, len: Int): ByteArray? {
        val startInBlocks = start / 8
        val startBlock = start % 8
        val totLen = len + startBlock
        val blocks = (totLen + 7) / 8
        val buf = ByteArray(blocks * 8)
        var iter = 0
        while (iter < blocks) {
            val cur = startInBlocks + iter
            val min = minOf(3, blocks - iter)
            val r = issuenfc(nfc, byteArrayOf(0x02, 0x23, cur.toByte(), (min - 1).toByte()))
            if (r == null || r.size < min * 8 + 1) return null
            System.arraycopy(r, 1, buf, iter * 8, minOf(r.size - 1, buf.size - iter * 8))
            iter += min
        }
        return buf.copyOfRange(startBlock, totLen)
    }

    /** bleAddress (6 B) → MAC "XX:XX:XX:XX:XX:XX" com os bytes invertidos (Juggluco setDeviceAddressB). */
    private fun bytesToMac(addr: ByteArray): String {
        if (addr.size != 6) return ""
        val sb = StringBuilder(17)
        for (i in 5 downTo 0) {
            val v = addr[i].toInt() and 0xFF
            sb.append(HEX[v ushr 4]); sb.append(HEX[v and 0xF])
            if (i != 0) sb.append(':')
        }
        return sb.toString()
    }

    private companion object {
        const val LOG = "LIBRE2_EU_NFC"
        // Prazo de leitura NFC (Juggluco AlgNfcV.nfcReadTimeout).
        const val NFC_TIMEOUT_MS = 5_000L
        const val NFC_RETRIES = 5
        // FRAM do Libre: 344 bytes a partir do offset 0.
        const val FRAM_START = 0
        const val FRAM_LEN = 344
        // Byte de manufatura Abbott nos comandos NfcV customizados.
        val ABB: Byte = 0xA1.toByte()
        val HEX = "0123456789ABCDEF".toCharArray()
    }
}
