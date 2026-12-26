package com.gluview.app.data.libre2

import com.gluview.app.util.AppLogger
import java.io.File

/**
 * Ponte nativa para a lib de processamento da Abbott (`libDataProcessing.so`), na forma FIEL ao
 * Juggluco (`tk.glucodata.Natives` + `g.cpp`/`libre2.cpp`). Expõe as primitivas de cripto V1/V2 —
 * que no nativo chamam `P1`/`P2` da Abbott com o token de 72 bytes — e as operações por-sessão que
 * o handshake BLE do Libre 2 Plus (Gen2) precisa.
 *
 * A implementação JNI (modo DYNLINK: `dlopen`+`dlsym` da lib + subenv fabricado + `debugclone`/ptrace)
 * é a **Fase 1** do plano de adaptação e depende da `libDataProcessing.so` CORRETA
 * (`com.freestylelibre2.app.us` 2.7.1 — a versão que o Juggluco mira, com `initialize` legado e
 * anti-tamper fraco). Enquanto `libgluviewlibre2.so` não estiver presente, [available] é `false` e
 * cada método responde de forma inerte (log único), sem quebrar o app — o caminho Libre 2 Plus
 * simplesmente não produz glicemia até o nativo existir.
 *
 * Mapeamento (Juggluco → aqui):
 * ```
 *   Natives.V1 / V2                          → v1 / v2                (op = seletor de operação)
 *   Natives.getsensorident(dataptr)          → sensorIdent()
 *   Natives.getstreamingAuthenticationData() → streamingAuthData()
 *   Natives.getDeviceAddress(dataptr)        → deviceAddress()
 *   Natives.processTooth(dataptr, packet)    → processTooth(packet)
 *   Natives.resetbluetooth(dataptr)          → resetBluetooth()
 * ```
 * As funções por-sessão operam sobre o sensor ATIVO, estabelecido no nativo durante a ativação NFC
 * (Fase 2). V1/V2 são globais (usam o token + lib carregada).
 */
object Libre2Native {
    private const val LOG = "LIBRE2_NATIVE"
    private const val NATIVE_LIB = "gluviewlibre2"

    @Volatile
    var available = false
        private set

    /**
     * Um sensor diferente do que está em uso está sendo lido por NFC agora: a identidade do nativo é a do
     * sensor encostado até a ativação falhar ou o serviço reiniciar com ele. Ligado pelo [Libre2NfcActivator];
     * desligado por ele na falha e pela tela de ativação no fim, sempre.
     */
    var otherSensorOnNfc = false
        get() = synchronized(identity) { field }
        set(value) = synchronized(identity) { field = value }
    private val identity = Any()

    /**
     * Calcula com a identidade do sensor em uso; null = outro está sendo lido por NFC. A troca de identidade espera
     * a conta terminar: o aviso é ligado antes dela.
     */
    fun <T : Any> unlessOtherSensor(block: () -> T): T? = synchronized(identity) { if (otherSensorOnNfc) null else block() }

    @Volatile private var warned = false
    private var logger: AppLogger? = null

    /**
     * Carrega `libgluviewlibre2.so` e inicializa a máquina da Abbott (`abbottinit`). Idempotente.
     * Retorna `true` só quando o nativo está de fato disponível e inicializou.
     */
    @Synchronized
    fun init(appLogger: AppLogger): Boolean {
        logger = appLogger
        if (available) return true
        val loaded = runCatching { System.loadLibrary(NATIVE_LIB) }
            .onFailure {
                appLogger.error(LOG, "libgluviewlibre2.so ausente — ponte nativa pendente (Fase 1)",
                    mapOf("erro" to (it.message ?: "?")))
            }
            .isSuccess
        if (!loaded) return false
        available = runCatching { nativeAbbottInit() }
            .onFailure { appLogger.error(LOG, "abbottinit lançou", mapOf("erro" to (it.message ?: "?"))) }
            .getOrDefault(false)
        appLogger.usage(LOG, "init", mapOf("available" to available))
        if (available) selfTest(appLogger)
        return available
    }

