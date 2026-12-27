package com.gluview.therapy

/**
 * Por que a glicemia atual não pode entrar em conta de insulina. Quem decide é uma função só, no app
 * (`DoseRule`), usada pela calculadora e pelo envio ao AndroidAPS; os alarmes não passam por ela.
 */
enum class GlucoseBlock {
    FUTURE, OLD,
    /** "LO"/"HI": o sensor não mediu um número. */
    OUT_OF_RANGE,
    SENSOR_WARMUP,
    /** O cálculo da glicemia deste sensor ainda está em teste no GluView. */
    SENSOR_UNPROVEN,
    /** Veio de outro app, e a pessoa ainda não confirmou qual. */
    SOURCE_UNCONFIRMED,
    CALIBRATION_PENDING,
    DISPLAY_ONLY,
    /** O algoritmo do sensor avisou que o valor não é confiável. */
    SENSOR_WARNING
}
