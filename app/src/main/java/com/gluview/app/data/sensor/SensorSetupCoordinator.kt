package com.gluview.app.data.sensor

import android.content.Context
import com.gluview.app.data.accuchek.AccuChekBleManager
import com.gluview.app.data.accuchek.cgm.SmartGuidePackageParser
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.dexcom.DexcomG6BleManager
import com.gluview.app.data.dexcom.DexcomGatt
import com.gluview.app.data.medlevensohn.MedLevensohnBleManager
import com.gluview.app.data.medlevensohn.MedLevensohnGatt
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.sibionics.EcoBleManager
import com.gluview.app.data.sibionics.EcoSensorCode
import com.gluview.app.data.sibionics.EcoStartRequest
import com.gluview.app.data.sibionics.EcoStatus
import com.gluview.app.data.sibionics.SibionicsEcoSource
import com.gluview.app.data.sibionics.SibionicsQrParser
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.service.restartReadingService
import com.gluview.app.util.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import kotlin.coroutines.resume
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Estados do fluxo de configuração/troca de sensor.
 *
 * Um único estado por vez, em vez das flags independentes que a tela antiga carregava
 * (`scanning`/`saved`/`forgotten`/`reconnected`/`calibrated`), onde a maioria das combinações não
 * significava nada e nada impedia dois fluxos simultâneos.
 */
sealed interface SetupState {
    /** Nada em andamento. */
    data object Idle : SetupState

    /** Escolhendo o tipo de sensor (o atual aparece primeiro). */
    data object ChoosingSensor : SetupState

    /** Explicando o que o usuário precisa ter em mãos. [notice] = por que voltou para cá (L19). */
    data class Instructions(val type: DataSourceType, val notice: ScanNotice? = null) : SetupState

    /** Câmera aberta, esperando o código da embalagem. */
    data class ReadingPackage(val type: DataSourceType) : SetupState

    /**
     * Digitando o número de série (embalagem ilegível ou câmera sem foco) — só para sensores que se
     * identificam pelo serial (Accu-Chek SmartGuide). [invalid] = a última tentativa não valeu.
     */
    data class EnteringSerial(val type: DataSourceType, val invalid: Boolean = false) : SetupState

    /**
     * Digitando o PIN de pareamento (SmartGuide: 6 dígitos da tampa do aplicador), com o aviso de
     * que o sensor só aceita um celular por vez. [expiry] = validade lida da embalagem.
     */
    data class EnteringPin(
        val type: DataSourceType,
        val code: SensorCode,
        val expiry: LocalDate? = null,
        val invalid: Boolean = false
    ) : SetupState

    /** GS1 Eco com os dois códigos lidos: o sensor é novo (o GluView inicia) ou já está em uso (só lê)? */
    data class EcoNewOrInUse(val type: DataSourceType, val code: SensorCode) : SetupState

    /**
     * GS1 Eco: o transmissor ainda está com outro sensor, iniciado em [oldStartSecs] (0 = ele não disse). Encerrar não
     * tem volta, então a pessoa confirma aqui.
     */
    data class EcoEndOld(val type: DataSourceType, val code: SensorCode, val oldStartSecs: Long) : SetupState

    /**
     * Smart 2.0 procurado sem o número de série: os que estão por perto, do sinal mais forte para o mais fraco. Quem
     * confirma qual é o seu é a pessoa, pelo número da embalagem.
     */
    data class ChooseNearby(val type: DataSourceType, val found: List<NearbySensor>) : SetupState

    /** Procurando no ar o sensor que corresponde à embalagem. */
    data class Searching(val type: DataSourceType, val code: SensorCode) : SetupState

    /** Sensor encontrado e configurado; esperando o pareamento com o PIN terminar. */
    data class Pairing(val type: DataSourceType, val code: SensorCode) : SetupState

    /** Sensor encontrado; conectando e salvando a configuração. */
    data class Connecting(val type: DataSourceType, val code: SensorCode) : SetupState

    /**
     * Pronto — serviço reiniciado com o sensor novo. [connectedOnly] = a sessão abriu mas nenhuma leitura
     * chegou ainda (Smart 2.0 aquecendo, sem prazo conhecido): a tela não promete minutos. [noGlucose] = GS1 Eco com
     * etiqueta sem a sensibilidade: lê os registros, mas nunca vai mostrar glicemia. [fineTune] = ajuste fino
     * que este sensor já tinha e voltou do servidor (null = nenhum).
     */
    data class Ready(val type: DataSourceType, val warmupMinutes: Int, val connectedOnly: Boolean = false,
        val noGlucose: Boolean = false, val fineTune: Double? = null) : SetupState

    /** Falhas, cada uma com sua saída. [code] = a caixa já lida (tentar de novo não pede outra leitura, L19). */
    data class Failed(val reason: FailureReason, val type: DataSourceType?, val code: SensorCode? = null) : SetupState

    /**
     * Plano 27, A4 — fonte pelo app oficial (notificação) ou pelo broadcast do Juggluco/xDrip+: sem
     * caixa nem Bluetooth. A tela mostra o acesso a notificações e a lista de apps instalados (estado
     * do aparelho, lido pela própria tela) e termina em [SensorSetupCoordinator.finishAppSource].
     */
    data class AppSource(val type: DataSourceType) : SetupState
}

data class NearbySensor(val name: String, val address: String) {
    val serial: String get() = MedLevensohnGatt.extractSerial(name)
}

/** O assistente está em uma etapa do GS1 Eco que pode iniciar ou já está iniciando um sensor. */
val SetupState.isEco: Boolean get() = when (this) {
    is SetupState.EcoNewOrInUse, is SetupState.EcoEndOld -> true
    is SetupState.Searching -> type.isSibionicsEco
    is SetupState.Pairing -> type.isSibionicsEco
    is SetupState.Failed -> type?.isSibionicsEco == true
    else -> false
}

/** Há uma busca ou um pareamento em andamento, que continuaria depois de a pessoa sair da tela. */
val SetupState.isRunning: Boolean get() = this is SetupState.Searching || this is SetupState.Connecting || this is SetupState.Pairing