    /**
     * Teste de aceite da Fase 1: `getProductFamily` deve retornar != 0 para um patchInfo válido.
     * Roda com um exemplo conhecido (0x9D) e com o sensor de teste (0x2B / patchInfo 2b0a3a081fe1).
     */
    private fun selfTest(appLogger: AppLogger) {
        val exemplo = byteArrayOf(0x9D.toByte(), 0x08, 0x30, 0x01, 0x71, 0x36)
        val sensor  = byteArrayOf(0x2B, 0x0A, 0x3A, 0x08, 0x1F, 0xE1.toByte())
        // Família "7F" (serial 301+/302+, UK/EU desde 2025): patchInfo 7F 0E 30 (Libre 2) e
        // 7F 0E 31 (Libre 2 Plus). Se `getProductFamily` devolver 0 aqui, a libDataProcessing.so
        // empacotada (LibreLink 2.5.2) NÃO reconhece esses sensores e precisa ser trocada por uma
        // mais nova antes de tentar suportá-los. Ver 07_revisao_ecossistema_2026-09.md (item A3).
        val fam7fL2   = byteArrayOf(0x7F, 0x0E, 0x30, 0x01, 0x00, 0x00)
        val fam7fL2p  = byteArrayOf(0x7F, 0x0E, 0x31, 0x01, 0x00, 0x00)
        appLogger.usage(LOG, "SELFTEST getProductFamily",
            mapOf(
                "exemplo9D" to productFamily(exemplo),
                "sensor2B" to productFamily(sensor),
                "fam7F_L2_7f0e30" to productFamily(fam7fL2),
                "fam7F_L2plus_7f0e31" to productFamily(fam7fL2p),
            ))
    }

    /** getProductFamily(patchInfo): família do produto (>0 = reconhecido). Ver Juggluco g.cpp:1613. */
    fun productFamily(patchInfo: ByteArray): Int =
        if (available) nativeProductFamily(patchInfo) else { pending("productFamily"); 0 }

    // ── Primitivas de cripto (Natives.V1/V2 → P1/P2 da Abbott) ──────────────────────
    fun v1(op: Int, i2: Int, a: ByteArray?, b: ByteArray?): Int =
        if (available) nativeV1(op, i2, a, b) else { pending("v1($op)"); -1 }

    fun v2(op: Int, i2: Int, a: ByteArray?, b: ByteArray?): ByteArray? =
        if (available) nativeV2(op, i2, a, b) else { pending("v2($op)"); null }

    // ── Sessão ativa (estabelecida na ativação NFC, no nativo) ──────────────────────

    /**
     * Grava a sessão do sensor ativo no nativo (Juggluco `Natives.USenabledStreaming`): o UID
     * (`sensorIdent`), o `patchInfo` (usado pelo `processStream`), o `streamingAuthenticationData`
     * (`auth`, até 12 bytes) e o `bleAddress` (`address`, 6 bytes → MAC). Chamado pela ativação NFC
     * ([Libre2NfcActivator]) e restaurado das prefs pelo [com.gluview.app.data.libre2.Libre2Source];
     * consumido pelo handshake BLE (sensorIdent/streamingAuthData) e por [processTooth].
     */
    fun usEnabledStreaming(uid: ByteArray, patchInfo: ByteArray, auth: ByteArray, address: ByteArray): Boolean =
        if (available) { nativeUsEnabledStreaming(uid, patchInfo, auth, address); true }
        else { pending("usEnabledStreaming"); false }

    /** Início do sensor (epoch em segundos) → `startsincebase` do algoritmo. Ver Juggluco libre2stream. */
    fun setSensorStart(epochSec: Long) {
        if (available) nativeSetSensorStart(epochSec) else pending("setSensorStart")
    }

