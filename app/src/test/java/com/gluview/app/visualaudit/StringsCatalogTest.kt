package com.gluview.app.visualaudit

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Portão dos catálogos de texto (auditoria 28, fase A2). Diferente do [StringsAuditTest], que mede
 * texto solto no código com linha de base, aqui a régua é ZERO: todo defeito novo falha o build.
 *
 * Confere, em TODOS os `strings*.xml` do app (main e demo) e do relógio, para cada idioma que
 * existir (`values-en`, `values-es`…) contra o padrão (`values/`, português):
 *  1. mesma lista de chaves traduzíveis (nada faltando, nada sobrando);
 *  2. mesmos marcadores (`%1$s`, `%2$d`, `%1$.1f`…) em cada texto, e mais de um marcador só numerado;
 *  3. `%` solto só em texto marcado `formatted="false"` (senão quebra se alguém passar argumento);
 *  4. `string-array` com o mesmo número de itens (menos as listas de sinônimos, que são por idioma);
 *  5. higiene: espaço nas pontas ou duplo, "..." em vez de "…", espaço antes de pontuação;
 *  6. idioma misturado: letra que só existe em outro idioma (ç/ã/õ no en e no es, ñ/¿/¡ no pt e no en),
 *     palavra que só existe em português no es ("você", "não", "com", "glicose"…) e palavra inglesa
 *     comum no pt e no es ("the", "your", "with"…; fora das palavras-chave de busca, que misturam
 *     idiomas de propósito);
 *  7. inglês idêntico ao português só nas chaves da lista `strings-identical-allowlist.txt`
 *     (nomes próprios, unidades, siglas). No espanhol, texto igual ao português é normal
 *     ("Sensor", "Insulina", "Cancelar"), e o que pega texto esquecido em português é a regra 6.
 * Relatório: app/build/visual-audit/strings-catalog-report.md.
 */
class StringsCatalogTest {

    private val appDir = File(".").absoluteFile
    private val rootDir = appDir.parentFile
    private val resDirs = listOf(
        File(appDir, "src/main/res"), File(appDir, "src/demo/res"), File(rootDir, "wear/src/main/res")
    ).filter { it.isDirectory }
    private val reportFile = File(appDir, "build/visual-audit/strings-catalog-report.md")
    private val allowIdentical: Set<String> =
        File(appDir, "src/test/resources/visualaudit/strings-identical-allowlist.txt").takeIf { it.isFile }
            ?.readLines()?.map { it.substringBefore('#').trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    private sealed class Entry(val name: String, val formattedFalse: Boolean) {
        class Str(name: String, ff: Boolean, val text: String) : Entry(name, ff)
        class Plural(name: String, ff: Boolean, val items: Map<String, String>) : Entry(name, ff)
        class Arr(name: String, ff: Boolean, val items: List<String>) : Entry(name, ff)
        fun texts(): List<String> = when (this) {
            is Str -> listOf(text); is Plural -> items.values.toList(); is Arr -> items
        }
    }

    private fun parse(file: File): Map<String, Entry> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val out = linkedMapOf<String, Entry>()
        val nodes = doc.documentElement.childNodes
        for (i in 0 until nodes.length) {
            val e = nodes.item(i) as? Element ?: continue
            if (e.getAttribute("translatable") == "false") continue
            val name = e.getAttribute("name")
            val ff = e.getAttribute("formatted") == "false"
            val children = (0 until e.childNodes.length).mapNotNull { e.childNodes.item(it) as? Element }
                .filter { it.tagName == "item" }
            out[name] = when (e.tagName) {
                "string" -> Entry.Str(name, ff, e.textContent)
                "plurals" -> Entry.Plural(name, ff, children.associate { it.getAttribute("quantity") to it.textContent })
                "string-array" -> Entry.Arr(name, ff, children.map { it.textContent })
                else -> continue
            }
        }
        return out
    }

