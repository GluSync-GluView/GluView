package com.gluview.app.data.sibionics

import com.gluview.app.data.sibionics.v116a.SibionicsV116A

/** Glicemia calculada em um minuto do sensor, já como o app oficial mostra. */
internal data class EcoGlucose(val index: Int, val timeSecs: Long, val mmol: Double, val arrow: String)

/**
 * Transforma os registros crus de um sensor em glicemia. Precisa de todos, do primeiro em diante e em ordem
 * ([EcoGlucoseTracker] cuida disso).
 *
 * O cálculo é o V1.1.6A, com a multiplicação por 1,035 que o app oficial faz depois. O gs1-p2-bridge conferiu essa
 * parte final em 44.698 registros do mesmo modelo de sensor (GS1-P2), usando a versão E1.1.5N. As duas versões foram
 * comparadas aqui em 24/12/2026: em sensores simulados de 14 dias a diferença comum é 0 ou 0,1 mmol/L e a maior, 1,0.
 * Nenhuma glicemia foi conferida com ponta de dedo.
 */
internal class EcoGlucoseEngine(sensitivity: Double) {
    private val algorithm = SibionicsV116A(sensitivity.toFloat())

    val isSensorFaulty: Boolean get() = algorithm.isSensorFaulty

    /** Null = nada a mostrar neste minuto: só sai de 5 em 5, depois do aquecimento e com o sensor medindo bem. */
    fun add(record: EcoRecord): EcoGlucose? {
        val mmol = algorithm.process(record.currentRaw / 10f, record.temperatureRaw / 10f, record.index)
        if (record.index < SibionicsSensorStatus.WARMUP_MINUTES || algorithm.isSensorFaulty) return null
        if (!mmol.isFinite() || mmol <= 0f) return null
        val shown = Math.round(10f * (mmol.toDouble() * APP_FACTOR).toFloat()) / 10.0
        return EcoGlucose(record.index, record.timeSecs, shown, arrow(algorithm.trend))
    }

    private fun arrow(trend: Int) = if (trend in -2..2) SibionicsRecorder.trendToArrow(trend) else "→"

    companion object {
        /** Nome com que a glicemia do Eco sobe para o GluSync. */
        const val DEVICE = "GluView-Eco"

        /**
         * [sensorMac] de uma leitura do Eco: o código do sensor (deste celular) ou [DEVICE] (veio da nuvem, de outro).
         * Essa glicemia ainda não foi comparada com ponta de dedo e não pode chegar a nada que decida insulina.
         */
        fun isEcoSensor(sensorMac: String?): Boolean =
            sensorMac != null && (sensorMac == DEVICE || EcoSensorCode.sensitivity(sensorMac) != null)

        /** Leitura guardada que veio do GluSync: ele não diz o sensor, só marca a do Eco de outro celular ([DEVICE]). */
        fun cameFromCloud(sensorMac: String?): Boolean = sensorMac == null || sensorMac == DEVICE

        private const val APP_FACTOR = 1.035f
        /**
         * Sinal abaixo de 1,0: transmissor fora do sensor (o SibionicsKit viu 0,1 com ele solto). Virar glicemia seria
         * inventar uma hipoglicemia grave; quem pula esses minutos é o [EcoGlucoseTracker].
         */
        const val DETACHED_BELOW = 10
    }
}
