package com.gluview.app.data.sibionics

/**
 * O que a pessoa leu na embalagem de um GS1 Eco. Ele tem DOIS códigos: o do sensor (14 letras) e o do
 * transmissor (10 letras, igual ao nome que ele anuncia no Bluetooth).
 *
 * Separado do [SibionicsQrParser] de propósito: a leitura da caixa dos outros GS1 não muda.
 */
internal sealed interface EcoBoxCode {
    /** [sensitivity] nula = etiqueta do formato antigo, que não traz a sensibilidade. */
    data class Sensor(val code: String, val sensitivity: Double?) : EcoBoxCode
    data class Transmitter(val name: String) : EcoBoxCode
    data class OtherModel(val model: Model) : EcoBoxCode
    data object Unreadable : EcoBoxCode

    enum class Model { GS1, SIBIONICS_2 }

    companion object {
        // Números de produto (GTIN) vistos em etiquetas publicadas. Um número novo não é recusado: aí decide o
        // formato do código.
        private val GS1_PRODUCTS = setOf("06972831641803", "06972831640165")
        private val SIBIONICS_2_PRODUCTS = setOf("06972831641476", "06972831641475")
        private val ECO_SENSOR_PRODUCTS = setOf("06972831641414", "06972831640226")

        private val TRANSMITTER = Regex("P\\d{5}[A-Z0-9]{4}")
        /** Serial dos GS1: data (AAMMDD), código de conexão de 8 letras e final. */
        private val GS1_SERIAL = Regex("\\d{6}[A-Z0-9]{12}")
        private val SEPARATORS = charArrayOf('\u001C', '\u001D', '\u001E', '\u001F')
        /** Campos GS1 de tamanho fixo que aparecem nestas etiquetas; 10 (lote) e 21 (serial) vão até o separador. */
        private val FIXED_FIELDS = mapOf("01" to 14, "11" to 6, "13" to 6, "15" to 6, "17" to 6)

        fun isTransmitterName(name: String?): Boolean = name != null && TRANSMITTER.matches(name)

        fun parse(raw: String): EcoBoxCode {
            val text = raw.uppercase().replace("^]", "\u001D").filterNot(Char::isWhitespaceOnly)
                .replace(Regex("^][A-Z]\\d"), "")
            // Digitado à mão: só o código, sem os campos da etiqueta.
            bare(text)?.let { return it }
            val fields = fields(text)
            val product = fields["01"]
            val serial = fields["21"] ?: serialGluedToLot(fields["10"]) ?: return Unreadable
            return when {
                product in GS1_PRODUCTS -> OtherModel(Model.GS1)
                product in SIBIONICS_2_PRODUCTS -> OtherModel(Model.SIBIONICS_2)
                product in ECO_SENSOR_PRODUCTS ->
                    if (serial.length < EcoSensorCode.LENGTH) Unreadable else sensor(serial.takeLast(EcoSensorCode.LENGTH))
                GS1_SERIAL.matches(serial) -> OtherModel(Model.GS1)
                else -> bare(serial) ?: Unreadable
            }
        }

        private fun sensor(code: String) = Sensor(code, EcoSensorCode.sensitivity(code))

        /** Código sozinho: só vale o que o próprio formato confirma. */
        private fun bare(text: String): EcoBoxCode? = when {
            TRANSMITTER.matches(text) -> Transmitter(text)
            EcoSensorCode.sensitivity(text) != null -> sensor(text)
            else -> null
        }

        private fun fields(text: String): Map<String, String> {
            val marked = Regex("\\((\\d{2})\\)([^(]*)").findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
            if (marked.isNotEmpty()) return marked
            val out = mutableMapOf<String, String>()
            for (segment in text.split(*SEPARATORS)) {
                var rest = segment
                while (rest.length > 2) {
                    val id = rest.take(2)
                    val size = FIXED_FIELDS[id]
                    if (size == null) {
                        if (id == "10" || id == "21") out[id] = rest.drop(2)
                        break
                    }
                    out[id] = rest.drop(2).take(size)
                    rest = rest.drop(2 + size)
                }
            }
            return out
        }

        /** Há leitores que somem com o separador, e o serial fica colado no lote. */
        private fun serialGluedToLot(lot: String?): String? = lot?.let {
            Regex("(?=21)").findAll(it).map { m -> it.substring(m.range.first + 2) }.firstOrNull { rest -> bare(rest) != null }
        }
    }
}

/** Espaço e quebra de linha; os separadores GS1 também contam como espaço para o Kotlin e precisam ficar. */
private fun Char.isWhitespaceOnly(): Boolean = isWhitespace() && this !in '\u001C'..'\u001F'
