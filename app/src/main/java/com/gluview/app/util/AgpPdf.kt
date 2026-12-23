package com.gluview.app.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.pdf.PdfDocument
import com.gluview.app.R
import com.gluview.app.domain.agp.AgpReport
import com.gluview.app.domain.agp.HourlyPercentiles
import com.gluview.app.util.graph.AgpPalette
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * PT-4 — PDF do AGP para levar ao médico: uma página A4 com métricas, tempo nas faixas, o gráfico
 * de percentis por hora e o aviso médico. Mesmas cores da tela ([com.gluview.app.ui.screen.agp.AgpColors]).
 *
 * Nada aqui tem largura "que deve caber": todo texto é medido e quebra dentro da própria coluna
 * (o rótulo do GMI invadia o valor), e o gráfico usa a altura que sobrar.
 */
internal object AgpPdf {

    private const val W = 595
    private const val H = 842
    private const val MARGIN = 40f
    /** Espaço entre as duas colunas de cima. */
    private const val GUTTER = 24f
    private const val COL_W = (W - 2 * MARGIN - GUTTER) / 2
    /** Menor distância entre o rótulo e o valor da mesma linha. */
    private const val VALUE_GAP = 8f
    private const val CHART_MAX_H = 300f
    private const val CHART_MIN_H = 160f

