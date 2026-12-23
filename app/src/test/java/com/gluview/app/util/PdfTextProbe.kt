package com.gluview.app.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF

/**
 * Canvas que anota onde cada texto caiu na folha, para provar que nenhum invade outro nem sai da
 * página. Mede com o próprio Paint de quem desenhou, então vale para qualquer valor, idioma e unidade.
 */
internal class PdfTextProbe(private val pageW: Int = 595, private val pageH: Int = 842) :
    Canvas(Bitmap.createBitmap(pageW, pageH, Bitmap.Config.ARGB_8888)) {

    data class Drawn(val text: String, val box: RectF)

    val drawn = mutableListOf<Drawn>()

    override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
        super.drawText(text, x, y, paint)
        if (text.isBlank()) return
        // Altura real das letras (a do Paint inclui folga); largura com o avanço, que é o espaço ocupado.
        val r = Rect().also { paint.getTextBounds(text, 0, text.length, it) }
        drawn += Drawn(text, RectF(x, y + r.top, x + paint.measureText(text), y + r.bottom))
    }

    /** Pares de textos que ocupam o mesmo espaço (tolerância de meio ponto). */
    fun overlaps(): List<String> = drawn.flatMapIndexed { i, a ->
        drawn.drop(i + 1).filter { b ->
            minOf(a.box.right, b.box.right) - maxOf(a.box.left, b.box.left) > 0.5f &&
                minOf(a.box.bottom, b.box.bottom) - maxOf(a.box.top, b.box.top) > 0.5f
        }.map { b -> "“${a.text}” × “${b.text}”" }
    }

    /** Textos que passam da margem (o conteúdo tem de ficar dentro dela). */
    fun outside(margin: Float): List<String> = drawn.filter {
        it.box.left < margin - 0.5f || it.box.right > pageW - margin + 0.5f || it.box.top < 0f || it.box.bottom > pageH - 10f
    }.map { "“${it.text}” em ${it.box.toShortString()}" }
}