    fun sensorIdent(): ByteArray? =
        if (available) nativeSensorIdent() else { pending("sensorIdent"); null }

    fun streamingAuthData(): ByteArray? =
        if (available) nativeStreamingAuthData() else { pending("streamingAuthData"); null }

    fun deviceAddress(): String? =
        if (available) nativeDeviceAddress() else { pending("deviceAddress"); null }

    /** Processa um pacote BLE já descriptografado. Retorna a glicemia empacotada (ver [Libre2Reading]) ou 0. */
    fun processTooth(packet: ByteArray): Long =
        if (available) nativeProcessTooth(packet) else { pending("processTooth"); 0L }

    /**
     * Trend/histórico do ÚLTIMO pacote ([processTooth]) ou da última leitura por NFC ([processScan], 8 horas) — o
     * pacote BLE do Libre 2 Plus já carrega pontos históricos (a própria `.so` da Abbott decodifica,
     * ver `AlgorithmResults::history()`), só nunca eram extraídos aqui. Cada elemento do array:
     * bits 32-63 = timestamp epoch (segundos), bits 0-31 = mg/dL×10 ([decodeLibre2History]). Chamar logo
     * depois deles (consome/limpa o buffer nativo ao ler — não é idempotente).
     */
    fun consumeHistory(): LongArray? =
        if (available) nativeConsumeHistory() else null

    /** Diagnóstico (21/07/2026): [bruto, válidos] do último `processTooth` — ver [nativeHistoryDebug]. */
    fun historyDebug(): IntArray? =
        if (available) nativeHistoryDebug() else null

    /** Diagnóstico (21/07/2026): id/qualidade/valor de cada ponto bruto — ver [nativeHistoryRawDetail]. */
    fun historyRawDetail(): String? =
        if (available) nativeHistoryRawDetail() else null

    fun processScan(
        uid: ByteArray,
        patchInfo: ByteArray,
        fram: ByteArray,
        scanEpochSec: Long = System.currentTimeMillis() / 1000
    ): Libre2ScanResult? =
        if (available) nativeProcessScan(uid, patchInfo, fram, scanEpochSec)?.let { Libre2ScanResult.fromNative(it) }
        else { pending("processScan"); null }

    fun resetBluetooth() {
        if (available) nativeResetBluetooth() else pending("resetBluetooth")
    }

    // ── Libre 2 / 2 Plus europeu ("Gen1", inclui a família 7F) — plano 21, F6.2 ────────────
    // Porte do Juggluco (AlgNfcV.activate / EUenableStreaming, libre2.cpp unlockKeySensor).

    /** Byte de comando NFC da ativação (`02 <cmd> 07 <payload>`), ou null. */
    fun euActivationCommand(patchInfo: ByteArray): Int? =
        if (available) nativeEuActivationCommand(patchInfo).takeIf { it in 0..255 } else null

    fun euActivationPayload(uid: ByteArray, patchInfo: ByteArray, person: Int = 0): ByteArray? =
        if (available) nativeEuActivationPayload(uid, patchInfo, person) else null

    /** Payload do comando NFC `02 A1 07` que liga o Bluetooth; [epochSec] tem de ser guardado (desbloqueio). */
    fun euEnableStreamingPayload(uid: ByteArray, patchInfo: ByteArray, epochSec: Long): ByteArray? =
        if (available) nativeEuEnableStreamingPayload(uid, patchInfo, epochSec) else null

    /** Chave de desbloqueio de cada conexão BLE (mesmos patchInfo/hora do enable; [unlockCount] sobe 1 a cada uso). */
    fun euStreamingUnlockPayload(uid: ByteArray, patchInfo: ByteArray, blueStartEpochSec: Long, unlockCount: Int): ByteArray? =
        if (available) nativeEuStreamingUnlockPayload(uid, patchInfo, blueStartEpochSec, unlockCount) else null

