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
    /** Modo seguidor: de quem é esta glicemia. Null = a do próprio usuário deste celular. */
    val patientId: String? = null,
    val patientName: String? = null
)
