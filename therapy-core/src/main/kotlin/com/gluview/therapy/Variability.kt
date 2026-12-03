package com.gluview.therapy

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Plano 27, Bloco C (Projeto DM1/GluView/27_plano_notificacoes_medlev_estatisticas_cabeceira.md):
 * estatísticas extras de variabilidade, só leitura, sem conselho de dose.
 *
 * - LBGI / HBGI / ADRR: índices de risco de Kovatchev (Diabetes Care 1998/2006), fórmulas como no
 *   pacote R iglu (`lbgi.R`, `hbgi.R`, `adrr.R`).
 * - MAGE: porte literal do algoritmo de médias móveis do iglu (`mage_ma_single.R`, Fernandes et al.,
 *   J Diabetes Sci Technol 2022;16(2):576–577, doi:10.1177/19322968211061165), com os padrões do
 *   iglu: médias de 5 e 32 pontos numa grade de 5 min, sem interpolar buracos > 45 min e cortando o
 *   traçado em trechos nos buracos > 180 min.
 *
 * iglu: Copyright (C) Irina Gaynanova e colaboradores, GPL-2 ou posterior (ver NOTICE.md).
 */
data class Mage(
    /** Média dos dois sentidos (subidas e descidas), ponderada pela duração de cada trecho. */
    val avg: Double?,
    /** Só as subidas (vale → pico). */
    val plus: Double?,
    /** Só as descidas (pico → vale), em valor absoluto. */
    val minus: Double?,
)

object Variability {
    private const val BGI_K = 22.77
    private const val BGI_SPLIT = 112.5
    private const val GRID_MS = 5 * 60_000L

    /** Transformação simétrica de Kovatchev: f(gl) = ln(gl)^1,084 − 5,381 (gl em mg/dL). */
    fun fbg(mgDl: Double): Double = ln(mgDl).pow(1.084) - 5.381

    private fun valid(points: List<RPoint>) = points.filter { it.mgDl.isFinite() && it.mgDl > 0.0 }

    /** Índice de risco de hipo (LBGI). null sem leituras. */
    fun lbgi(points: List<RPoint>): Double? {
        val v = valid(points)
        if (v.isEmpty()) return null
        val sum = v.filter { it.mgDl < BGI_SPLIT }.sumOf { min(fbg(it.mgDl), 0.0).pow(2) }
        return BGI_K * sum / v.size
    }

    /** Índice de risco de hiper (HBGI). null sem leituras. */
    fun hbgi(points: List<RPoint>): Double? {
        val v = valid(points)
        if (v.isEmpty()) return null
        val sum = v.filter { it.mgDl >= BGI_SPLIT }.sumOf { max(fbg(it.mgDl), 0.0).pow(2) }
        return BGI_K * sum / v.size
    }

    /** Faixa média de risco diário (ADRR): média, por dia do fuso [zone], do maior risco de hipo + hiper. */
    fun adrr(points: List<RPoint>, zone: ZoneId): Double? {
        val v = valid(points)
        if (v.isEmpty()) return null
        val perDay = v.groupBy { Instant.ofEpochMilli(it.atMs).atZone(zone).toLocalDate() }
        return perDay.values.map { day ->
            val f = day.map { fbg(it.mgDl) }
            BGI_K * max(f.max(), 0.0).pow(2) + BGI_K * min(f.min(), 0.0).pow(2)
        }.average()
    }

