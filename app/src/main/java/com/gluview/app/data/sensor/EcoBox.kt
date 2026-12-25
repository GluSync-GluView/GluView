package com.gluview.app.data.sensor

import com.gluview.app.data.sibionics.EcoBoxCode

/** Os dois códigos do GS1 Eco, lidos em qualquer ordem, uma leitura por vez. */
internal data class EcoBox(val sensorCode: String? = null, val transmitter: String? = null) {

    /** Para a busca: o transmissor é quem aparece no Bluetooth; o código do sensor vai junto como serial. */
    val code: SensorCode? get() =
        if (sensorCode != null && transmitter != null) SensorCode(connectionCode = transmitter, serial = sensorCode) else null

    /** Junta mais uma leitura. O aviso diz o que falta ou o que foi lido no lugar errado; null = completo. */
    fun read(raw: String): Pair<EcoBox, ScanNotice?> = when (val read = EcoBoxCode.parse(raw)) {
        is EcoBoxCode.Sensor -> copy(sensorCode = read.code).let {
            it to when {
                it.transmitter != null -> null
                sensorCode != null -> ScanNotice.ECO_SENSOR_AGAIN
                else -> ScanNotice.ECO_NEEDS_TRANSMITTER
            }
        }
        is EcoBoxCode.Transmitter -> copy(transmitter = read.name).let {
            it to when {
                it.sensorCode != null -> null
                transmitter != null -> ScanNotice.ECO_TRANSMITTER_AGAIN
                else -> ScanNotice.ECO_NEEDS_SENSOR
            }
        }
        is EcoBoxCode.OtherModel -> this to when (read.model) {
            EcoBoxCode.Model.GS1 -> ScanNotice.ECO_IS_GS1
            EcoBoxCode.Model.SIBIONICS_2 -> ScanNotice.ECO_IS_SIBIONICS_2
        }
        EcoBoxCode.Unreadable -> this to ScanNotice.ECO_UNREADABLE
    }
}
