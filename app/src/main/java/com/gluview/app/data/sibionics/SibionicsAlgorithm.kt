package com.gluview.app.data.sibionics

import com.algorithm.v1_1_2.AlgorithmContext
import com.algorithm.v1_1_2.NativeAlgorithmLibraryV1_1_2 as Alg112

/** O estado que um algoritmo de fábrica acumula de minuto em minuto. As duas bibliotecas (China e Brasil) são iguais nisto. */
internal interface AlgorithmState {
    fun stateJson(): String?
    /** O retorno sozinho não serve: a biblioteca responde 1 até para um estado que não entendeu. Ver [restoreState]. */
    fun setStateJson(json: String): Int
    fun release()
}

/** O algoritmo de fábrica visto pelo [SibionicsV112Protocol]: a biblioteca nativa no celular, um dublê nos testes. */
internal interface SibionicsAlgorithm : AlgorithmState {
    /** 1 = código aceito. */
    fun init(code: String): Int
    fun process(index: Int, current: Double, temperature: Double, targetLow: Double, targetHigh: Double): AlgorithmOutput
    fun version(): String?
}

/**
 * Saída de um minuto, igual nas duas bibliotecas. Os avisos valem só com [mmol] > 0: quando a biblioteca recusa o minuto, devolve 0 e deixa os do
 * anterior.
 *
 * O que cada número quer dizer foi medido na própria biblioteca, fora do celular:
 *  - [glucoseWarning]: 1 = glicemia abaixo do alvo, 2 = acima. Não fala da qualidade: a hipoglicemia vem com 1.
 *  - [currentWarning]: 1 = corrente zero, 2 = salto que o corpo não faz ou volta da corrente zero. O valor fica congelado.
 *  - [temperatureWarning]: 1 = abaixo de 20 °C, 2 = acima de 42 °C. É onde a compensação da temperatura para de crescer.
 */
internal data class AlgorithmOutput(
    val mmol: Double,
    val trend: Int = 0,
    val glucoseWarning: Int = 0,
    val currentWarning: Int = 0,
    val temperatureWarning: Int = 0
) {
    val unreliable: Boolean get() = currentWarning != 0

    /** O sensor mede, só que fora da temperatura dele: uma baixa vista assim ainda é uma baixa, mas não serve para dose. */
    val shifted: Boolean get() = temperatureWarning != 0
}

/** Devolve ao algoritmo o estado guardado. False = ele não o aceitou, e segue como recém-iniciado. */
internal fun AlgorithmState.restoreState(json: String): Boolean {
    val fresh = stateJson()
    val rc = setStateJson(json)
    val now = stateJson()
    return rc == 1 && !now.isNullOrBlank() && now != fresh
}

internal class NativeSibionicsAlgorithm : SibionicsAlgorithm {
    private val ctx: AlgorithmContext = Alg112.getAlgorithmContextFromNative()

    // initAlgorithmContext faz strcpy do 连接码 num buffer de 9 bytes (8 chars + null).
    override fun init(code: String): Int = Alg112.initAlgorithmContext(ctx, 0, code)

    // Ordem confirmada (N→rf0.i): index, corrente, temperatura, 0.0, alvoBaixo, alvoAlto.
    override fun process(index: Int, current: Double, temperature: Double, targetLow: Double, targetHigh: Double): AlgorithmOutput {
        val mmol = Alg112.processAlgorithmContext(ctx, index, current, temperature, 0.0, targetLow, targetHigh)
        return AlgorithmOutput(mmol, ctx.ig_trend, ctx.glucoseWarning, ctx.currentWarning, ctx.temperatureWarning)
    }

    override fun stateJson(): String? = Alg112.getJsonAlgorithmContext(ctx)
    override fun setStateJson(json: String): Int = Alg112.setJsonAlgorithmContext(ctx, json)
    override fun version(): String? = Alg112.getAlgorithmVersion()
    override fun release() { Alg112.releaseAlgorithmContext(ctx) }
}
