package com.gluview.app.data.repository

import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.local.entity.unreliable
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.data.source.DataSourceType

/** O que sobe para o GluSync e com que nome: a mesma regra na fila ao vivo, no histórico e na conferência da madrugada. */
internal object CloudUpload {
    /** Leituras por pedido, com margem sob o teto de 5000 do servidor. */
    const val BATCH = 4000
    /** Medida neste celular por um sensor que ninguém anotou qual era. */
    const val UNKNOWN_DEVICE = "GluView-Backfill"

    /**
     * Só o que uma fonte deste celular mediu e o sensor garante. No modo nuvem o banco guarda cópias do GluSync, em versões
     * antigas com a hora da consulta. [confirmedOnly]: modo "Precisas a cada 5min", em que a provisória do Sibionics fica
     * de fora.
     */
    fun wants(e: GlucoseEntity, confirmedOnly: Boolean): Boolean =
        e.sgvMgDl > 0 && !e.isStale && !e.unreliable && !EcoGlucoseEngine.cameFromCloud(e.sensorMac) &&
            !(confirmedOnly && e.confirmed == false)

    /** O servidor junta pela data e mostra este nome como origem. Ele trata [EcoGlucoseEngine.DEVICE] à parte: fica fora da dose. */
    fun device(source: DataSourceType): String = when (source) {
        DataSourceType.SIBIONICS_NACIONAL, DataSourceType.SIBIONICS_CHINES, DataSourceType.SIBIONICS_GS3 -> "GluView-Sibionics"
        DataSourceType.SIBIONICS_GS1_ECO -> EcoGlucoseEngine.DEVICE
        DataSourceType.LIBRE2_PLUS -> "GluView-Libre2"
        DataSourceType.LIBRE3 -> "GluView-Libre3"
        DataSourceType.ACCU_CHEK_SMARTGUIDE -> "GluView-SmartGuide"
        DataSourceType.MEDLEVENSOHN_SMART2 -> "GluView-Medlevensohn"
        DataSourceType.DEXCOM_G6 -> "GluView-DexcomG6"
        DataSourceType.DEXCOM_G7 -> "GluView-DexcomG7"
        DataSourceType.LIBRE_BRIDGE_MIAOMIAO, DataSourceType.LIBRE_BRIDGE_BUBBLE, DataSourceType.LIBRE_BRIDGE_ATOM -> "GluView-LibreReader"
        // O número veio de outro app no celular (notificação ou broadcast).
        DataSourceType.NOTIFICATION_APP -> "GluView-NotifApp"
        DataSourceType.XDRIP_BROADCAST_IN -> "GluView-xDripIn"
        DataSourceType.GLUSYNC -> UNKNOWN_DEVICE
    }

    /** O nome da fonte que gravou uma leitura com este [sensorMac]. [sources]: endereço do sensor → id da fonte. */
    fun device(sensorMac: String?, sources: Map<String, String>): String = when {
        EcoGlucoseEngine.isEcoSensor(sensorMac) -> EcoGlucoseEngine.DEVICE
        sensorMac == null -> UNKNOWN_DEVICE
        sensorMac.startsWith(FROM_NOTIFICATION) -> device(DataSourceType.NOTIFICATION_APP)
        sensorMac.startsWith(FROM_XDRIP) -> device(DataSourceType.XDRIP_BROADCAST_IN)
        else -> device(DataSourceType.fromId(sources[sensorMac]))
    }

    /** Começo do `sensorMac` das leituras que vieram de outro app. */
    const val FROM_NOTIFICATION = "app:"
    const val FROM_XDRIP = "xdrip:"
}
