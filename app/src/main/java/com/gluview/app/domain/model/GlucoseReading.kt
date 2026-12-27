package com.gluview.app.domain.model

data class GlucoseReading(
    val sgvMgDl: Double,
    val direction: String,
    val arrow: String,
    val timestamp: String,
    val zone: GlucoseZone,
    val delta: Int,
    val isStale: Boolean,
    val minutesAgo: Int = 0,
    /** Epoch ms do instante da MEDIÇÃO. Base do "há X min" dinâmico (home + widgets). 0 = n/d. */
    val epochMs: Long = 0L,
    /** Sibionics chinês: false = provisória (só repete o valor anterior; ver
     *  SibionicsProtocol.Reading.confirmed). Null = fonte sem esse conceito. */
    val confirmed: Boolean? = null,
    /** "LO"/"HI": o sensor não mediu um número (ver [SensorRangeMark]). Null = leitura comum. */
    val rangeMark: SensorRangeMark? = null,
    /** Cálculo ainda em teste (GS1 Eco): não pode chegar a nada que decida insulina, mesmo depois de trocar de sensor. */
    val unproven: Boolean = false,
    /** Modo seguidor: de quem é esta glicemia. Null = a do próprio usuário deste celular. */
    val patientId: String? = null,
    /** O valor do sensor sem a calibração por ponta de dedo; null = [sgvMgDl] não foi calibrado. */
    val uncalibratedMgDl: Double? = null,
    val patientName: String? = null,
    /** O que se pode fazer com ela (ver [ReadingQuality]): nem toda leitura que aparece na tela vale para dose. */
    val quality: ReadingQuality = ReadingQuality.NORMAL
) {
    /** O valor do sensor, quando é só ele que põe a leitura na faixa de baixa (o calibrado diz que não é, ou que é menos). */
    fun sensorValueBehindLow(limits: GlucoseThresholds): Double? = uncalibratedMgDl?.takeIf {
        (zone == GlucoseZone.LOW || zone == GlucoseZone.URGENT_LOW) && limits.classify(sgvMgDl, arrow) != zone && it < sgvMgDl
    }
}
