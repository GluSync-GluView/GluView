package com.gluview.app.data.sibionics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Seam observável do estado do sensor Sibionics (Frente B).
 *
 * A fonte BLE (`SibionicsBleSource`) escreve aqui a cada leitura/evento; a UI
 * (Home/Diagnóstico) e o avaliador de aviso de saúde leem deste StateFlow.
 * Singleton para ser compartilhado entre o serviço e os ViewModels via Hilt.
 */
@Singleton
class SibionicsStatusHolder @Inject constructor() {
    private val _status = MutableStateFlow(SibionicsSensorStatus())
    val status: StateFlow<SibionicsSensorStatus> = _status.asStateFlow()

    fun set(status: SibionicsSensorStatus) { _status.value = status }
    fun update(transform: (SibionicsSensorStatus) -> SibionicsSensorStatus) = _status.update(transform)

    /**
     * Registra uma leitura recebida (atualiza início/index/último-dado). [live] = medida agora; a do histórico não diz
     * que o sensor está conectado, e [nowMs] é a hora em que foi medida.
     */
    fun onReading(
        index: Int,
        sensorStartMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        batteryMv: Int = 0,
        live: Boolean = true
    ) = _status.update {
        it.copy(
            connected     = live || it.connected,
            lastReadingMs = if (live) nowMs else maxOf(it.lastReadingMs, nowMs),
            lastIndex     = index,
            lastWarnedMs  = 0L,
            // Mantém o início já conhecido; só adota o reconstruído se ainda não temos um
            sensorStartMs = if (it.sensorStartMs > 0L) it.sensorStartMs else sensorStartMs,
            batteryMv     = if (batteryMv > 0) batteryMv else it.batteryMv
        )
    }

    /**
     * O sensor mandou uma medição que o próprio algoritmo diz não ser confiável: ele está ligado e o relógio dele vale,
     * mas não conta como leitura nova. Os parâmetros são os de [onReading].
     */
    fun onUnreliable(index: Int, sensorStartMs: Long, nowMs: Long, batteryMv: Int = 0, live: Boolean = true) = _status.update {
        it.copy(
            connected     = live || it.connected,
            lastWarnedMs  = maxOf(it.lastWarnedMs, nowMs),
            lastIndex     = index,
            sensorStartMs = if (it.sensorStartMs > 0L) it.sensorStartMs else sensorStartMs,
            batteryMv     = if (batteryMv > 0) batteryMv else it.batteryMv
        )
    }

    /**
     * Relógio do sensor sem leitura (SmartGuide: CGM Status traz os minutos desde o início mesmo
     * durante o aquecimento, quando ainda não há glicemia). Não mexe em [SibionicsSensorStatus.lastReadingMs].
     */
    fun onSensorClock(index: Int, sensorStartMs: Long) = _status.update {
        it.copy(
            lastIndex     = maxOf(it.lastIndex, index),
            sensorStartMs = if (it.sensorStartMs > 0L) it.sensorStartMs else sensorStartMs
        )
    }

    /** Pedido de calibração do próprio sensor (SmartGuide), ligado/desligado a cada Status/medição. */
    fun onCalibrationRequest(required: Boolean, allowed: Boolean) =
        _status.update { it.copy(calibrationRequired = required, calibrationAllowed = allowed) }

    /** Calibração aceita pelo sensor (SmartGuide): marca a hora para o 2º passo da rotina inicial. */
    fun onCalibrationAccepted(atMs: Long) = _status.update { it.copy(lastCalibrationAcceptedMs = atMs) }

    /** Vida útil, aquecimento e fim de sessão informados pelo próprio sensor (SmartGuide, Dexcom) ou próprios do modelo. */
    fun onSensorLifetime(expiryMinutes: Int? = null, sessionEnded: Boolean? = null, warmupMinutes: Int? = null) = _status.update {
        it.copy(
            expiryMinutes = expiryMinutes?.takeIf { m -> m > 0 } ?: it.expiryMinutes,
            sessionEnded  = sessionEnded ?: it.sessionEnded,
            warmupMinutes = warmupMinutes ?: it.warmupMinutes
        )
    }

    fun onConnectionChanged(connected: Boolean) = _status.update { it.copy(connected = connected) }
    fun onRssi(rssi: Int) = _status.update { it.copy(rssi = rssi) }

    /**
     * Descarta todo o estado acumulado (início/index/leitura/bateria) e passa a rastrear [serial].
     * Necessário porque [onReading] mantém o início já conhecido indefinidamente (para sobreviver
     * a reconexões do MESMO sensor) — sem isto, trocar de sensor físico herda o início antigo e
     * data as leituras novas com a idade do sensor anterior.
     */
    fun resetForNewSensor(serial: String, code: String? = null) { _status.value = SibionicsSensorStatus(serial = serial, code = code) }

    /**
     * Restaura [serial] + a âncora de início PERSISTIDA (ver `AppPreferences.sibionicsSensorStartMs`)
     * depois que o PROCESSO reinicia — este holder é um singleton em memória, então todo restart
     * o recria zerado, o que antes era confundido com "sensor físico diferente" (ver
     * [resetForNewSensor]). Usar isto em vez de [resetForNewSensor] quando já existe uma âncora
     * persistida do mesmo sensor evita reancorar o início com o índice do primeiro pacote de
     * backfill (sempre atrasado em relação ao "ao vivo"), que empurrava as leituras para o futuro.
     */
    fun restoreAnchor(serial: String, sensorStartMs: Long, code: String? = null) {
        _status.value = SibionicsSensorStatus(serial = serial, sensorStartMs = sensorStartMs, code = code)
    }

    /**
     * O sensor que está falando agora começou em [sensorStartMs]. Se não é o que o app acompanhava (outro
     * [serial], ou outro início), o estado do anterior sai inteiro: sem isto o sensor novo herdava a idade,
     * o fim de sessão e o serial do antigo. O início calculado pela idade balança alguns segundos ou minutos
     * a cada leitura, daí a folga. [serial] vazio = o sensor não informa.
     */
    fun adoptSensor(serial: String, sensorStartMs: Long) = _status.update {
        val sameSerial = serial.isBlank() || it.serial.isNullOrBlank() || it.serial == serial
        val sameStart = it.sensorStartMs > 0L && kotlin.math.abs(it.sensorStartMs - sensorStartMs) <= SAME_START_MS
        if (sameSerial && sameStart) it.copy(serial = serial.ifBlank { it.serial })
        else SibionicsSensorStatus(serial = serial.ifBlank { null }, sensorStartMs = sensorStartMs, connected = it.connected, rssi = it.rssi)
    }

    private companion object {
        const val SAME_START_MS = 30 * 60_000L
    }

    /**
     * O MESMO sensor, no meio da sessão, passou a ter outro início (o Medlevensohn recontou os IDs, o
     * SmartGuide reconciliou o início, a hora do celular pulou). Troca só a âncora: conexão, última
     * leitura, bateria, vida útil e fim de sessão continuam valendo. [restoreAnchor] recria o status do
     * zero e é só para o processo que acabou de subir — usado aqui, mostrava "Desconectado" com a sessão
     * aberta (achado no sensor virtual do Medlevensohn, plano 14_, V2, 15/11/2026).
     */
    fun moveAnchor(sensorStartMs: Long) = _status.update { it.copy(sensorStartMs = sensorStartMs) }

    /** Registra a última glicemia bruta do algoritmo (para a tela de calibração). */
    fun onRawMmol(mmol: Double) = _status.update { it.copy(lastRawMmol = mmol) }
}
