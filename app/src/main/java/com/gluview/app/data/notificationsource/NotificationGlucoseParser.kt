package com.gluview.app.data.notificationsource

import com.gluview.app.domain.model.SensorRangeMark
import kotlin.math.roundToInt

/**
 * O que saiu de uma notificação: glicemia em mg/dL (sempre convertida), seta se o app mostrou uma,
 * e IOB/COB quando o app traz (CamAPS, Omnipod, MiniMed) — só informativos, nunca usados para dose.
 */
data class ParsedReading(
    val mgDl: Double,
    /** Seta no formato do GluView ("↑↑", "↑", "↗", "→", "↘", "↓", "↓↓"); null = o app não mostrou. */
    val trend: String?,
    val iobUnits: Double? = null,
    val cobGrams: Double? = null,
    /** O texto de onde o número saiu (para o log de diagnóstico). */
    val sourceText: String = "",
    /** O app mostrou "LO"/"HI" (ou o equivalente): [mgDl] é só o valor de apoio. */
    val mark: SensorRangeMark? = null
)

/**
 * Plano 27, A2 — lê a glicemia do texto de uma notificação. Puro (sem Android), testável na JVM.
 *
 * Ordem dos textos (Strimma): TextViews do `contentView` → título → texto → ticker (o Eversense põe
 * o valor só no ticker). Quem chama monta a lista nessa ordem.
 *
 * Duas passadas, da mais segura para a mais solta:
 *  1. **Texto que é só o número** (Strimma `tryParseGlucose`, xDrip+ `filterString`): limpa espaços
 *     invisíveis, setas, ≤ ≥ < > e a unidade; sobra só o número → aceita.
 *  2. **Número dentro de uma frase** (GDH): com unidade escrita ("… 112 mg/dL"), o número colado à
 *     unidade; sem unidade, só se houver UM número que seja glicemia válida na frase toda.
 *
 * Regras de unidade: inteiro = mg/dL; decimal com 1 casa e parte inteira de até 2 dígitos = mmol/L
 * (×18,0182). A unidade escrita no texto manda; o nome do pacote (`.mmol`/`.mgdl`) só serve para
 * RECUSAR o que não combina (app em mg/dL mostrando decimal; app em mmol/L mostrando inteiro solto
 * — quase sempre minutos, dias ou bateria, não glicemia).
 *
 * Nunca é glicemia: número com sinal (+5, −0,3: é a variação), decimal com 3 dígitos antes da
 * vírgula, texto de IOB/COB, e qualquer coisa fora de 39–500 mg/dL.
 *
 * **"LO" e "HI"** ([rangeMarkOf]): só quando nenhum texto trouxe um número. É a leitura mais importante
 * de não perder: o sensor está dizendo que a glicemia caiu abaixo do que ele mede.
 */
object NotificationGlucoseParser {

    const val MGDL_PER_MMOL = 18.0182
    const val MIN_MGDL = 39.0
    const val MAX_MGDL = 500.0

    fun parse(candidates: List<String?>, unitHint: GlucoseTextUnit? = null): ParsedReading? {
        val texts = candidates.filterNotNull().map { it.trim() }.filter { it.isNotEmpty() }
        if (texts.isEmpty()) return null
        var found: Pair<Double, String>? = null
        for (t in texts) {
            val v = parseWhole(t, unitHint) ?: continue
            found = v to t; break
        }
        if (found == null) {
            for (t in texts) {
                val v = parseInSentence(t, unitHint) ?: continue
                found = v to t; break
            }
        }
        // "<40" é o piso do sensor, não uma medida de 40.
        val hit = found
        val marked = if (hit != null) null else texts.firstNotNullOfOrNull { t -> rangeMarkOf(t)?.let { it to t } }
        val mark = hit?.let { boundMark(it.second, it.first) } ?: marked?.first
        val (mgdl, src) = hit ?: marked?.let { it.first.storedMgDl.toDouble() to it.second } ?: return null
        val trend = trendOf(src) ?: texts.firstNotNullOfOrNull { trendOf(it) }
        return ParsedReading(
            mgDl = mark?.storedMgDl?.toDouble() ?: mgdl,
            mark = mark,
            trend = trend,
            iobUnits = texts.firstNotNullOfOrNull { iobOf(it) },
            cobGrams = texts.firstNotNullOfOrNull { cobOf(it) },
            sourceText = src
        )
    }

    // ── "LO" / "HI" ─────────────────────────────────────────────────────────────

    /** Como os apps escrevem no lugar do número (Libre "LO"/"HI"; Dexcom "LOW"/"HIGH" e as traduções). */
    private val LO_WORDS = setOf("LO", "LOW", "BAIXO", "BAJO")
    private val HI_WORDS = setOf("HI", "HIGH", "ALTO")