    // ── Libre 2 europeu: scan NFC e streaming com o fluxo do Juggluco (12/12/2026) ─────────────
    // Sessão e estado do algoritmo próprios no nativo (g_eu_*), gravados por sensor em
    // filesDir/[EU_STATE_DIR]. Só o caminho europeu ([Libre2EuScanner], [Libre2EuSource]) chama estas
    // funções; o Gen2 (EUA/Brasil) segue com usEnabledStreaming/processScan/processTooth acima.

    /** Pasta (em filesDir) do estado do algoritmo de cada sensor europeu. */
    const val EU_STATE_DIR = "libre2"

    /** Onde o nativo grava o estado de cada sensor europeu. Chamar depois de [init]. */
    fun euSetStateDir(dir: File) {
        if (available) nativeEuSetStateDir(dir.path) else pending("euSetStateDir")
    }

    /** Sessão do streaming europeu (Juggluco getdataptr): trocar de sensor grava o estado do anterior. */
    fun euSetSession(uid: ByteArray, patchInfo: ByteArray): Boolean =
        if (available) { nativeEuSetSession(uid, patchInfo); true } else { pending("euSetSession"); false }

    /** Início do sensor europeu (epoch em segundos); 0 não muda nada. */
    fun euSetSensorStart(epochSec: Long) {
        if (available) nativeEuSetSensorStart(epochSec) else pending("euSetSensorStart")
    }

    /** UID da sessão europeia (o Bluetooth confere que o pacote é do sensor com que a conexão abriu). */
    fun euSensorIdent(): ByteArray? = if (available) nativeEuSensorIdent() else null

    /** A sessão europeia tem estado do algoritmo (em memória ou gravado)? Sem ele, só um NFC o recria. */
    fun euHasState(): Boolean = available && nativeEuHasState()

    /** Grava agora o estado da sessão europeia (ao parar o streaming). */
    fun euSaveState(): Boolean = available && nativeEuSaveState()

    /**
     * Scan NFC do europeu → o código do `nfcdata` do Juggluco ([Libre2EuScanResult]). [bluetoothOn] é o
     * `streamingIsEnabled` do sensor (0 = ligar, 1 = ligado, 2 = sem streaming) e [finished] diz se ele
     * tinha sido dado como terminado. O estado novo do algoritmo é gravado para o sensor.
     */
    fun euProcessScan(
        uid: ByteArray,
        patchInfo: ByteArray,
        fram: ByteArray,
        scanEpochSec: Long,
        bluetoothOn: Int,
        finished: Boolean
    ): Libre2EuScanResult? =
        if (available) nativeEuProcessScan(uid, patchInfo, fram, scanEpochSec, bluetoothOn, finished)
            ?.let { Libre2EuScanResult.fromNative(it) }
        else { pending("euProcessScan"); null }

    /**
     * Pacote de 46 bytes do europeu (cru, sem decifrar). Retorna 0 (sem glicemia), 1 (duplicado),
     * 2 (sem estado do algoritmo: precisa de NFC) ou a glicemia empacotada ([decodeLibre2EuReading]).
     * Os pontos de histórico do pacote ficam para [consumeHistory].
     */
    fun euProcessTooth(packet: ByteArray): Long =
        if (available) nativeEuProcessTooth(packet) else { pending("euProcessTooth"); 0L }

    private fun pending(op: String) {
        if (!warned) {
            warned = true
            logger?.error(LOG,
                "Ponte nativa Libre2 pendente (Fase 1 / libDataProcessing.so ausente) — chamada ignorada: $op")
        }
    }

