package com.gluview.app.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import com.gluview.app.R
import com.gluview.app.domain.monthly.HourlyGrid
import java.io.File
import java.io.FileOutputStream
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 1.8.3 — PDF "Glicemias por horário": uma folha A4 por mês, com o mês/ano e o nome do paciente no
 * cabeçalho de toda folha. Tabela com todos os dias do mês (linhas) e os horários de
 * [HourlyGrid.SLOT_HOURS] (colunas); célula sem leitura fica em branco.
 */
internal object HourlyGridPdf {

    private const val W = 595
    private const val H = 842
    private const val MARGIN = 36f
    private const val ROW_H = 20f
    private const val DAY_COL_W = 64f

    fun write(months: List<HourlyGrid.MonthGrid>, patientName: String, ctx: Context, locale: Locale,
              unit: GlucoseUnit, today: LocalDate, file: File) {
        val doc = PdfDocument()
        months.forEachIndexed { index, month ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, index + 1).create())
            drawPage(page.canvas, month, index + 1, months.size, patientName, ctx, locale, unit, today)
            doc.finishPage(page)
        }
        FileOutputStream(file).use { doc.writeTo(it) }
        doc.close()
    }

    /** Uma folha (A4 em pontos, 595 × 842). Separado do PdfDocument para o teste desenhar num Bitmap. */
    fun drawPage(c: Canvas, month: HourlyGrid.MonthGrid, pageNumber: Int, pageCount: Int, patientName: String,
                 ctx: Context, locale: Locale, unit: GlucoseUnit, today: LocalDate) {
        val brand = Paint().apply { textSize = 10f; color = Color.DKGRAY; isAntiAlias = true }
        val title = Paint().apply { textSize = 20f; color = Color.BLACK; isFakeBoldText = true; isAntiAlias = true }
        val patient = Paint().apply { textSize = 13f; color = Color.BLACK; isAntiAlias = true }
        val note = Paint().apply { textSize = 9f; color = Color.DKGRAY; isAntiAlias = true }
        val headCell = Paint().apply { textSize = 11f; color = Color.BLACK; isFakeBoldText = true; isAntiAlias = true }
        val cell = Paint().apply { textSize = 11f; color = Color.BLACK; isAntiAlias = true }
        val weekday = Paint().apply { textSize = 8f; color = Color.GRAY; isAntiAlias = true }
        val headFill = Paint().apply { color = Color.rgb(0xE6, 0xE6, 0xE6) }
        val weekendFill = Paint().apply { color = Color.rgb(0xF6, 0xF6, 0xF6) }
        val grid = Paint().apply { color = Color.rgb(0xB0, 0xB0, 0xB0); strokeWidth = 0.6f; style = Paint.Style.STROKE }
        val generated = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale).format(today)

        // Cabeçalho (em toda folha): relatório, mês/ano, paciente, como ler.
        var y = 46f
        c.drawText(ctx.getString(R.string.hourly_pdf_brand), MARGIN, y, brand); y += 24f
        c.drawText(monthLabel(month.month, locale), MARGIN, y, title); y += 22f
        val name = patientName.trim()
        val full = W - 2 * MARGIN
        c.drawText(PdfText.ellipsize(ctx.getString(R.string.hourly_pdf_patient, name), patient, full), MARGIN, y, patient)
        if (name.isEmpty()) {
            // Sem nome: linha para escrever à mão.
            val x0 = MARGIN + patient.measureText(ctx.getString(R.string.hourly_pdf_patient, "")) + 4f
            c.drawLine(x0, y + 2f, W - MARGIN, y + 2f, grid)
        }
        y += 18f
        PdfText.wrap(ctx.getString(R.string.hourly_pdf_note, unit.label), note, full).forEach { c.drawText(it, MARGIN, y, note); y += 12f }
        y += 2f

        drawTable(c, month, y, unit, locale, ctx, headCell, cell, weekday, headFill, weekendFill, grid)

        c.drawText(PdfText.ellipsize(ctx.getString(R.string.hourly_pdf_footer, generated, pageNumber, pageCount), note, full), MARGIN, H - 26f, note)
    }

    private fun drawTable(c: Canvas, month: HourlyGrid.MonthGrid, top: Float, unit: GlucoseUnit, locale: Locale,
                          ctx: Context, headCell: Paint, cell: Paint, weekday: Paint,
                          headFill: Paint, weekendFill: Paint, grid: Paint) {
        val slots = HourlyGrid.SLOT_HOURS
        val left = MARGIN
        val right = W - MARGIN
        val colW = (right - left - DAY_COL_W) / slots.size
        fun colX(i: Int) = left + DAY_COL_W + i * colW
        val rows = month.cells.size
        val bottom = top + ROW_H * (rows + 1)
        fun baseline(rowTop: Float, p: Paint) = rowTop + ROW_H / 2f - (p.descent() + p.ascent()) / 2f

        // Fundo do cabeçalho e dos fins de semana.
        c.drawRect(left, top, right, top + ROW_H, headFill)
        month.cells.indices.forEach { d ->
            val dow = month.month.atDay(d + 1).dayOfWeek
            if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) {
                val rt = top + ROW_H * (d + 1)
                c.drawRect(left, rt, right, rt + ROW_H, weekendFill)
            }
        }

        // Cabeçalho: "Dias" e os horários.
        c.drawText(ctx.getString(R.string.hourly_pdf_days), left + 6f, baseline(top, headCell), headCell)
        slots.forEachIndexed { i, h ->
            val s = String.format(Locale.ROOT, "%02d:00", h)
            c.drawText(s, colX(i) + (colW - headCell.measureText(s)) / 2f, baseline(top, headCell), headCell)
        }

        // Linhas: dia (com o dia da semana) e a média de cada horário; sem leitura = em branco.
        month.cells.forEachIndexed { d, values ->
            val rt = top + ROW_H * (d + 1)
            val dayText = (d + 1).toString()
            c.drawText(dayText, left + 6f, baseline(rt, cell), cell)
            val wd = month.month.atDay(d + 1).dayOfWeek.getDisplayName(TextStyle.SHORT, locale).trimEnd('.')
            c.drawText(wd, left + 6f + cell.measureText(dayText) + 6f, baseline(rt, weekday), weekday)
            values.forEachIndexed { i, v ->
                if (v == null) return@forEachIndexed
                // mg/dL arredonda (toDisplay trunca); mmol/L já sai com 1 casa.
                val shown = if (unit == GlucoseUnit.MG_DL) v.roundToInt().toDouble() else v
                val s = with(unit) { shown.toDisplay() }
                c.drawText(s, colX(i) + (colW - cell.measureText(s)) / 2f, baseline(rt, cell), cell)
            }
        }

        // Grade.
        for (r in 0..rows + 1) { val yy = top + ROW_H * r; c.drawLine(left, yy, right, yy, grid) }
        c.drawLine(left, top, left, bottom, grid)
        for (i in 0..slots.size) { val xx = colX(i); c.drawLine(xx, top, xx, bottom, grid) }
    }
}