    /**
     * O texto inteiro é "LO"/"HI" em maiúsculas (é assim que os apps escrevem o valor; "Low" ou "Baixo"
     * no meio de um aviso não conta), ou um número com unidade fora da faixa ("35 mg/dL", "1,9 mmol/L").
     * Sem unidade, 35 pode ser minuto, dia ou bateria: continua ignorado.
     */
    internal fun rangeMarkOf(text: String): SensorRangeMark? {
        val s = clean(text)
        val unit = UNIT_SUFFIX.find(s)
        val body = if (unit != null) s.substring(0, unit.range.first).trim() else s
        if (body in LO_WORDS) return SensorRangeMark.LO
        if (body in HI_WORDS) return SensorRangeMark.HI
        if (unit == null) return null
        val number = body.replace(',', '.').takeIf { NUMBER.matches(it) }?.toDouble() ?: return null
        val mgdl = if (unit.groupValues[1].lowercase().startsWith("mg")) number.takeIf { '.' !in body && ',' !in body } ?: return null
                   else number * MGDL_PER_MMOL
        return SensorRangeMark.outside(mgdl.roundToInt(), MIN_MGDL.toInt()..MAX_MGDL.toInt())
            // Perto de zero o texto costuma ser a variação ("15 mg/dL"), não a glicemia.
            ?.takeIf { it == SensorRangeMark.HI || mgdl >= MIN_LO_MGDL }
    }

    private val NUMBER = Regex("""^\d{1,3}(\.\d)?$""")
    private const val MIN_LO_MGDL = 20.0

    /** "<40", "≤2,2": o app está mostrando o limite do sensor. Só vale colado ao número e no limite. */
    private fun boundMark(text: String, mgdl: Double): SensorRangeMark? {
        val sign = Regex("""([<≤>≥])\s*\d""").find(text)?.groupValues?.get(1) ?: return null
        return when {
            sign in "<≤" && mgdl <= 40.0 -> SensorRangeMark.LO
            sign in ">≥" && mgdl >= 400.0 -> SensorRangeMark.HI
            else -> null
        }
    }

    // ── Passada 1: o texto é só o número ────────────────────────────────────────

    private val UNIT_SUFFIX = Regex("""(?i)\s*(mg\s*/\s*dl|mmol\s*/\s*l|mmol)\s*$""")
    private val WHOLE_INT = Regex("""^(\d{1,3})$""")
    private val WHOLE_DEC = Regex("""^(\d{1,2})[.,](\d)$""")

    internal fun parseWhole(text: String, unitHint: GlucoseTextUnit? = null): Double? {
        var s = clean(text)
        var explicit: GlucoseTextUnit? = null
        UNIT_SUFFIX.find(s)?.let { m ->
            explicit = if (m.groupValues[1].lowercase().startsWith("mg")) GlucoseTextUnit.MGDL else GlucoseTextUnit.MMOL
            s = s.substring(0, m.range.first).trim()
        }
        return classify(s, explicit, unitHint)
    }

    /** [number] já sem unidade: "112", "6,2". Devolve mg/dL válido ou null. */
    private fun classify(number: String, explicit: GlucoseTextUnit?, unitHint: GlucoseTextUnit?): Double? {
        WHOLE_INT.matchEntire(number)?.let { m ->
            val v = m.groupValues[1].toDouble()
            return when {
                explicit == GlucoseTextUnit.MMOL -> inRange(v * MGDL_PER_MMOL)
                explicit == null && unitHint == GlucoseTextUnit.MMOL -> null
                else -> inRange(v)
            }
        }
        WHOLE_DEC.matchEntire(number)?.let { m ->
            if (explicit == GlucoseTextUnit.MGDL) return null
            if (explicit == null && unitHint == GlucoseTextUnit.MGDL) return null
            val v = "${m.groupValues[1]}.${m.groupValues[2]}".toDouble()
            return inRange(v * MGDL_PER_MMOL)
        }
        return null
    }

    private fun inRange(mgdl: Double): Double? {
        val r = mgdl.roundToInt().toDouble()
        return r.takeIf { it in MIN_MGDL..MAX_MGDL }
    }

    // ── Passada 2: número dentro de uma frase ───────────────────────────────────

    private val WITH_UNIT = Regex("""(?i)(?:^|(?<=[\s:(]))(\d{1,3}(?:[.,]\d)?)\s*(mg\s*/\s*dl|mmol(?:\s*/\s*l)?)""")
    /** Token numérico isolado (regex do GDH, `defaultGlucoseRegex`, aceitando vírgula). */
    private val TOKEN = Regex("""(?:^|\s)(\d+(?:[.,]\d+)?)(?=\s|\p{S}|$)""")