/** Por que a leitura da caixa não aconteceu e o assistente voltou ao passo da caixa (L19). */
enum class ScanNotice {
    PERMISSION_DENIED, SCAN_CANCELLED, CAMERA_FAILED,
    // GS1 Eco: dois códigos, um por leitura ([EcoBox]).
    ECO_NEEDS_TRANSMITTER, ECO_NEEDS_SENSOR, ECO_SENSOR_AGAIN, ECO_TRANSMITTER_AGAIN,
    ECO_IS_GS1, ECO_IS_SIBIONICS_2, ECO_UNREADABLE
}

/** Motivos de falha — a UI traduz cada um em linguagem de gente. */
enum class FailureReason {
    /** O código lido não é de um sensor compatível. */
    INVALID_CODE,

    /** A janela de busca fechou sem achar o sensor da embalagem. */
    SENSOR_NOT_FOUND,

    /** Bluetooth desligado. */
    BLUETOOTH_UNAVAILABLE,

    /** Android 9 a 11: com a localização do celular desligada, a busca por Bluetooth não acha nada. */
    LOCATION_OFF,

    /** O pareamento foi recusado (PIN errado, cancelado ou sensor preso a outro celular). */
    PAIRING_FAILED,

    /** O pareamento não terminou a tempo (janela do sistema sem resposta, sensor longe). */
    PAIRING_TIMEOUT,

    /** PT-3: Dexcom G7 sem pareamento neste celular — o primeiro pareamento é pelo app oficial. */
    G7_NOT_PAIRED,

    /** Sem a permissão de procurar dispositivos por perto (L19: antes caía em "Bluetooth desligado"). */
    BLUETOOTH_PERMISSION,

    /** Dexcom G6: o transmissor não aceitou o Transmitter ID digitado (a chave sai dele). */
    WRONG_TRANSMITTER_ID,

    /** Dexcom G7: nenhum dos sensores pareados aceitou o código de 4 dígitos. */
    WRONG_G7_CODE,

    /** GS1 Eco: o transmissor não apareceu, em geral porque o app oficial ainda está conectado a ele. */
    ECO_NOT_FOUND,

    /** GS1 Eco: conectou, mas o transmissor não mandou nenhum registro. */
    ECO_REFUSED,

    /** GS1 Eco: o transmissor não aceitou iniciar o sensor novo. */
    ECO_START_REFUSED,

    /** GS1 Eco: o sensor anterior já foi encerrado, mas o novo não começou. */
    ECO_OLD_ENDED,

    /** GS1 Eco: passou tempo demais desde a confirmação, e o sensor novo não foi iniciado. */
    ECO_START_EXPIRED,

    /** Qualquer outra falha inesperada. */
    UNKNOWN
}

/**
 * Conduz a configuração de um sensor do começo ao fim, sem pedir decisões técnicas ao usuário.
 *
 * O fluxo é sempre o mesmo, para primeiro sensor e para troca:
 * escolher o tipo → escanear a embalagem → **encontrar o sensor automaticamente** → conectar.
 *
 * A etapa que antes era manual (escolher um endereço numa lista) virou consequência do código
 * escaneado: a embalagem é a identidade do sensor, e só o rádio que corresponde a ela é adotado.
 */