    fun write(report: AgpReport, ctx: Context, locale: Locale, unit: GlucoseUnit, file: File) {
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, 1).create())
        drawPage(page.canvas, report, ctx, locale, unit)
        doc.finishPage(page)
        FileOutputStream(file).use { doc.writeTo(it) }
        doc.close()
    }

    /** A folha (A4 em pontos, 595 × 842). Separado do PdfDocument para o teste medir os textos. */
    fun drawPage(c: Canvas, report: AgpReport, ctx: Context, locale: Locale, unit: GlucoseUnit) {
        val title = Paint().apply { textSize = 18f; color = Color.BLACK; isFakeBoldText = true; isAntiAlias = true }
        val head = Paint().apply { textSize = 13f; color = Color.BLACK; isFakeBoldText = true; isAntiAlias = true }
        val text = Paint().apply { textSize = 11f; color = Color.BLACK; isAntiAlias = true }
        val small = Paint().apply { textSize = 9f; color = Color.DKGRAY; isAntiAlias = true }
        fun pct(v: Double) = String.format(locale, "%.1f%%", v)
        fun g(v: Double) = with(unit) { v.toDisplay() }

        var y = 56f
        c.drawText(ctx.getString(R.string.agp_title), MARGIN, y, title); y += 20f
        val dates = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
        val zone = ZoneId.systemDefault()
        c.drawText(ctx.getString(R.string.agp_pdf_period,
            dates.format(Instant.ofEpochMilli(report.fromMs).atZone(zone)),
            dates.format(Instant.ofEpochMilli(report.toMs - 1).atZone(zone)),
            Math.round(report.periodDays).toInt()), MARGIN, y, text); y += 16f

        fun paragraph(s: String, x: Float, width: Float, paint: Paint, from: Float, lineH: Float): Float {
            var ly = from
            PdfText.wrap(s, paint, width).forEach { c.drawText(it, x, ly, paint); ly += lineH }
            return ly
        }
        val full = W - 2 * MARGIN
        if (report.periodTooShort) y = paragraph(ctx.getString(R.string.agp_warn_short_period), MARGIN, full, small, y, 13f)
        if (report.lowSensorTime) y = paragraph(ctx.getString(R.string.agp_warn_low_active, pct(report.activePercent)), MARGIN, full, small, y, 13f)
        y += 8f

        // Métricas (coluna esquerda) e tempo nas faixas (coluna direita): valor alinhado à direita da
        // coluna; rótulo comprido quebra antes dele.
        val colR = MARGIN + COL_W + GUTTER
        fun row(x: Float, width: Float, label: String, value: String, from: Float): Float {
            val valueW = text.measureText(value)
            c.drawText(value, x + width - valueW, from, text)
            return paragraph(label, x, width - valueW - VALUE_GAP, text, from, 13f) + 2f
        }
        var yl = y; var yr = y
        c.drawText(ctx.getString(R.string.agp_metrics_title), MARGIN, yl, head); yl += 18f
        fun metric(label: String, value: String) { yl = row(MARGIN, COL_W, label, value, yl) }
        metric(ctx.getString(R.string.agp_active_time), pct(report.activePercent))
        metric(ctx.getString(R.string.agp_days_with_data), report.dataDays.toString())
        report.meanMgDl?.let { metric(ctx.getString(R.string.agp_mean), "${g(it)} ${unit.label}") }
        report.gmiPercent?.let { metric(ctx.getString(R.string.agp_gmi), pct(it)) }
        report.cvPercent?.let { metric(ctx.getString(R.string.agp_cv), pct(it)) }
        // Plano 27, Bloco C: extras de variabilidade (só com cobertura >= 70%).
        report.extras?.let { x ->
            fun d1(v: Double) = String.format(locale, "%.1f", v)
            metric(ctx.getString(R.string.summary_lbgi), d1(x.lbgi))
            metric(ctx.getString(R.string.summary_hbgi), d1(x.hbgi))
            x.mage.avg?.let { metric(ctx.getString(R.string.summary_mage), "${g(it)} ${unit.label}") }
        }

        c.drawText(ctx.getString(R.string.agp_tir_title), colR, yr, head); yr += 18f
        val r = report.ranges
        val t = report.timeInRanges
        fun range(color: Int, label: String, value: Double) {
            c.drawRect(colR, yr - 9f, colR + 9f, yr, Paint().apply { this.color = color })
            yr = row(colR + 14f, COL_W - 14f, label, pct(value), yr)
        }
        range(AgpPalette.VERY_HIGH, ctx.getString(R.string.agp_range_very_high, g(r.veryHighAbove)), t.veryHighPercent)
        range(AgpPalette.HIGH, ctx.getString(R.string.agp_range_high, g(r.targetHigh + 1), g(r.veryHighAbove)), t.highPercent)
        range(AgpPalette.TARGET, ctx.getString(R.string.agp_range_target, g(r.targetLow), g(r.targetHigh)), t.targetPercent)
        range(AgpPalette.LOW, ctx.getString(R.string.agp_range_low, g(r.veryLowBelow), g(r.targetLow - 1)), t.lowPercent)
        range(AgpPalette.VERY_LOW, ctx.getString(R.string.agp_range_very_low, g(r.veryLowBelow)), t.veryLowPercent)
        if (!r.isConsensus) yr = paragraph(ctx.getString(R.string.agp_custom_target), colR, COL_W, small, yr, 12f)

        y = maxOf(yl, yr) + 18f
        c.drawText(ctx.getString(R.string.agp_chart_title), MARGIN, y, head); y += 10f

        // O que vem depois do gráfico é medido antes, para o gráfico ceder altura e nada bater no rodapé.
        val legend = PdfText.wrap(ctx.getString(R.string.agp_chart_legend), small, full)
        val disclaimer = PdfText.wrap(ctx.getString(R.string.agp_disclaimer), small, full)
        val footerY = H - 24f
        val after = 24f + legend.size * 12f + 10f + disclaimer.size * 12f
        val chartH = (footerY - 14f - after - y).coerceIn(CHART_MIN_H, CHART_MAX_H)
        drawChart(c, report, unit, MARGIN, y, full, chartH, small)
        y += chartH + 24f
        legend.forEach { c.drawText(it, MARGIN, y, small); y += 12f }
        y += 10f
        // Aviso médico.
        disclaimer.forEach { c.drawText(it, MARGIN, y, small); y += 12f }
        c.drawText(PdfText.ellipsize(ctx.getString(R.string.agp_pdf_footer), small, full), MARGIN, footerY, small)
    }

    private fun drawChart(c: Canvas, report: AgpReport, unit: GlucoseUnit,
                          x0: Float, y0: Float, w0: Float, h0: Float, label: Paint) {
        val yMin = 40.0; val yMax = 350.0
        // 6 pt à direita: metade do “00” da meia-noite, que fica centrado na borda do gráfico.
        val left = x0 + 30f; val w = w0 - 30f - 6f; val h = h0 - 16f
        fun x(hour: Double) = left + (hour / 24.0 * w).toFloat()
        fun y(mg: Double) = y0 + ((1 - (mg.coerceIn(yMin, yMax) - yMin) / (yMax - yMin)) * h).toFloat()
        val r = report.ranges
        c.drawRect(left, y(r.targetHigh), left + w, y(r.targetLow), Paint().apply { color = AgpPalette.withAlpha(AgpPalette.TARGET, 0x14) })
        val dash = Paint().apply { strokeWidth = 0.8f; style = Paint.Style.STROKE; pathEffect = DashPathEffect(floatArrayOf(4f, 4f), 0f) }
        val limits = listOf(r.veryHighAbove, r.targetHigh, r.targetLow, r.veryLowBelow)
        // Limites quase iguais (alvo de 55 e “muito baixa” em 54): os números se afastam, a linha fica no lugar.
        val labelY = PdfText.spread(limits.map { y(it) + 3f }, gap = 10f, min = y0 + 8f, max = y0 + h)
        limits.forEachIndexed { i, v ->
            dash.color = if (v == r.targetLow || v == r.targetHigh) AgpPalette.TARGET else Color.LTGRAY
            c.drawLine(left, y(v), left + w, y(v), dash)
            val s = with(unit) { v.toDisplay() }
            c.drawText(s, left - 4f - label.measureText(s), labelY[i], label)
        }
        for (hh in 0..24 step 3) {
            val s = String.format(Locale.ROOT, "%02d", hh % 24)
            c.drawText(s, x(hh.toDouble()) - label.measureText(s) / 2, y0 + h + 12f, label)
        }
        c.drawRect(left, y0, left + w, y0 + h, Paint().apply { style = Paint.Style.STROKE; color = Color.LTGRAY; strokeWidth = 0.5f })

        band(c, report.hourly, ::x, ::y, { it.p5 }, { it.p95 }, AgpPalette.withAlpha(AgpPalette.BAND_95, 0x8C))
        band(c, report.hourly, ::x, ::y, { it.p25 }, { it.p75 }, AgpPalette.withAlpha(AgpPalette.BAND_75, 0x8C))
        val line = Paint().apply { color = AgpPalette.MEDIAN; style = Paint.Style.STROKE; strokeWidth = 2f; isAntiAlias = true }
        segments(report.hourly) { it.p50 != null }.forEach { seg ->
            val p = Path()
            seg.forEachIndexed { i, s -> if (i == 0) p.moveTo(x(s.hour + 0.5), y(s.p50!!)) else p.lineTo(x(s.hour + 0.5), y(s.p50!!)) }
            c.drawPath(p, line)
        }
    }

    private fun band(c: Canvas, hourly: List<HourlyPercentiles>, x: (Double) -> Float, y: (Double) -> Float,
                     lo: (HourlyPercentiles) -> Double?, hi: (HourlyPercentiles) -> Double?, color: Int) {
        val paint = Paint().apply { this.color = color; style = Paint.Style.FILL; isAntiAlias = true }
        segments(hourly) { lo(it) != null && hi(it) != null }.forEach { seg ->
            val p = Path()
            seg.forEachIndexed { i, s -> if (i == 0) p.moveTo(x(s.hour + 0.5), y(hi(s)!!)) else p.lineTo(x(s.hour + 0.5), y(hi(s)!!)) }
            seg.asReversed().forEach { s -> p.lineTo(x(s.hour + 0.5), y(lo(s)!!)) }
            p.close()
            c.drawPath(p, paint)
        }
    }

    private fun segments(hourly: List<HourlyPercentiles>, has: (HourlyPercentiles) -> Boolean): List<List<HourlyPercentiles>> {
        val out = mutableListOf<List<HourlyPercentiles>>()
        var cur = mutableListOf<HourlyPercentiles>()
        hourly.sortedBy { it.hour }.forEach { if (has(it)) cur.add(it) else { if (cur.isNotEmpty()) out += cur; cur = mutableListOf() } }
        if (cur.isNotEmpty()) out += cur
        return out
    }
}
