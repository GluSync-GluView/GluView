package com.gluview.app.domain.model

/**
 * O que se pode fazer com uma leitura gravada. Toda leitura entra no gráfico e no histórico; a qualidade diz se ela
 * pode ser a glicemia de agora e se vale para dose. [code] vai para o banco: não mudar os números.
 */
enum class ReadingQuality(val code: Int, val canBeCurrent: Boolean, val validForDose: Boolean) {
    NORMAL(0, canBeCurrent = true, validForDose = true),
    /** Primeiros minutos do sensor, com o algoritmo ainda assentando. */
    UNSETTLED(1, canBeCurrent = false, validForDose = false),
    /** O algoritmo do sensor avisou que o valor não é confiável. */
    ALGORITHM_WARNING(2, canBeCurrent = false, validForDose = false),
    /** O próprio sensor ou app de origem diz que é só para mostrar. */
    DISPLAY_ONLY(3, canBeCurrent = true, validForDose = false),
    /** O sensor pede calibração e ela ainda não foi feita. */
    CALIBRATION_PENDING(4, canBeCurrent = true, validForDose = false),
    /** Veio de outro app, sem a pessoa ter confirmado de qual (broadcast do xDrip+, que qualquer app pode mandar). */
    UNCONFIRMED_SOURCE(5, canBeCurrent = true, validForDose = false);

    companion object {
        /** Código desconhecido (banco de uma versão mais nova): nem atual nem dose. */
        fun of(code: Int): ReadingQuality = entries.firstOrNull { it.code == code } ?: ALGORITHM_WARNING
    }
}
