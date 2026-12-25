package com.gluview.app.data.sibionics

import android.os.SystemClock
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.GlucoseSource
import com.gluview.app.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * GS1 Eco como fonte do serviço. Por enquanto só guarda os registros crus ([EcoRecordStore]): nenhuma glicemia
 * chega à tela inicial, aos alertas ou à nuvem.
 */
@Singleton
class SibionicsEcoSource @Inject internal constructor(
    private val ble: EcoBleManager,
    private val store: EcoRecordStore,
    private val preferences: AppPreferences,
    private val statusHolder: SibionicsStatusHolder,
    private val appLogger: AppLogger
) : GlucoseSource {

    private val _status = MutableStateFlow(EcoStatus())
    val status: StateFlow<EcoStatus> = _status.asStateFlow()

    @Volatile private var scope: CoroutineScope? = null
    private val reading = Mutex()

    override fun start(type: DataSourceType) {
        if (scope != null) return
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        // Uma leitura por vez: ao reiniciar, a nova espera a anterior soltar o Bluetooth.
        s.launch { reading.withLock { try { read() } finally { ble.detach() } } }
    }

    override fun stop() {
        val s = scope ?: return
        scope = null
        s.cancel()
        statusHolder.onConnectionChanged(false)
        _status.value = EcoStatus()
        appLogger.usage(LOG, "Leitura do Eco parada")
    }

    private suspend fun CoroutineScope.read() {
        val transmitter = preferences.ecoTransmitter.first()
        val mac = preferences.ecoMac.first()
        val sensorCode = preferences.ecoSensorCode.first()
        if (transmitter.isBlank() || mac.isBlank()) {
            appLogger.error(LOG, "Eco sem transmissor configurado")
            return
        }
        statusHolder.resetForNewSensor(sensorCode)
        // Tudo passa por uma fila só: pacotes, quedas e prazos são tratados na ordem, um de cada vez.
        val events = Channel<EcoEvent>(Channel.UNLIMITED)
        ble.attach(onEvent = { events.trySend(it) }, onRssi = statusHolder::onRssi)
        val reader = EcoReader(mac, transmitter, sensorCode, ble, store, SystemEcoClock, onStatus = ::publish,
            logger = { message, extras -> appLogger.usage(LOG, message, extras) })
        guarded(reader) { reader.start() }
        while (isActive) {
            val event = withTimeoutOrNull(reader.waitMs()) { events.receive() } ?: EcoEvent.Timeout
            guarded(reader) { reader.on(event) }
        }
    }

    private suspend fun guarded(reader: EcoReader, block: suspend () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) {
            reader.recover(e::class.simpleName.orEmpty())
        }
    }

    private fun publish(status: EcoStatus) {
        // A fonte já parou: um último aviso não pode marcar o sensor como conectado.
        if (scope == null) return
        _status.value = status
        if (status.startSecs > 0) {
            val startMs = status.startSecs * 1000
            val before = statusHolder.status.value
            // Sensor trocado com a leitura ligada: o início e o índice do anterior não valem mais.
            if (before.sensorStartMs != 0L && before.sensorStartMs != startMs) statusHolder.resetForNewSensor(before.serial.orEmpty())
            statusHolder.onSensorClock(status.lastIndex, startMs)
        }
        statusHolder.onConnectionChanged(status.phase == EcoStatus.Phase.RECEIVING)
    }

    private object SystemEcoClock : EcoClock {
        override fun nowSecs() = System.currentTimeMillis() / 1000
        override fun elapsedMs() = SystemClock.elapsedRealtime()
    }

    private companion object { const val LOG = "SIBIONICS_ECO" }
}