    /**
     * MAGE pelo método de médias móveis do iglu. Devolve null em cada campo quando não há como
     * calcular (menos de [longMa] pontos na grade, sem variação, nenhuma excursão maior que o desvio
     * padrão) — nunca zero no lugar de "sem valor".
     *
     * [zone] só define a meia-noite em que a grade de 5 min começa, como no iglu (`CGMS2DayByDay`).
     */
    fun mage(
        points: List<RPoint>,
        zone: ZoneId,
        shortMa: Int = 5,
        longMa: Int = 32,
        interGapMin: Double = 45.0,
        maxGapMin: Double = 180.0,
    ): Mage {
        val none = Mage(null, null, null)
        val (sMa, lMa) = if (shortMa < longMa) shortMa to longMa else longMa to shortMa
        val grid = interpolate(points, zone, interGapMin) ?: return none

        // 2. Do primeiro ao último valor da grade; NA marca buraco.
        val first = grid.gl.indexOfFirst { !it.isNaN() }
        val last = grid.gl.indexOfLast { !it.isNaN() }
        if (first < 0) return none
        val gl = grid.gl.copyOfRange(first, last + 1)
        val t0 = grid.startMs + first * GRID_MS
        val n = gl.size
        if (n < 7 || n < lMa) return none

        // 4. Trechos: um buraco (sequência de NA) com duração > maxGap separa o traçado.
        val segments = ArrayList<IntRange>()
        var segStart = 0
        var i = 0
        while (i < n) {
            if (gl[i].isNaN()) {
                var j = i
                while (j < n && gl[j].isNaN()) j++
                if ((j - i) * 5.0 > maxGapMin) {
                    if (i > segStart) segments += segStart until i
                    segStart = j
                }
                i = j
            } else i++
        }
        if (segStart < n) segments += segStart until n

        // 5. MAGE de cada trecho; peso = duração do trecho (fim − início).
        val results = segments.mapNotNull { r ->
            atomic(gl.copyOfRange(r.first, r.last + 1), sMa, lMa)?.let { (p, m) ->
                Triple(p, m, (r.last - r.first) * GRID_MS)
            }
        }
        if (results.isEmpty()) return none

        fun weighted(rows: List<Pair<Double, Long>>): Double? {
            val total = rows.sumOf { it.second }
            if (rows.isEmpty() || total <= 0L) return null
            return rows.sumOf { it.first * it.second } / total
        }
        // avg: todas as linhas com valor (subidas e descidas de todos os trechos).
        val avg = weighted(results.flatMap { (p, m, h) -> listOfNotNull(p?.let { it to h }, m?.let { it to h }) })
        // plus/minus: como no iglu, um trecho sem excursão naquele sentido deixa o total sem valor (NA).
        val plus = if (results.any { it.first == null }) null else weighted(results.map { it.first!! to it.third })
        val minus = if (results.any { it.second == null }) null else weighted(results.map { it.second!! to it.third })
        return Mage(avg, plus, minus)
    }

    private class Grid(val startMs: Long, val gl: DoubleArray)

    /**
     * `CGMS2DayByDay(dt0 = 5)` do iglu: ordena, fica com a última de leituras no mesmo instante,
     * interpola linearmente numa grade de 5 min que começa às 00:05 do primeiro dia e não interpola
     * entre leituras mais distantes que [interGapMin].
     */
    private fun interpolate(points: List<RPoint>, zone: ZoneId, interGapMin: Double): Grid? {
        val sorted = points.filter { it.mgDl.isFinite() }.sortedBy { it.atMs }
        if (sorted.size < 2) return null
        val pts = ArrayList<RPoint>(sorted.size)
        for (k in sorted.indices) {
            if (k + 1 < sorted.size && sorted[k + 1].atMs == sorted[k].atMs) continue
            pts += sorted[k]
        }
        if (pts.size < 2) return null
        val firstMs = pts.first().atMs
        val lastMs = pts.last().atMs
        val midnight = Instant.ofEpochMilli(firstMs).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val ndays = ceil((lastMs - firstMs) / 86_400_000.0 + 1).toInt()
        val size = ndays * (24 * 60 / 5)
        val start = midnight + GRID_MS
        val out = DoubleArray(size) { Double.NaN }
        val gapMs = interGapMin * 60_000.0
        var a = 0
        for (k in 0 until size) {
            val x = start + k * GRID_MS
            if (x < firstMs || x > lastMs) continue
            while (a + 1 < pts.size && pts[a + 1].atMs <= x) a++
            val pa = pts[a]
            out[k] = if (pa.atMs == x) pa.mgDl else {
                val pb = pts[a + 1]
                if (pb.atMs - pa.atMs > gapMs) Double.NaN
                else pa.mgDl + (pb.mgDl - pa.mgDl) * ((x - pa.atMs).toDouble() / (pb.atMs - pa.atMs))
            }
        }
        return Grid(start, out)
    }

    private fun sampleSd(v: DoubleArray): Double {
        val x = v.filter { !it.isNaN() }
        if (x.size < 2) return Double.NaN
        val m = x.average()
        return sqrt(x.sumOf { (it - m) * (it - m) } / (x.size - 1))
    }

