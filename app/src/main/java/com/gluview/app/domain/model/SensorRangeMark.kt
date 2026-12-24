package com.gluview.app.domain.model

/**
 * O sensor não mediu um número: só disse que a glicemia está abaixo ("LO") ou acima ("HI") do que ele
 * alcança. A leitura guarda um valor de apoio (39 e 401, a convenção dos sensores) para a zona, os
 * alertas e o gráfico, mas quem mostra o valor escreve "LO"/"HI": 39 seria um número que ninguém mediu.
 *
 * Um sensor que mede 39 de verdade não tem marca e continua mostrando 39.
 */
enum class SensorRangeMark(val label: String, val code: Int, val storedMgDl: Int) {
    LO("LO", -1, 39),
    HI("HI", 1, 401);

    companion object {
        /** Do código guardado no banco (null = o sensor mediu um número). */
        fun of(code: Int?): SensorRangeMark? = entries.firstOrNull { it.code == code }

        /** Até 12 os sensores e o xDrip+ usam o número como código de erro, não como glicemia. */
        const val FIRST_GLUCOSE_MGDL = 13
        private const val MAX_GLUCOSE_MGDL = 600

        /**
         * Valor fora da faixa [measurable] do sensor: LO embaixo, HI em cima. Null quando está dentro da faixa
         * ou quando não é glicemia (código de erro, lixo).
         */
        fun outside(mgdl: Int, measurable: IntRange): SensorRangeMark? = when {
            mgdl in FIRST_GLUCOSE_MGDL until measurable.first -> LO
            mgdl > measurable.last && mgdl <= maxOf(MAX_GLUCOSE_MGDL, measurable.last) -> HI
            else -> null
        }
    }
}
