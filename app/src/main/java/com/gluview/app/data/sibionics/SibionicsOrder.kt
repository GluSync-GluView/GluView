package com.gluview.app.data.sibionics

/**
 * A regra de ouro do estado do algoritmo: cada minuto entra uma vez só, em ordem crescente e sem pular. Vale para as
 * duas bibliotecas (China e Brasil).
 */
internal object SibionicsOrder {
    enum class Step { SKIP, PROCESS, GAP }

    /** [lastIndex] = último minuto que o algoritmo já viu; negativo = nenhum, e aí vale o primeiro que chegar. */
    fun stepFor(index: Int, lastIndex: Int): Step = when {
        lastIndex < 0 -> Step.PROCESS
        index <= lastIndex -> Step.SKIP
        index == lastIndex + 1 -> Step.PROCESS
        else -> Step.GAP
    }
}