    // Só as conversões que o app usa de fato (%s, %d, %f, %x, %c, com posição, largura e precisão).
    // Sem o flag de espaço: "70% do tempo" NÃO é marcador, é % solto (e precisa de formatted="false").
    private val conversion = Regex("""%(\d+\$)?[-#+0,(]*\d*(\.\d+)?[sdfxXc]""")

    private fun specs(text: String): List<String> =
        conversion.findAll(text.replace("%%", "")).map { it.value }.sorted().toList()

    private fun strayPercent(text: String): Boolean = '%' in conversion.replace(text.replace("%%", ""), "")

    @Test fun catalogsAreConsistent() {
        val problems = mutableListOf<String>()
        var checked = 0
        for (res in resDirs) {
            val base = File(res, "values")
            val langs = res.listFiles { f -> f.isDirectory && Regex("""values-[a-z]{2}(-r[A-Z]{2})?""").matches(f.name) }
                ?.sortedBy { it.name }.orEmpty()
            val module = res.relativeTo(rootDir).invariantSeparatorsPath
            base.listFiles { f -> f.name.startsWith("strings") && f.extension == "xml" }?.sortedBy { it.name }?.forEach { defFile ->
                val def = parse(defFile)
                checked += def.size
                // Regras de um idioma só (vale para o padrão também).
                fun singleChecks(lang: String, entries: Map<String, Entry>) {
                    entries.values.forEach { e ->
                        val where = "$module/${if (lang == "pt") "values" else "values-$lang"}/${defFile.name} · ${e.name}"
                        e.texts().forEach { t -> checkText(lang, where, e, t, problems) }
                    }
                }
                singleChecks("pt", def)
                for (langDir in langs) {
                    val lang = langDir.name.removePrefix("values-")
                    val trFile = File(langDir, defFile.name)
                    val where0 = "$module/${langDir.name}/${defFile.name}"
                    if (!trFile.isFile) { problems += "$where0: arquivo faltando (${def.size} textos sem tradução)"; continue }
                    val tr = parse(trFile)
                    (def.keys - tr.keys).forEach { problems += "$where0 · $it: sem tradução" }
                    (tr.keys - def.keys).forEach { problems += "$where0 · $it: chave que não existe no padrão" }
                    singleChecks(lang, tr)
                    for ((k, d) in def) {
                        val t = tr[k] ?: continue
                        val where = "$where0 · $k"
                        when {
                            d is Entry.Str && t is Entry.Str -> {
                                if (d.formattedFalse != t.formattedFalse) problems += "$where: formatted=\"false\" só num dos idiomas"
                                else if (!d.formattedFalse && specs(d.text) != specs(t.text)) problems += "$where: marcadores ${specs(d.text)} ≠ ${specs(t.text)}"
                                if (lang == "en" && d.text == t.text && k !in allowIdentical &&
                                    Regex("[A-Za-zÀ-ú]{3,}").containsMatchIn(d.text))
                                    problems += "$where: idêntico ao português (\"${d.text.take(50)}\")"
                            }
                            d is Entry.Plural && t is Entry.Plural -> {
                                val ds = d.items.values.flatMap { specs(it) }.toSet()
                                val ts = t.items.values.flatMap { specs(it) }.toSet()
                                if (ds != ts) problems += "$where: marcadores ${ds.sorted()} ≠ ${ts.sorted()}"
                                if ("other" !in t.items) problems += "$where: plurals sem \"other\""
                            }
                            d is Entry.Arr && t is Entry.Arr -> {
                                if (d.items.size != t.items.size && !k.contains("synonyms"))
                                    problems += "$where: ${d.items.size} itens no padrão, ${t.items.size} aqui"
                            }
                            else -> problems += "$where: tipo diferente do padrão"
                        }
                    }
                }
            }
        }

        reportFile.parentFile.mkdirs()
        reportFile.writeText(buildString {
            appendLine("# Catálogos de texto")
            appendLine()
            appendLine("- Textos no padrão (pt) conferidos: $checked")
            appendLine("- Problemas: ${problems.size}")
            appendLine()
            problems.forEach { appendLine("- $it") }
        })
        assertTrue(
            "Catálogos de texto com ${problems.size} problema(s) (ver ${reportFile.path}):\n" +
                problems.take(60).joinToString("\n"),
            problems.isEmpty()
        )
    }