    /** Média móvel alinhada à direita, ignorando NA; os primeiros `w` valores copiam o de índice w−1. */
    private fun rollMean(gl: DoubleArray, w: Int): DoubleArray {
        val out = DoubleArray(gl.size) { Double.NaN }
        for (i in w - 1 until gl.size) {
            var s = 0.0
            var c = 0
            for (k in i - w + 1..i) if (!gl[k].isNaN()) { s += gl[k]; c++ }
            out[i] = if (c == 0) Double.NaN else s / c
        }
        for (i in 0 until w) out[i] = out[w - 1]
        return out
    }

    /** `mage_atomic` do iglu: (MAGE+, MAGE−) de um trecho, ou null quando não há excursão. */
    private fun atomic(gl: DoubleArray, shortMa: Int, longMa: Int): Pair<Double?, Double?>? {
        val n = gl.size
        if (gl.all { it.isNaN() } || n < 7 || n < longMa) return null
        val sd = sampleSd(gl)
        if (sd.isNaN() || sd < 1.0) return null

        val maS = rollMean(gl, shortMa)
        val maL = rollMean(gl, longMa)
        val delta = DoubleArray(n) { maS[it] - maL[it] }

        // Pontos de cruzamento das médias (tipo: vale = false, pico = true).
        val ids = ArrayList<Int>()
        val isMax = ArrayList<Boolean>()
        ids += 0; isMax += delta[0] > 0
        for (i in 1 until n) {
            if (gl[i].isNaN() || gl[i - 1].isNaN() || delta[i].isNaN() || delta[i - 1].isNaN()) continue
            if (delta[i] * delta[i - 1] < 0) {
                ids += i; isMax += !(delta[i] < delta[i - 1])
            } else {
                val prev = delta[ids.last()]
                if (delta[i] * prev < 0) { ids += i; isMax += !(delta[i] < prev) }
            }
        }
        ids += n - 1; isMax += delta[n - 1] > 0

        // Extremos entre cruzamentos consecutivos.
        val numExtrema = ids.size - 1
        if (numExtrema < 1) return null
        val minmax = DoubleArray(numExtrema)
        val indexes = IntArray(numExtrema)
        for (i in 0 until numExtrema) {
            val s1 = if (i == 0) ids[0] else indexes[i - 1]
            val s2 = ids[i + 1]
            var best = Double.NaN
            var bestAt = -1
            for (k in s1..s2) {
                val g = gl[k]
                if (g.isNaN()) continue
                if (bestAt < 0 || (if (isMax[i]) g > best else g < best)) { best = g; bestAt = k }
            }
            if (bestAt < 0) return null
            minmax[i] = best
            indexes[i] = bestAt
        }

        val nn = minmax.size
        // MAGE+: subidas maiores que 1 DP.
        val plus = ArrayList<Double>()
        run {
            var j = 0
            var prevJ = 0
            while (j < nn) {
                var maxV = Double.NEGATIVE_INFINITY
                var iIdx = prevJ
                for (ii in prevJ..j) {
                    val d = minmax[j] - minmax[ii]
                    if (d > maxV) { maxV = d; iIdx = ii }
                }
                if (maxV >= sd) {
                    for (k in j until nn) {
                        if (minmax[k] > minmax[j]) j = k
                        if (minmax[k] - minmax[j] < -sd || k == nn - 1) {
                            plus += minmax[j] - minmax[iIdx]
                            prevJ = k
                            j = k
                            break
                        }
                    }
                } else j++
            }
        }
        // MAGE−: descidas maiores que 1 DP.
        val minus = ArrayList<Double>()
        run {
            var j = 0
            var prevJ = 0
            while (j < nn) {
                var minV = Double.POSITIVE_INFINITY
                var iIdx = prevJ
                for (ii in prevJ..j) {
                    val d = minmax[j] - minmax[ii]
                    if (d < minV) { minV = d; iIdx = ii }
                }
                if (minV <= -sd) {
                    for (k in j until nn) {
                        if (minmax[k] < minmax[j]) j = k
                        if (minmax[k] - minmax[j] > sd || k == nn - 1) {
                            minus += minmax[j] - minmax[iIdx]
                            prevJ = j
                            j = k
                            break
                        }
                    }
                } else j++
            }
        }
        if (plus.isEmpty() && minus.isEmpty()) return null
        return (if (plus.isEmpty()) null else plus.average()) to (if (minus.isEmpty()) null else abs(minus.average()))
    }
}