    internal fun parseInSentence(text: String, unitHint: GlucoseTextUnit? = null): Double? {
        val s = clean(text)
        WITH_UNIT.find(s)?.let { m ->
            val unit = if (m.groupValues[2].lowercase().startsWith("mg")) GlucoseTextUnit.MGDL else GlucoseTextUnit.MMOL
            return classify(m.groupValues[1], unit, unitHint)
        }
        // Sem unidade escrita, frase com IOB/COB não é lida (o "1,2 U" ou "30 g" viraria glicemia).
        if (looksLikeIobOrCob(s)) return null
        val valid = TOKEN.findAll(s).mapNotNull { classify(it.groupValues[1], null, unitHint) }.toList()
        return valid.singleOrNull()
    }

    // ── Limpeza ────────────────────────────────────────────────────────────────

    /**
     * Espaços especiais viram espaço; marcas invisíveis somem (word joiner, bidi, zero-width);
     * setas (U+2190–21FF, 2700–27BF, 2900–297F, 2B00–2BFF, como xDrip+/Strimma) e ≤ ≥ < > saem;
     * o prefixo chinês "当前血糖:" do xDrip+ sai. O sinal + − − ± fica: número com sinal é variação.
     */
    internal fun clean(text: String): String {
        val sb = StringBuilder(text.length)
        for (c in text) {
            when {
                c == '\u00A0' || c == '\u202F' || c == '\u2007' -> sb.append(' ')
                c == '\u2060' || c == '\u200B' || c == '\u200E' || c == '\u200F' || c == '\uFEFF' -> {}
                c in '←'..'⇿' || c in '✀'..'➿' || c in '⤀'..'⥿' || c in '⬀'..'⯿' -> sb.append(' ')
                c == '≤' || c == '≥' || c == '<' || c == '>' -> {}
                else -> sb.append(c)
            }
        }
        return sb.toString().replace("当前血糖:", "").replace('\\', '/').replace(Regex("""\s+"""), " ").trim()
    }

    // ── Seta ──────────────────────────────────────────────────────────────────

    /** Primeira seta do texto, no formato do GluView. Duplas antes das simples. */
    internal fun trendOf(text: String): String? {
        val doubleUp = listOf("⇈", "↑↑", "⬆⬆")
        val doubleDown = listOf("⇊", "↓↓", "⬇⬇")
        if (doubleUp.any { text.contains(it) }) return "↑↑"
        if (doubleDown.any { text.contains(it) }) return "↓↓"
        for (c in text) {
            when (c) {
                '↑', '⬆' -> return "↑"
                '↗', '➚', '⬈', '⇗' -> return "↗"
                '→', '➔', '➡', '⇒', '⟶' -> return "→"
                '↘', '➘', '⬊', '⇘' -> return "↘"
                '↓', '⬇' -> return "↓"
            }
        }
        return null
    }

    // ── IOB / COB (informativos) ────────────────────────────────────────────────

    private val IOB_LABELED = Regex("""(?i)\bIOB\b:?\s*([\d]+(?:[.,]\d+)?)\s*(?:U|IE|E)?\b""")
    /** MiniMed: "1,234 U" num TextView próprio (regex do xDrip+, subconjunto latino). */
    private val IOB_UNIT_ONLY = Regex("""^(\d+[.,]\d+)\s?(U|IE|J|E)$""")
    private val COB_LABELED = Regex("""(?i)\bCOB\b:?\s*(\d+(?:[.,]\d+)?)\s*g?\b""")
    private val COB_GRAMS = Regex("""(?:^|\s)(\d+(?:[.,]\d+)?)\s?g\b""")
    private val UNITS_TOKEN = Regex("""(?:^|\s)\d+(?:[.,]\d+)?\s?(?:U|IE)\b""")

    internal fun looksLikeIobOrCob(text: String): Boolean =
        IOB_LABELED.containsMatchIn(text) || COB_LABELED.containsMatchIn(text) ||
            IOB_UNIT_ONLY.matches(text.trim()) || COB_GRAMS.containsMatchIn(text) || UNITS_TOKEN.containsMatchIn(text)

    internal fun iobOf(text: String): Double? =
        (IOB_LABELED.find(text)?.groupValues?.get(1) ?: IOB_UNIT_ONLY.matchEntire(text.trim())?.groupValues?.get(1))
            ?.replace(',', '.')?.toDoubleOrNull()

    internal fun cobOf(text: String): Double? =
        (COB_LABELED.find(text)?.groupValues?.get(1) ?: COB_GRAMS.find(text)?.groupValues?.get(1))
            ?.replace(',', '.')?.toDoubleOrNull()
}