    // ── JNI — implementadas por libgluviewlibre2.so na Fase 1 (port de g.cpp/libre2.cpp) ──
    private external fun nativeAbbottInit(): Boolean
    private external fun nativeProductFamily(patchInfo: ByteArray): Int
    private external fun nativeV1(op: Int, i2: Int, a: ByteArray?, b: ByteArray?): Int
    private external fun nativeV2(op: Int, i2: Int, a: ByteArray?, b: ByteArray?): ByteArray?
    private external fun nativeUsEnabledStreaming(uid: ByteArray, patchInfo: ByteArray, auth: ByteArray, address: ByteArray)
    private external fun nativeSetSensorStart(epochSec: Long)
    private external fun nativeSensorIdent(): ByteArray?
    private external fun nativeStreamingAuthData(): ByteArray?
    private external fun nativeDeviceAddress(): String?
    private external fun nativeProcessScan(uid: ByteArray, patchInfo: ByteArray, fram: ByteArray, scanEpochSec: Long): LongArray?
    private external fun nativeProcessTooth(packet: ByteArray): Long
    private external fun nativeConsumeHistory(): LongArray?
    private external fun nativeHistoryDebug(): IntArray?
    private external fun nativeHistoryRawDetail(): String?
    private external fun nativeResetBluetooth()
    private external fun nativeEuActivationCommand(patchInfo: ByteArray): Int
    private external fun nativeEuActivationPayload(uid: ByteArray, patchInfo: ByteArray, person: Int): ByteArray?
    private external fun nativeEuEnableStreamingPayload(uid: ByteArray, patchInfo: ByteArray, epochSec: Long): ByteArray?
    private external fun nativeEuStreamingUnlockPayload(uid: ByteArray, patchInfo: ByteArray, blueStartEpochSec: Long, unlockCount: Int): ByteArray?
    private external fun nativeEuSetStateDir(dir: String)
    private external fun nativeEuSetSession(uid: ByteArray, patchInfo: ByteArray)
    private external fun nativeEuSetSensorStart(epochSec: Long)
    private external fun nativeEuSensorIdent(): ByteArray?
    private external fun nativeEuHasState(): Boolean
    private external fun nativeEuSaveState(): Boolean
    private external fun nativeEuProcessScan(uid: ByteArray, patchInfo: ByteArray, fram: ByteArray, scanEpochSec: Long,
                                             bluetoothOn: Int, finished: Boolean): LongArray?
    private external fun nativeEuProcessTooth(packet: ByteArray): Long
}

data class Libre2ScanResult(
    val reading: Libre2Reading?,
    val sensorStartMs: Long,
    val status: Int
) {
    companion object {
        const val STATUS_PROCESSED = 0
        const val STATUS_INITIALIZED = 1
        const val STATUS_FAILED = -1

        fun fromNative(values: LongArray): Libre2ScanResult? {
            if (values.size < 3) return null
            return Libre2ScanResult(
                reading = Libre2Reading.decode(values[0]),
                sensorStartMs = if (values[1] > 0) values[1] * 1000L else 0L,
                status = values[2].toInt()
            )
        }
    }
}

/**
 * Glicemia decodificada do retorno (empacotado) de `processTooth`, com o encoding EXATO do Juggluco
 * (`SuperGattCallback.handleGlucoseResult`, g.cpp `glucoseback`):
 * ```
 *   res & 0xFFFFFFFF        = glicemia ×10 (mg/dL); 0 = falha
 *   (res >> 32) & 0xFFFF    = taxa ×1000 (short com sinal) → tendência em mg/dL por min
 *   (res >> 48) & 0xFF      = alarme (3=again,4=highest,5=lowest,6=high,7=low,16=veryHigh,17=veryLow,18=preHigh,19=preLow)
 * ```
 */
data class Libre2Reading(val mgdl: Int, val rate: Float, val alarm: Int) {
    companion object {
        fun decode(res: Long): Libre2Reading? {
            val glumgL = (res and 0xFFFFFFFFL).toInt()          // glicemia ×10
            if (glumgL == 0) return null                        // 0 = falha (Juggluco descarta)
            val rate = ((res shr 32) and 0xFFFFL).toShort() / 1000.0f
            val alarm = ((res shr 48) and 0xFFL).toInt()
            return Libre2Reading(mgdl = Math.round(glumgL / 10.0f), rate = rate, alarm = alarm)
        }
    }
}