    private fun checkText(lang: String, where: String, e: Entry, t: String, problems: MutableList<String>) {
        if (!e.formattedFalse) {
            val conv = conversion.findAll(t.replace("%%", "")).toList()
            if (strayPercent(t)) problems += "$where: % solto sem formatted=\"false\""
            if (conv.size > 1 && conv.any { it.groupValues[1].isEmpty() }) problems += "$where: vários marcadores sem número (use %1\$s, %2\$s)"
        }
        // Higiene (o texto cru do XML: \n e \' ainda escapados).
        val shown = t.replace("\\n", "\n").replace("\\'", "'").replace("\\\"", "\"")
        // Pedaços feitos para colar em outro texto (_padded, _suffix, _prefix, _sep) podem ter espaço na ponta.
        val glue = Regex("""_(padded|suffix|prefix|sep|separator)$""").containsMatchIn(e.name)
        if (!glue && shown != shown.trim() && shown.trim().isNotEmpty()) problems += "$where: espaço ou quebra de linha na ponta"
        if (Regex("[^\\s] {2,}[^\\s]").containsMatchIn(shown)) problems += "$where: espaço duplo"
        if ("..." in shown) problems += "$where: \"...\" em vez de \"…\""
        if (Regex(""" [,.;:!?](\s|$)""").containsMatchIn(shown) && lang != "fr") problems += "$where: espaço antes de pontuação"
        val foreign = when (lang) {
            "en" -> Regex("[ãõçâêôàÃÕÇÂÊÔÀñ¿¡]")
            "es" -> Regex("[ãõçâêôàÃÕÇÂÊÔÀ]")
            "pt" -> Regex("[ñ¿¡]")
            else -> null
        }
        val languageName = e.name.startsWith("settings_language_") || e.name.startsWith("language_name_")
        if (foreign != null && foreign.containsMatchIn(shown) && !languageName)
            problems += "$where: letra de outro idioma (\"${shown.take(50)}\")"
        if (e.name.startsWith("search_kw_") || languageName || e.name in quotesOtherAppUi) return
        val lower = shown.lowercase()
        if (lang == "es") ptOnlyWord.find(lower)?.let { problems += "$where: palavra em português \"${it.value}\" (\"${shown.take(50)}\")" }
        if (lang != "en") englishWord.find(lower)?.let { problems += "$where: palavra em inglês \"${it.value}\" (\"${shown.take(50)}\")" }
    }

    // Textos que citam, em inglês, o nome de um botão de outro app ou site (IFTTT, xDrip+).
    private val quotesOtherAppUi = setOf("alertsettings_ifttt_help_body", "setup_broadcast_xdrip_body")

    // Palavras que não existem em espanhol (as com ç/ã/õ já caem na regra das letras). O ponto antes
    // fica de fora para não pegar domínio ("ifttt.com").
    private val ptOnlyWord = Regex(
        """(?<![\p{L}.])(você|vocês|também|então|já|até|só|é|são|estão|isso|isto|aqui|agora|depois|ainda|mais|muito|muita|""" +
            """pelo|pela|pelos|pelas|com|uma|um|umas|uns|seu|sua|seus|suas|ao|aos|às|do|ou|em|na|nas|glicose|glicemia|""" +
            """telefone|leitura|leituras|celular|celulares|senha|pra)(?![\p{L}])""")

    // Inglês comum que não existe em português nem em espanhol.
    private val englishWord = Regex(
        """(?<![\p{L}])(the|and|with|your|you|this|that|from|will|please|tap|settings|reading|readings|phone|watch face|""" +
            """not|only|when|then|here|there|which|should|could|would|than)(?![\p{L}])""")
}
