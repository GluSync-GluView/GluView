package com.gluview.app.data.sibionics

import com.algorithm.v1_1_0.AlgorithmContext
import com.algorithm.v1_1_0.CGMReplyPacketContext
import com.algorithm.v1_1_0.NativeAlgorithmLibraryV1_1_0 as Alg
import com.gluview.app.util.AppLogger

/**
 * Decodificador de pacotes do sensor Sibionics protocolo v1.1.0 (Nacional).
 *
 * Reusa as bibliotecas proprietárias da Sibionics (libnative-*.so byte-idênticas ao app oficial).
 * Pipeline: pacote BLE cru → spiltReplyData → processEncryptAlgorithmConvert → ig_data (mmol/L)
 *
 * Regra de ouro: **sem teto de vida**. Decodifica qualquer `index` — GluView nunca corta por idade.
 *
 * ⚠️ Requer as .so em jniLibs e device real (TODO SB01). Sem elas, `create()` retorna null.
 */
class SibionicsDecoder internal constructor(
    private val library: V110Library,
    private val logger: AppLogger?,
    startIndex: Int = -1
) {
    /** A biblioteca v1.1.0 no celular, um dublê nos testes. */
    internal interface V110Library : AlgorithmState {
        /** Fatia o pacote em registros, ainda cifrados. Devolve quantos, ou erro (<= 0). */
        fun split(raw: ByteArray, out: ArrayList<CGMReplyPacketContext>): Int
        /** 1 = o minuto entrou no algoritmo. Com outro retorno a saída é a do minuto anterior e não vale. */
        fun process(index: Int, packet: CGMReplyPacketContext): Pair<Int, AlgorithmOutput>
    }

    private class NativeV110(private val ctx: AlgorithmContext) : V110Library {
        // TODO(SB01): confirmar os ints `type`/`flag` no device (provável 0).
        override fun split(raw: ByteArray, out: ArrayList<CGMReplyPacketContext>): Int =
            Alg.spiltReplyData(ctx, 0, raw, raw.size, out, 0)

        // Alvos 3.9–10.0 mmol/L são do app oficial.
        override fun process(index: Int, packet: CGMReplyPacketContext): Pair<Int, AlgorithmOutput> {
            val rc = Alg.processEncryptAlgorithmConvert(ctx, index, packet, TARGET_LOW, TARGET_HIGH)
            return rc to AlgorithmOutput(ctx.ig_data, ctx.ig_trend, ctx.glucoseWarning, ctx.currentWarning, ctx.temperatureWarning)
        }

        override fun stateJson(): String? = Alg.getJsonAlgorithmContext(ctx)
        override fun setStateJson(json: String): Int = Alg.setJsonAlgorithmContext(ctx, json)
        override fun release() { Alg.releaseAlgorithmContext(ctx) }
    }

    /** Último minuto que o algoritmo viu. -1 = nenhum. */
    @Volatile var lastIndex: Int = startIndex
        private set

    /** Uma leitura calibrada. `index` = minutos desde o início do sensor. */
    data class Reading(
        val index: Int,
        val mgdl: Int,
        val mmol: Double,
        val trend: Int,
        /** O algoritmo avisou que o valor não é confiável: só para o gráfico. */
        val unreliable: Boolean = false,
        /** Medido fora da temperatura do sensor: vale para o alarme, não para dose. */
        val shifted: Boolean = false
    ) {
        fun sensorStartMs(nowMs: Long = System.currentTimeMillis()): Long =
            nowMs - index.toLong() * 60_000L
    }

    /**
     * Decodifica um pacote BLE cru recebido na FF31. Retorna 0..N leituras.
     * NUNCA filtra por idade do sensor.
     *
     * Cada minuto entra uma vez no algoritmo, em ordem ([SibionicsOrder]). Este sensor transmite sozinho e não tem
     * comando para pedir um trecho de novo: minuto que faltou é aceito como falta, e a leitura segue.
     */
    fun decode(raw: ByteArray): List<Reading> {
        val result = runCatching {
            val out = ArrayList<CGMReplyPacketContext>()
            val n = library.split(raw, out)
            logger?.usage("SIBIONICS_V110", "spiltReplyData",
                mapOf("n" to n, "pacotes" to out.size, "rawHex" to raw.toHex(20)))

            if (n <= 0 || out.isEmpty()) return emptyList()

            out.sortedBy { it.reply_resule_or_index }.mapNotNull { pkt ->
                val index = pkt.reply_resule_or_index
                val step = SibionicsOrder.stepFor(index, lastIndex)
                if (step == SibionicsOrder.Step.SKIP) {
                    logger?.usage("SIBIONICS_V110", "Minuto repetido — ignorado", mapOf("index" to index, "ultimo" to lastIndex))
                    return@mapNotNull null
                }
                val (rc, value) = library.process(index, pkt)
                if (rc != 1) {
                    logger?.error("SIBIONICS_V110", "Registro recusado pela biblioteca", mapOf("index" to index, "rc" to rc))
                    return@mapNotNull null
                }
                if (step == SibionicsOrder.Step.GAP) logger?.usage("SIBIONICS_V110", "Minutos que o sensor não mandou",
                    mapOf("de" to lastIndex + 1, "ate" to index - 1))
                lastIndex = index
                val mmol = value.mmol
                if (mmol <= 0.0) {
                    logger?.usage("SIBIONICS_V110", "Registro descartado (mmol<=0)",
                        mapOf("index" to index, "rc" to rc, "mmol" to mmol, "avisoCorrente" to value.currentWarning,
                              "avisoTemperatura" to value.temperatureWarning))
                    return@mapNotNull null
                }
                logger?.usage("SIBIONICS_V110", "Leitura decodificada",
                    mapOf(
                        "index" to index,
                        "mmol"  to "%.2f".format(mmol),
                        "mgdl"  to Math.round(mmol * MMOL_TO_MGDL).toInt(),
                        "trend" to value.trend,
                        "rc"    to rc,
                        "avisoGlicemia"    to value.glucoseWarning,
                        "avisoCorrente"    to value.currentWarning,
                        "avisoTemperatura" to value.temperatureWarning
                    ))
                Reading(
                    index = index,
                    mgdl  = Math.round(mmol * MMOL_TO_MGDL).toInt(),
                    mmol  = mmol,
                    trend = value.trend,
                    unreliable = value.unreliable,
                    shifted = value.shifted
                )
            }
        }

        result.exceptionOrNull()?.let { e ->
            logger?.error("SIBIONICS_V110", "Decode falhou",
                mapOf(
                    "error"  to (e.message ?: e::class.simpleName.orEmpty()),
                    "type"   to e::class.simpleName.orEmpty(),
                    "rawHex" to raw.toHex(20)
                ))
        }

        return result.getOrElse { emptyList() }
    }

    fun stateJson(): String? = runCatching { library.stateJson() }.onFailure {
        logger?.error("SIBIONICS_V110", "getJsonAlgorithmContext falhou", mapOf("error" to (it.message ?: it::class.simpleName.orEmpty())))
    }.getOrNull()

    fun release() {
        runCatching { library.release() }
        logger?.usage("SIBIONICS_V110", "Contexto v1.1.0 liberado")
    }

    companion object {
        const val MMOL_TO_MGDL = 18.0182
        const val TARGET_LOW   = 3.9
        const val TARGET_HIGH  = 10.0

        /**
         * [code] = código de conexão de 8 caracteres (não o serial inteiro): é dele que sai a
         * sensibilidade de fábrica. Null se o código não servir — nunca segue com calibração errada.
         *
         * [savedState] e [savedIndex]: estado guardado deste mesmo sensor. Sem ele o algoritmo recomeça frio no meio da
         * vida do sensor e passa horas longe do valor certo.
         */
        fun create(code: String, logger: AppLogger? = null, savedState: String? = null, savedIndex: Int = -1): SibionicsDecoder? {
            if (!SibionicsQrParser.isConnectionCode(code)) {
                logger?.error("SIBIONICS_V110", "Código do sensor precisa ter 8 caracteres", mapOf("codigo" to code))
                return null
            }
            val result = runCatching {
                val library = open(code, logger) ?: return null
                logger?.usage("SIBIONICS_V110", "Contexto v1.1.0 inicializado", mapOf("codigo" to code))
                if (savedState.isNullOrBlank() || savedIndex < 0) return@runCatching SibionicsDecoder(library, logger)
                if (library.restoreState(savedState)) {
                    logger?.usage("SIBIONICS_V110", "Contexto restaurado",
                        mapOf("codigo" to code, "lastIndex" to savedIndex, "ctxLen" to savedState.length))
                    return@runCatching SibionicsDecoder(library, logger, savedIndex)
                }
                logger?.error("SIBIONICS_V110", "Estado guardado recusado pela biblioteca — começando de novo",
                    mapOf("codigo" to code, "lastIndex" to savedIndex, "ctxLen" to savedState.length, "ctxInicio" to savedState.take(200)))
                runCatching { library.release() }
                open(code, logger)?.let { SibionicsDecoder(it, logger) }
            }

            result.exceptionOrNull()?.let { e ->
                logger?.error("SIBIONICS_V110", "Falha ao criar decoder",
                    mapOf("error" to (e.message ?: e::class.simpleName.orEmpty())))
            }

            return result.getOrNull()
        }

        private fun open(code: String, logger: AppLogger?): V110Library? {
            val ctx = Alg.getAlgorithmContextFromNative()
            if (ctx == null) {
                logger?.error("SIBIONICS_V110", "getAlgorithmContextFromNative() retornou null")
                return null
            }
            // TODO(SB01): confirmar modo (0?) no device. Retorno (visto na biblioteca): 1 = aceito, negativo = recusado.
            val rc = Alg.initEncryptAlgorithmContext(ctx, 0, code)
            if (rc == 1) return NativeV110(ctx)
            logger?.error("SIBIONICS_V110", "Código do sensor recusado", mapOf("codigo" to code, "initRc" to rc))
            runCatching { Alg.releaseAlgorithmContext(ctx) }
            return null
        }
    }
}

/** Hex formatado dos primeiros [maxBytes] bytes. File-private — só para diagnóstico BLE. */
private fun ByteArray.toHex(maxBytes: Int = size): String =
    take(maxBytes).joinToString(" ") { "%02X".format(it) } +
    if (size > maxBytes) " …+${size - maxBytes}" else ""