@Singleton
class SensorSetupCoordinator @Inject constructor(
    private val preferences: AppPreferences,
    private val discovery: SensorDiscovery,
    private val sensorHistory: SensorHistoryRepository,
    private val accuChekBle: AccuChekBleManager,
    private val medLevBle: MedLevensohnBleManager,
    private val dexcomBle: DexcomG6BleManager,
    private val dexcomG7Ble: com.gluview.app.data.dexcom.DexcomG7BleManager,
    private val ecoBle: EcoBleManager,
    private val ecoSource: SibionicsEcoSource,
    private val statusHolder: SibionicsStatusHolder,
    private val appLogger: AppLogger,
    @ApplicationContext private val context: Context
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<SetupState>(SetupState.Idle)
    val state: StateFlow<SetupState> = _state.asStateFlow()

    /** Job da etapa em andamento — garante uma sessão por vez (clique duplo não duplica nada). */
    private var runningJob: Job? = null

    /** PIN digitado para o SmartGuide — guardado para "tentar de novo" sem digitar outra vez. */
    @Volatile private var pendingPin: String? = null

    /** Códigos do GS1 Eco já lidos nesta configuração. */
    @Volatile private var ecoBox = EcoBox()

    /** GS1 Eco: o sensor novo que a pessoa mandou iniciar; null = só ler. */
    @Volatile private var ecoStart: EcoStartRequest? = null

    // ── Transições dirigidas pela UI ───────────────────────────────────────────

    fun startSensorChange() {
        if (_state.value !is SetupState.Idle) return   // já em andamento — ignora repetição
        appLogger.usage(LOG, "Fluxo de troca de sensor iniciado")
        _state.value = SetupState.ChoosingSensor
    }

    fun chooseSensor(type: DataSourceType) {
        ecoBox = EcoBox()
        ecoStart = null
        // Dexcom não tem caixa para ler: vai direto ao código (G6: Transmitter ID; G7: código de
        // pareamento de 4 dígitos, PT-3).
        _state.value = when {
            type.isAppBridge -> SetupState.AppSource(type)
            type.isDexcom -> SetupState.EnteringSerial(type)
            else -> SetupState.Instructions(type)
        }
    }

    /**
     * Plano 27, A4 — grava a fonte pelo app ([pkg] = app oficial escolhido, só para a notificação),
     * religa o serviço e mostra "Pronto". Nada de MAC, serial ou aquecimento.
     */
    fun finishAppSource(type: DataSourceType, pkg: String?) {
        if (!type.isAppBridge) return
        if (type == DataSourceType.NOTIFICATION_APP && pkg.isNullOrBlank()) return
        runningJob?.cancel()
        runningJob = scope.launch {
            if (type == DataSourceType.NOTIFICATION_APP) preferences.saveNotificationAppPackage(pkg!!)
            if (preferences.dataSource.first() != type.id) preferences.saveDataSource(type.id)
            appLogger.usage(LOG, "Fonte pelo app configurada", mapOf("fonte" to type.id, "app" to (pkg ?: "")))
            restartService()
            _state.value = SetupState.Ready(type, warmupMinutes = 0)
        }
    }

    fun readyToScan() {
        val type = currentType() ?: return
        _state.value = SetupState.ReadingPackage(type)
    }

    /**
     * A câmera não chegou a ler: permissão negada, leitura cancelada ou o leitor não abriu. Volta
     * ao passo da caixa dizendo o porquê (L19: antes ficava preso em "Lendo o código", sem câmera).
     */
    fun scanAborted(notice: ScanNotice) {
        val s = _state.value as? SetupState.ReadingPackage ?: return
        appLogger.usage(LOG, "Leitura da caixa não aconteceu", mapOf("motivo" to notice.name))
        _state.value = SetupState.Instructions(s.type, notice)
    }

    /** Cancela o que estiver em andamento e volta ao repouso. */
    fun cancel() {
        val running = runningJob
        running?.cancel()
        runningJob = null
        pendingPin = null
        ecoBox = EcoBox()
        ecoStart = null
        _state.value = SetupState.Idle
        if (ecoSource.wizard != null) {
            ecoSource.wizard = null
            scope.launch { running?.join(); undoEco() }
        }
    }

    // ── GS1 Eco: novo ou em uso ────────────────────────────────────────────────

    /** O sensor já está em uso: só ler, sem mudar nada nele. */
    fun ecoAlreadyInUse() {
        val s = _state.value as? SetupState.EcoNewOrInUse ?: return
        ecoStart = null
        search(s.type, s.code)
    }

    /** O sensor é novo e já está no corpo: iniciar agora. */
    fun ecoStartNew() {
        val s = _state.value as? SetupState.EcoNewOrInUse ?: return
        appLogger.usage(LOG, "Início de sensor novo do Eco confirmado")
        ecoStart = EcoStartRequest(askedSecs = nowSecs())
        search(s.type, s.code)
    }

    /** A pessoa aceitou encerrar o sensor que está no transmissor. Vale só para aquele. */
    fun ecoEndOld() {
        val s = _state.value as? SetupState.EcoEndOld ?: return
        val asked = ecoStart ?: return
        appLogger.usage(LOG, "Encerrar o sensor anterior do Eco confirmado", mapOf("inicio" to s.oldStartSecs))
        ecoStart = asked.copy(confirmedSecs = nowSecs(), endSessionStart = s.oldStartSecs)
        search(s.type, s.code)
    }

    /** O sensor novo não começou: volta ao que estava configurado. Se ele já começou, não há o que desfazer. */
    private suspend fun undoEco() {
        if (!preferences.ecoStartUnfinished.first()) return
        // O sensor novo pode ter começado sem a resposta chegar: a leitura confere sozinha, sem enviar comando nenhum, e
        // só então volta ao anterior (SibionicsEcoSource).
        val unsure = ecoSource.stopAndWait()
        val undone = if (unsure) { preferences.expireEcoStart(); false } else preferences.undoEcoStart()
        appLogger.usage(LOG, "Início do Eco cancelado", mapOf("conferindo" to unsure, "voltouAoAnterior" to undone, "fonte" to preferences.dataSource.first()))
        // Desistir logo depois de iniciar pega o serviço ligando, e pará-lo antes de ele aparecer derruba o app.
        delay(SERVICE_RESTART_DELAY_MS)
        restartService()
    }

    /** O pedido venceu com o assistente aberto: a leitura já está voltando ao sensor anterior; a tela diz o que houve. */
    private fun onEcoExpired(endedOld: Boolean) {
        val code = when (val s = _state.value) {
            is SetupState.EcoEndOld -> s.code
            is SetupState.Pairing -> s.code
            is SetupState.Failed -> s.code
            else -> return
        }
        runningJob?.cancel()
        runningJob = null
        _state.value = SetupState.Failed(if (endedOld) FailureReason.ECO_OLD_ENDED else FailureReason.ECO_START_EXPIRED,
            DataSourceType.SIBIONICS_GS1_ECO, code)
    }

    private fun nowSecs() = System.currentTimeMillis() / 1000

    /** SmartGuide: digitar o número de série em vez de ler a embalagem. */
    fun enterSerialManually() {
        val type = currentType() ?: return
        _state.value = SetupState.EnteringSerial(type)
    }

    fun onSerialEntered(text: String) {
        val type = currentType() ?: return
        if (type == DataSourceType.DEXCOM_G7) {
            onDexcomG7Code(text)
            return
        }
        if (type == DataSourceType.DEXCOM_G6) {
            val id = text.trim().uppercase().filter { it.isLetterOrDigit() }
            if (!DexcomGatt.isValidTransmitterId(id)) {
                _state.value = SetupState.EnteringSerial(type, invalid = true)
                return
            }
            appLogger.usage(LOG, "Transmitter ID do G6 digitado")
            search(type, SensorCode(connectionCode = id, serial = id))
            return
        }
        if (type == DataSourceType.MEDLEVENSOHN_SMART2) {
            val serial = text.trim().uppercase().filter { it.isLetterOrDigit() }
            if (serial.length !in 6..MedLevensohnGatt.SERIAL_LENGTH) {
                _state.value = SetupState.EnteringSerial(type, invalid = true)
                return
            }
            search(type, SensorCode(connectionCode = serial, serial = serial))
            return
        }
        val serial = SmartGuidePackageParser.normalizeSerial(text)
        if (serial == null) {
            _state.value = SetupState.EnteringSerial(type, invalid = true)
            return
        }
        appLogger.usage(LOG, "Serial digitado à mão")
        _state.value = SetupState.EnteringPin(type, SensorCode(connectionCode = serial, serial = serial))
    }

    /**
     * PT-3 — Dexcom G7: valida o código de pareamento (4 dígitos), grava, reinicia o serviço e espera um dos G7
     * pareados aceitar o código (o endereço só é salvo aí). Só segue se houver um G7 pareado neste celular: o primeiro
     * pareamento é pelo app oficial (exige credenciais dele que o GluView não tem).
     */
    private fun onDexcomG7Code(text: String) {
        val type = DataSourceType.DEXCOM_G7
        val code = text.trim().filter { it.isDigit() }
        if (!com.gluview.app.data.dexcom.DexcomG7Auth.isValidPairingCode(code)) {
            _state.value = SetupState.EnteringSerial(type, invalid = true)
            return
        }
        if (runningJob?.isActive == true) return
        runningJob = scope.launch {
            // Sem permissão ou com o Bluetooth desligado a lista de pareados vem vazia: mandar parear não resolveria.
            val sensor = SensorCode(connectionCode = code, serial = "")
            val paired = dexcomG7Ble.bondedG7s().orEmpty().size
            val reason = BluetoothAccess.problem(context, search = false) ?: FailureReason.G7_NOT_PAIRED.takeIf { paired == 0 }
            if (reason != null) {
                appLogger.error(LOG, "Dexcom G7 não configurado", mapOf("motivo" to reason.name))
                _state.value = SetupState.Failed(reason, type, sensor)
                return@launch
            }
            val startedMs = System.currentTimeMillis()
            _state.value = SetupState.Pairing(type, sensor)
            preferences.saveDexcomG7Code(code)
            if (preferences.dataSource.first() != type.id) preferences.saveDataSource(type.id)
            appLogger.usage(LOG, "Dexcom G7 configurado", mapOf("pareados" to paired))
            dexcomG7Ble.codeRefused.value = false
            restartService()
            val accepted = withTimeoutOrNull(DEXCOM_G7_TRIAL_MS * paired) {
                combine(preferences.dexcomG7Mac, dexcomG7Ble.codeRefused) { mac, refused -> if (mac.isNotBlank()) true else if (refused) false else null }
                    .first { it != null }
            }
            when (accepted) {
                true -> dexcomReady(type, startedMs)
                false -> _state.value = SetupState.Failed(FailureReason.WRONG_G7_CODE, type, sensor)
                null -> _state.value = SetupState.Failed(FailureReason.SENSOR_NOT_FOUND, type, sensor)
            }
        }
    }

    /**
     * Smart 2.0: não há código de embalagem conhecido — procura o sensor da família mais perto
     * (`AiDEX X-`/`LinX-`/`Lumi-`/`Smart-`).
     */
    fun searchNearby() {
        val type = currentType() ?: return
        search(type, SensorCode(connectionCode = ANY_SERIAL, serial = ""))
    }

    /** A pessoa disse qual dos sensores por perto é o dela. */
    fun onNearbyChosen(sensor: NearbySensor) {
        val s = _state.value as? SetupState.ChooseNearby ?: return
        if (runningJob?.isActive == true) return
        runningJob = scope.launch { adoptMedLev(s.type, sensor) }
    }

    /** PIN de 6 dígitos digitado: guarda e procura o sensor. */
    fun onPinEntered(pin: String) {
        val s = _state.value as? SetupState.EnteringPin ?: return
        val clean = pin.trim()
        if (clean.length != SMARTGUIDE_PIN_LENGTH || !clean.all(Char::isDigit)) {
            _state.value = s.copy(invalid = true)
            return
        }
        pendingPin = clean
        search(s.type, s.code)
    }

    /**
     * Tentar de novo. Com a caixa já lida (falha de Bluetooth ou sensor não encontrado), repete só
     * a busca (L19: antes obrigava a escanear a caixa outra vez). Devolve true quando a tela precisa
     * abrir a câmera.
     */
    fun retry(): Boolean {
        val s = _state.value as? SetupState.Failed ?: return false
        val type = s.type
        val code = s.code
        return when {
            type == null -> { _state.value = SetupState.ChoosingSensor; false }
            // ID ou código errado: volta para digitar (tentar de novo com o mesmo daria o mesmo erro).
            s.reason == FailureReason.WRONG_TRANSMITTER_ID || s.reason == FailureReason.WRONG_G7_CODE -> { _state.value = SetupState.EnteringSerial(type); false }
            type == DataSourceType.DEXCOM_G7 -> { onDexcomG7Code(code?.connectionCode.orEmpty()); false }
            code != null && type == DataSourceType.ACCU_CHEK_SMARTGUIDE && pendingPin == null ->
                { _state.value = SetupState.EnteringPin(type, code); false }
            code != null -> {
                if (type.isSibionicsEco) {
                    // Ainda pode estar esperando um sensor atrasado (runEcoSearch). O toque renova o pedido, mas nunca a
                    // autorização de encerrar: para isso a tela pergunta de novo.
                    runningJob?.cancel(); runningJob = null
                    ecoStart = ecoStart?.copy(confirmedSecs = nowSecs(), endSessionStart = null)
                }
                search(type, code); false
            }
            else -> { _state.value = SetupState.ReadingPackage(type); true }
        }
    }

    /**
     * Recebe o conteúdo bruto do código lido na embalagem e conduz o resto sozinho:
     * valida → procura o sensor correspondente → salva → reinicia o serviço.
     */
    fun onPackageScanned(rawValue: String) {
        val type = currentType() ?: return
        if (runningJob?.isActive == true) return

        runningJob = scope.launch {
            if (type == DataSourceType.ACCU_CHEK_SMARTGUIDE) {
                val pkg = SmartGuidePackageParser.parse(rawValue)
                if (pkg == null) {
                    appLogger.error(LOG, "Código da embalagem não é de um SmartGuide")
                    _state.value = SetupState.Failed(FailureReason.INVALID_CODE, type)
                    return@launch
                }
                appLogger.usage(LOG, "Embalagem do SmartGuide lida", mapOf("validade" to (pkg.expiryDate?.toString() ?: "?")))
                _state.value = SetupState.EnteringPin(type, pkg.toSensorCode(), pkg.expiryDate)
                return@launch
            }
            if (type == DataSourceType.SIBIONICS_GS1_ECO) {
                val (box, notice) = ecoBox.read(rawValue)
                ecoBox = box
                appLogger.usage(LOG, "Código do Eco lido", mapOf("aviso" to (notice?.name ?: "completo")))
                val code = box.code
                _state.value = if (code == null || notice != null) SetupState.Instructions(type, notice) else SetupState.EcoNewOrInUse(type, code)
                return@launch
            }
            val parsed = SibionicsQrParser.parse(rawValue)
            val code = parsed?.let {
                SensorCode(
                    connectionCode = it.customerId.ifBlank { SibionicsQrParser.connectionCodeFrom(it.serial) },
                    serial         = it.serial
                )
            }
            // O GS3 usa o código só para achar o sensor; os outros dois precisam dele certo para calibrar.
            if (code == null || !code.isValid || (type != DataSourceType.SIBIONICS_GS3 && !SibionicsQrParser.isConnectionCode(code.connectionCode))) {
                appLogger.error(LOG, "Código da embalagem não reconhecido")
                _state.value = SetupState.Failed(FailureReason.INVALID_CODE, type)
                return@launch
            }

            appLogger.usage(LOG, "Embalagem lida — identidade do sensor derivada",
                mapOf("temSerial" to code.serial.isNotBlank()))
            runSearch(type, code)
        }
    }

    /** Repete a busca com uma caixa já lida. */
    private fun search(type: DataSourceType, code: SensorCode) {
        if (runningJob?.isActive == true) return
        runningJob = scope.launch { runSearch(type, code) }
    }

    private suspend fun runSearch(type: DataSourceType, code: SensorCode) {
        // Sem rádio ligado não há o que procurar. Checar aqui (e não deixar a busca falhar por
        // timeout) é o que diferencia "ligue o Bluetooth" de "não encontramos seu sensor" —
        // duas telas com ações completamente diferentes para quem está com a caixa na mão.
        BluetoothAccess.problem(context)?.let { reason ->
            appLogger.error(LOG, "Busca abortada — Bluetooth indisponível", mapOf("motivo" to reason.name))
            _state.value = SetupState.Failed(reason, type, code)
            return
        }

        if (type == DataSourceType.ACCU_CHEK_SMARTGUIDE) {
            runSmartGuideSearch(type, code)
            return
        }
        if (type == DataSourceType.MEDLEVENSOHN_SMART2) {
            runMedLevSearch(type, code)
            return
        }
        if (type == DataSourceType.DEXCOM_G6) {
            runDexcomSetup(type, code)
            return
        }
        if (type == DataSourceType.SIBIONICS_GS1_ECO) {
            runEcoSearch(type, code)
            return
        }

        _state.value = SetupState.Searching(type, code)

        val found = connectedSibionics(code) ?: runCatching { discovery.findSensor(code, SibionicsIdentityMatcher()) }
            .onFailure { e ->
                if (e is CancellationException) throw e
                appLogger.error(LOG, "Busca do sensor falhou",
                    mapOf("erro" to (e.message ?: e::class.simpleName.orEmpty())))
            }
            .getOrNull()

        if (found == null) {
            _state.value = SetupState.Failed(FailureReason.SENSOR_NOT_FOUND, type, code)
            return
        }

        currentCoroutineContext().ensureActive() // a pessoa saiu da tela: o sensor não muda mais
        _state.value = SetupState.Connecting(type, code)
        val applied = applySensor(type, code, found)
        currentCoroutineContext().ensureActive()
        _state.value = if (applied != null) SetupState.Ready(type, WARMUP_MINUTES, fineTune = applied.fineTune)
            else SetupState.Failed(FailureReason.UNKNOWN, type, code)
    }

    /** O sensor desta caixa, se já está conectado ao GluView: conectado ele não anuncia, e a busca nunca o acharia. */
    private suspend fun connectedSibionics(code: SensorCode): SensorDiscovery.Found? {
        val status = statusHolder.status.value
        val mac = preferences.sibionicsMac.first()
        if (!status.connected || mac.isBlank() || code.connectionCode != savedSibionicsCode() ||
            !DataSourceType.fromId(preferences.dataSource.first()).isSibionics) return null
        appLogger.usage(LOG, "Sensor da caixa já está conectado — usando o endereço salvo", mapOf("mac" to mac))
        return SensorDiscovery.Found(preferences.sibionicsBleName.first(), mac, status.rssi ?: 0)
    }

    /** Sensor gravado. [fineTune] = ajuste fino que ele já tinha e voltou da conta. */
    private class Applied(val fineTune: Double?)

    private suspend fun savedSibionicsCode(): String =
        preferences.sibionicsCustomerId.first().ifBlank { SibionicsQrParser.connectionCodeFrom(preferences.sibionicsSerial.first()) }.trim()

    // ── Accu-Chek SmartGuide ───────────────────────────────────────────────────

    /**
     * SmartGuide: acha o sensor (já pareado neste celular — pelo GluView ou pelo app oficial — ou
     * anunciando `AC-<serial>`), grava serial + PIN, reinicia o serviço e espera o pareamento.
     * O pareamento em si acontece no serviço ([AccuChekBleManager]), que responde ao Android com o PIN.
     */
    private suspend fun runSmartGuideSearch(type: DataSourceType, code: SensorCode) {
        val pin = pendingPin ?: run { _state.value = SetupState.EnteringPin(type, code); return }
        _state.value = SetupState.Searching(type, code)

        val bonded = accuChekBle.findBondedSensor(code.serial)
        val address = bonded?.address ?: scanSmartGuide(code)
        if (address == null) {
            _state.value = SetupState.Failed(FailureReason.SENSOR_NOT_FOUND, type, code)
            return
        }
        appLogger.usage(LOG, "SmartGuide encontrado", mapOf("jaPareado" to (bonded != null)))

        _state.value = SetupState.Connecting(type, code)
        val sameSensor = preferences.accuChekSerial.first() == code.serial
        if (sameSensor) preferences.saveAccuChekPin(pin) else preferences.setAccuChekSensor(code.serial, pin)
        preferences.saveAccuChekMac(address)
        if (preferences.dataSource.first() != type.id) preferences.saveDataSource(type.id)

        _state.value = SetupState.Pairing(type, code)
        // Assina os eventos ANTES de reiniciar o serviço, para não perder um pareamento rápido.
        when (val outcome = awaitPairing { restartService() }) {
            AccuChekBleManager.LinkEvent.Ready -> {
                delay(READY_SETTLE_MS) // a fonte grava os minutos do sensor logo depois do "pronto"
                val minute = statusHolder.status.value.lastIndex
                val warmupLeft = if (minute < 0) WARMUP_MINUTES else (WARMUP_MINUTES - minute).coerceIn(0, WARMUP_MINUTES)
                appLogger.usage(LOG, "SmartGuide pareado e lendo", mapOf("minutoDoSensor" to minute))
                _state.value = SetupState.Ready(type, warmupLeft)
            }
            null -> {
                appLogger.error(LOG, "Pareamento do SmartGuide não terminou a tempo")
                _state.value = SetupState.Failed(FailureReason.PAIRING_TIMEOUT, type, code)
            }
            else -> {
                appLogger.error(LOG, "Pareamento do SmartGuide falhou", mapOf("evento" to outcome.toString()))
                pendingPin = null // provável PIN errado: pede de novo no "tentar de novo"
                _state.value = SetupState.Failed(FailureReason.PAIRING_FAILED, type, code)
            }
        }
    }

    /** Roda [start] e espera o primeiro evento decisivo do pareamento (pronto ou falha), ou null no prazo. */
    private suspend fun awaitPairing(start: suspend () -> Unit): AccuChekBleManager.LinkEvent? = coroutineScope {
        val waiter = async {
            withTimeoutOrNull(PAIRING_WINDOW_MS) {
                accuChekBle.events.first { e ->
                    e == AccuChekBleManager.LinkEvent.Ready ||
                        (e is AccuChekBleManager.LinkEvent.Pairing &&
                            (e.state == AccuChekBleManager.PairingState.FAILED || e.state == AccuChekBleManager.PairingState.LOST))
                }
            }
        }
        start()
        waiter.await()
    }

    /** Busca `AC-<serial>` pela janela do gerenciador (30 s); null se não achar. */
    private suspend fun scanSmartGuide(code: SensorCode): String? = suspendCancellableCoroutine { cont ->
        accuChekBle.startScan(code.serial, onTimeout = { if (cont.isActive) cont.resume(null) }) { _, address, _ ->
            accuChekBle.stopScan()
            if (cont.isActive) cont.resume(address)
        }
        cont.invokeOnCancellation { accuChekBle.stopScan() }
    }

    // ── Dexcom G6 ───────────────────────────────────────────────────────────────

    /**
     * Guarda o Transmitter ID (ID novo = esquece endereço e relógio do anterior), reinicia o serviço e
     * espera o primeiro ciclo do transmissor: ele anuncia a cada ~5 min, então a espera vai até 6,5 min.
     * Autenticou → pronto (já medindo, aquecendo com os minutos que faltam, ou só conectado);
     * tokenHash errado → "confira o Transmitter ID"; nada → "não encontramos".
     */
    private suspend fun runDexcomSetup(type: DataSourceType, code: SensorCode) {
        val setupStartedMs = System.currentTimeMillis()
        preferences.setDexcomG6Transmitter(code.serial)
        if (preferences.dataSource.first() != type.id) preferences.saveDataSource(type.id)
        _state.value = SetupState.Pairing(type, code)
        val outcome = coroutineScope {
            // Assina ANTES de reiniciar o serviço: o primeiro ciclo pode ser imediato.
            val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(DEXCOM_FIRST_CYCLE_MS) {
                    dexcomBle.events.first {
                        it is DexcomG6BleManager.LinkEvent.Authenticated || it is DexcomG6BleManager.LinkEvent.WrongTransmitterId
                    }
                }
            }
            restartService()
            waiter.await()
        }
        when (outcome) {
            DexcomG6BleManager.LinkEvent.WrongTransmitterId -> {
                appLogger.error(LOG, "G6 recusou o Transmitter ID")
                _state.value = SetupState.Failed(FailureReason.WRONG_TRANSMITTER_ID, type, code)
            }
            null -> {
                appLogger.error(LOG, "G6 não apareceu no primeiro ciclo")
                _state.value = SetupState.Failed(FailureReason.SENSOR_NOT_FOUND, type, code)
            }
            else -> dexcomReady(type, setupStartedMs)
        }
    }

    /** O Dexcom aceitou o código: espera a primeira leitura para dizer se já está medindo ou ainda aquecendo. */
    private suspend fun dexcomReady(type: DataSourceType, setupStartedMs: Long) {
        // A leitura é a do último ciclo (até 5 min antes): conta a de até 10 min antes do começo. O status foi
        // zerado quando a fonte reiniciou, então não é a do sensor anterior.
        val measuring = withTimeoutOrNull(DEXCOM_FIRST_READING_MS) {
            while (statusHolder.status.value.lastReadingMs < setupStartedMs - DEXCOM_READING_AGE_MS) delay(250)
            true
        } == true
        val warmupLeft = if (measuring) 0 else statusHolder.status.value.warmupMinutesLeft()
        appLogger.usage(LOG, "Dexcom autenticado", mapOf("jaMedindo" to measuring, "aquecimentoMin" to warmupLeft))
        _state.value = SetupState.Ready(type, warmupLeft, connectedOnly = !measuring && warmupLeft == 0)
    }

    // ── Sibionics GS1 Eco ───────────────────────────────────────────────────────

    /**
     * Procura o transmissor pelo nome exato, guarda os códigos, reinicia o serviço e só termina quando o primeiro
     * registro chega: conectar não prova nada, porque uma chave recusada também conecta.
     */
    private suspend fun runEcoSearch(type: DataSourceType, code: SensorCode) {
        _state.value = SetupState.Searching(type, code)
        val transmitter = code.connectionCode
        // Se este transmissor já está conectado ao GluView, ele não anuncia: usa o endereço salvo.
        val known = preferences.ecoMac.first().takeIf { it.isNotBlank() && preferences.ecoTransmitter.first() == transmitter }
        val mac = known ?: ecoBle.find(transmitter, ECO_SCAN_WINDOW_MS)
        if (mac == null) {
            appLogger.error(LOG, "Transmissor do Eco não encontrado")
            _state.value = SetupState.Failed(FailureReason.ECO_NOT_FOUND, type, code)
            return
        }
        val start = ecoStart
        ecoSource.wizard = if (start != null) ::onEcoExpired else null
        _state.value = SetupState.Pairing(type, code)
        // Inteiro, mesmo se a pessoa cancelar agora: parar no meio deixaria o serviço sem ler sensor nenhum.
        withContext(NonCancellable) {
            // Para já, antes de gravar: a situação da leitura anterior não pode valer como resposta desta.
            ecoSource.stopAndWait()
            preferences.saveEcoSensor(transmitter, mac, code.serial, start)
            if (preferences.dataSource.first() != type.id) preferences.saveDataSource(type.id)
            restartService()
        }
        val inTime = withTimeoutOrNull(ECO_FIRST_RECORD_MS) { ecoSource.status.first { it.phase in ECO_ANSWERS } }
        if (inTime == null) {
            val now = ecoSource.status.value
            appLogger.usage(LOG, "Configuração do Eco demorou", mapOf("situacao" to now.phase.name, "novo" to (start != null)))
            _state.value = SetupState.Failed(when {
                now.endedOld -> FailureReason.ECO_OLD_ENDED
                now.silentLinks > 0 -> FailureReason.ECO_REFUSED
                else -> FailureReason.ECO_NOT_FOUND
            }, type, code)
        }
        // O leitor segue tentando: se o sensor responder com a tela de erro aberta, ela passa a dizer a verdade.
        val end = inTime ?: ecoSource.status.first { it.phase in ECO_ANSWERS }
        appLogger.usage(LOG, "Configuração do Eco terminou", mapOf("situacao" to end.phase.name, "novo" to (start != null)))
        _state.value = when (end.phase) {
            EcoStatus.Phase.RECEIVING, EcoStatus.Phase.STARTED -> {
                ecoSource.wizard = null
                val ageMin = if (end.startSecs > 0) (nowSecs() - end.startSecs) / 60 else 0L
                SetupState.Ready(type, (WARMUP_MINUTES - ageMin).coerceIn(0L, WARMUP_MINUTES.toLong()).toInt(),
                    noGlucose = EcoSensorCode.sensitivity(code.serial) == null)
            }
            EcoStatus.Phase.BUSY -> SetupState.EcoEndOld(type, code, end.busySince)
            else -> SetupState.Failed(when {
                end.endedOld -> FailureReason.ECO_OLD_ENDED
                end.phase == EcoStatus.Phase.START_REFUSED -> FailureReason.ECO_START_REFUSED
                else -> FailureReason.ECO_REFUSED
            }, type, code)
        }
    }

    // ── Smart 2.0 (MedLevensohn / AiDEX X) ─────────────────────────────────────

    /**
     * Procura o sensor: com [code].serial, só o que termina nele; sem, mostra os que estão por perto para a pessoa
     * confirmar qual é o seu.
     */
    private suspend fun runMedLevSearch(type: DataSourceType, code: SensorCode) {
        _state.value = SetupState.Searching(type, code)
        val wanted = code.serial.ifBlank { null }
        val found = scanMedLev(wanted)
        appLogger.usage(LOG, "Busca do Smart 2.0", mapOf("achados" to found.joinToString { it.name }))
        when {
            found.isEmpty() -> _state.value = SetupState.Failed(FailureReason.SENSOR_NOT_FOUND, type, code)
            wanted == null -> _state.value = SetupState.ChooseNearby(type, found)
            else -> adoptMedLev(type, found.first())
        }
    }

    /**
     * Guarda serial + endereço, reinicia o serviço e espera a sessão abrir. O pareamento do Android, quando houver, é
     * feito pelo próprio sensor (o Juggluco não chama createBond).
     */
    private suspend fun adoptMedLev(type: DataSourceType, sensor: NearbySensor) {
        val setupStartedMs = System.currentTimeMillis()
        val serial = sensor.serial
        val foundCode = SensorCode(connectionCode = serial, serial = serial)
        _state.value = SetupState.Connecting(type, foundCode)
        preferences.saveMedLevensohnSensor(serial, sensor.address)
        if (preferences.dataSource.first() != type.id) preferences.saveDataSource(type.id)
        _state.value = SetupState.Pairing(type, foundCode)
        restartService()
        val opened = withTimeoutOrNull(PAIRING_WINDOW_MS) {
            while (!medLevBle.isConnected) delay(500)
            true
        } == true
        if (opened) {
            // A sessão traz o histórico e a última leitura logo em seguida: se alguma chegar, o sensor
            // já está medindo e a tela diz isso; senão ele ainda aquece (o assistente dizia "assim que
            // terminar de aquecer" mesmo com o sensor no minuto 125 — plano 14_, V2).
            val measuring = withTimeoutOrNull(MEDLEV_FIRST_READING_MS) {
                // Leitura de até 10 min antes do começo (a última do sensor pode ser do minuto anterior); o
                // status foi zerado quando a fonte reiniciou, então ela é deste sensor.
                while (statusHolder.status.value.lastReadingMs < setupStartedMs - DEXCOM_READING_AGE_MS) delay(250)
                true
            } == true
            appLogger.usage(LOG, "Smart 2.0 conectado e com sessão aberta", mapOf("jaMedindo" to measuring))
            _state.value = SetupState.Ready(type, 0, connectedOnly = !measuring)
        } else {
            appLogger.error(LOG, "Smart 2.0 não abriu a sessão a tempo")
            _state.value = SetupState.Failed(FailureReason.PAIRING_TIMEOUT, type, foundCode)
        }
    }

    /**
     * Busca pelo gerenciador do Smart 2.0 (30 s). Depois do primeiro achado espera um pouco pelos outros e devolve do
     * sinal mais forte (o que está no corpo) para o mais fraco.
     */
    private suspend fun scanMedLev(serial: String?): List<NearbySensor> {
        val candidates = LinkedHashMap<String, Triple<String, String, Int>>()
        return try {
            withTimeoutOrNull(MEDLEV_SCAN_WINDOW_MS) {
                medLevBle.startScan(serial) { name, mac, rssi -> synchronized(candidates) { candidates[mac] = Triple(name, mac, rssi) } }
                while (synchronized(candidates) { candidates.isEmpty() }) delay(250)
                delay(if (serial == null) MEDLEV_NEARBY_MS else MEDLEV_SETTLE_MS)
                synchronized(candidates) { candidates.values.sortedByDescending { it.third } }.map { NearbySensor(it.first, it.second) }
            }.orEmpty()
        } finally {
            medLevBle.stopScan()
        }
    }

    // ── Efeitos ────────────────────────────────────────────────────────────────

    /**
     * Grava a configuração do sensor encontrado e reinicia o serviço para adotá-lo. Null = não deu para gravar, e o
     * sensor de antes continua.
     *
     * Espelha o que a tela antiga fazia ao salvar, com uma diferença: o endereço não vem de uma
     * escolha do usuário, vem da identidade da embalagem — e o nome anunciado é memorizado junto,
     * para que reconexões futuras possam confirmar que o rádio continua sendo o sensor certo.
     *
     * Vai até o fim mesmo que a pessoa saia: metade gravada é um sensor lido com o estado do outro.
     */
    private suspend fun applySensor(type: DataSourceType, code: SensorCode, found: SensorDiscovery.Found): Applied? = withContext(NonCancellable) {
        val oldCode = savedSibionicsCode()
        val isNewSensor = code.connectionCode.isNotBlank() && code.connectionCode != oldCode
        // Sem sensor guardado aqui, este pode ser o que a conta já usava antes de reinstalar o app.
        val resumed = if (isNewSensor && oldCode.isBlank()) sensorHistory.findSibionics(code.connectionCode) else null
        var saved = false
        restartService {
            // O período novo entra antes da configuração: se o app fechar entre os dois, as leituras do sensor de antes
            // já são de outro período e não mudam de hora.
            if (resumed != null) sensorHistory.adopt(resumed)
            else if (isNewSensor) sensorHistory.startLocal(found.mac, code.serial, code.connectionCode, type.id)
            // Sensor físico diferente: o estado do algoritmo e a âncora de idade são do sensor
            // ANTERIOR e não podem ser herdados — reaproveitá-los data as leituras novas com a
            // idade do sensor velho e polui a calibração.
            preferences.saveSibionicsSetup(found.mac, code.serial, code.connectionCode, found.name, type.id, newSensor = isNewSensor,
                calFactor = resumed?.fineTune ?: 1.0)
            saved = true
            appLogger.usage(LOG, if (isNewSensor) "Sensor novo configurado" else "Mesmo sensor reconfigurado — estado preservado",
                mapOf("mac" to found.mac, "nome" to found.name, "fonte" to type.id, "ajusteDoServidor" to (resumed?.fineTune ?: "nenhum")))
        }
        if (!saved) return@withContext null
        // Só com a leitura já religada: uma internet lenta não pode deixar a pessoa sem glicemia.
        runCatching { sensorHistory.flushPending(); resumed?.let { sensorHistory.correct(it) } }
        Applied(resumed?.fineTune?.takeIf { it != 1.0 })
    }

    private suspend fun restartService(whileStopped: suspend () -> Unit = {}) {
        restartReadingService(context, whileStopped).onFailure { e ->
            appLogger.error(LOG, "Falha ao reiniciar o serviço após configurar o sensor",
                mapOf("erro" to (e.message ?: e::class.simpleName.orEmpty())))
        }
    }

    private fun currentType(): DataSourceType? = when (val s = _state.value) {
        is SetupState.Instructions  -> s.type
        is SetupState.ReadingPackage -> s.type
        is SetupState.EnteringSerial -> s.type
        is SetupState.EnteringPin   -> s.type
        is SetupState.EcoNewOrInUse -> s.type
        is SetupState.EcoEndOld     -> s.type
        is SetupState.ChooseNearby  -> s.type
        is SetupState.Searching     -> s.type
        is SetupState.Connecting    -> s.type
        is SetupState.Pairing       -> s.type
        is SetupState.Failed        -> s.type
        is SetupState.AppSource     -> s.type
        else                        -> null
    }

    private companion object {
        const val LOG = "SENSOR_SETUP"
        const val SERVICE_RESTART_DELAY_MS = 800L
        /** Aquecimento do Sibionics e do SmartGuide, exibido na tela final (ver SibionicsSensorStatus.WARMUP_MINUTES). */
        const val WARMUP_MINUTES = 60
        const val SMARTGUIDE_PIN_LENGTH = 6
        /** Prazo do pareamento: reiniciar o serviço, conectar e o usuário responder à janela do sistema. */
        const val PAIRING_WINDOW_MS = 150_000L
        const val READY_SETTLE_MS = 800L
        const val MEDLEV_FIRST_READING_MS = 8_000L
        const val DEXCOM_FIRST_CYCLE_MS = 390_000L
        const val DEXCOM_FIRST_READING_MS = 20_000L
        const val DEXCOM_READING_AGE_MS = 10 * 60_000L
        /** O app tenta cada G7 pareado por 11 min; o que está em uso costuma responder em 5. */
        const val DEXCOM_G7_TRIAL_MS = 12 * 60_000L
        const val MEDLEV_SCAN_WINDOW_MS = 30_000L
        const val ECO_SCAN_WINDOW_MS = 45_000L
        /** Cobre as três conexões que o leitor tenta antes de concluir que o transmissor recusou. */
        const val ECO_FIRST_RECORD_MS = 240_000L
        val ECO_ANSWERS = setOf(EcoStatus.Phase.RECEIVING, EcoStatus.Phase.STARTED, EcoStatus.Phase.BUSY,
            EcoStatus.Phase.START_REFUSED, EcoStatus.Phase.REFUSED)
        const val MEDLEV_SETTLE_MS = 1_500L
        const val MEDLEV_NEARBY_MS = 4_000L
        /** Código de "qualquer sensor da família" (busca sem serial). */
        const val ANY_SERIAL = "****"
    }
}
