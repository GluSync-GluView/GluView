package com.gluview.app.util

import android.graphics.Paint

/** Medidas de texto usadas pelos PDFs do app, para nenhum texto invadir outro nem sair da folha. */
internal object PdfText {

    /**
     * Quebra [text] em linhas que cabem em [maxWidth], por palavra. Palavra maior que a linha (endereço,
     * nome comprido sem espaço) é cortada em pedaços. O recuo inicial é mantido na primeira linha e as
     * seguintes ganham mais [hang].
     */
    fun wrap(text: String, paint: Paint, maxWidth: Float, hang: String = ""): List<String> {
        if (paint.measureText(text) <= maxWidth) return listOf(text)
        val indent = text.takeWhile { it == ' ' }
        val out = mutableListOf<String>()
        var line = indent
        var empty = true
        text.trim().split(' ').filter { it.isNotEmpty() }.forEach { original ->
            var word = original
            val candidate = if (empty) line + word else "$line $word"
            if (paint.measureText(candidate) <= maxWidth) { line = candidate; empty = false; return@forEach }
            if (!empty) { out += line; line = indent + hang }
            while (paint.measureText(line + word) > maxWidth && word.length > 1) {
                val fits = (word.length - 1 downTo 1).first { it == 1 || paint.measureText(line + word.take(it)) <= maxWidth }
                out += line + word.take(fits)
                word = word.drop(fits)
                line = indent + hang
            }
            line += word
            empty = false
        }
        if (!empty) out += line
        return out
    }

    /** [text] numa linha só: se não couber em [maxWidth], termina em “…”. */
    fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val n = (text.length - 1 downTo 0).firstOrNull { paint.measureText(text.take(it).trimEnd() + "…") <= maxWidth } ?: 0
        return text.take(n).trimEnd() + "…"
    }

    /**
     * Afasta posições verticais em ordem crescente até ficarem a pelo menos [gap] uma da outra, movendo
     * o grupo inteiro em volta do próprio centro e sem sair de [min]..[max].
     */
    fun spread(ys: List<Float>, gap: Float, min: Float, max: Float): List<Float> {
        class Group(var sum: Float, var n: Int) { val top get() = sum / n - (n - 1) * gap / 2 }
        val groups = mutableListOf<Group>()
        ys.forEach { y ->
            groups += Group(y, 1)
            while (groups.size > 1) {
                val b = groups[groups.size - 1]; val a = groups[groups.size - 2]
                if (b.top - (a.top + (a.n - 1) * gap) >= gap) break
                groups.removeAt(groups.size - 1)
                a.sum += b.sum; a.n += b.n
            }
        }
        val out = groups.flatMap { g -> List(g.n) { g.top + it * gap } }.toMutableList()
        for (i in out.indices.reversed()) out[i] = minOf(out[i], if (i == out.lastIndex) max else out[i + 1] - gap)
        for (i in out.indices) out[i] = maxOf(out[i], if (i == 0) min else out[i - 1] + gap)
        return out
    }
}
