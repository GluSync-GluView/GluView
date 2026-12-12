package com.gluview.app.data.libre2

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/** Uma glicemia do sensor sem calibração (o valor da Abbott): hora em segundos e mg/dL. */
data class Libre2EuSensorPoint(val timeSec: Long, val mgdl: Double)

/** Uma ponta de dedo do Diário: [id] é o uuid da entrada; [excluded] é o "Exclude" do Juggluco. */
data class Libre2EuFingerstick(val id: String, val timeSec: Long, val mgdl: Double, val excluded: Boolean = false)

/** Juggluco `CaliPara`: a calibração feita na hora de uma ponta de dedo (`calibrado = a × sensor + b`). */
data class Libre2EuCaliPara(val timeSec: Long, val weight: Double, val a: Double, val b: Double)

/** O que aconteceu com uma ponta de dedo na calibração (para a tela). */
data class Libre2EuCalibrationEntry(
    val fingerstick: Libre2EuFingerstick,
    val status: Status,
    /** Valor do sensor no mesmo momento (interpolado), quando a ponta de dedo foi usada. */
    val sensorMgdl: Double? = null,
    /** A calibração feita nesta ponta de dedo. */
    val calibration: Libre2EuCaliPara? = null
) {
    enum class Status {
        /** Gerou uma calibração. */
        USED,
        /** Excluída pelo usuário. */
        EXCLUDED,
        /** Antes da primeira leitura deste sensor. */
        BEFORE_SENSOR,
        /** Sem leitura do sensor até 3 min antes (ou logo depois) da ponta de dedo. */
        NO_SENSOR,
        /** Glicemia instável: uma leitura até 6 min antes ou depois difere mais de 10 mg/dL. */
        UNSTEADY,
        /** Leitura do sensor fora da faixa do Libre 2 (40–500 mg/dL). */
        OUT_OF_RANGE
    }
}

/**
 * Libre 2 europeu: a calibração opcional do Juggluco 11.5.7 (`calibrate/calculate.cpp`,
 * `calculate.hpp`, `calibrateValue.hpp`, `Calibrate.hpp`), em Kotlin puro.
 *
 * Cada ponta de dedo do Diário (não excluída) gera uma calibração na hora dela: a reta
 * `calibrado = a × sensor + b` por mínimos quadrados ponderados entre ela e as pontas de dedo mais
 * antigas do mesmo sensor. O peso cai com a idade da ponta de dedo e com glicemias altas; com peso
 * total pequeno a reta é puxada para a identidade (a → 1, b → 0). Uma leitura usa a última calibração
 * antes dela, e o efeito dessa calibração também cai com os dias.
 *
 * Diferença de propósito: o Juggluco tem uma série para o streaming e outra para o histórico; aqui as
 * leituras gravadas do sensor formam uma série só, e a calibração do streaming vale para as duas.
 */
object Libre2EuCalibration {
    /** `getminmgdL`/`getmaxmgdL` do Libre 2: leituras nos limites ou fora deles não calibram. */
    const val MIN_MGDL = 40.0
    const val MAX_MGDL = 500.0
    /** `maxdifference`: a leitura achada pode ficar até 3 min antes da ponta de dedo. */
    const val MAX_DIFFERENCE_SEC = 3 * 60L
    /** `max(getsecstreaminterval(), 3 min)`: com o streaming de 1 min do Libre 2, 3 min. */
    const val MAX_DIFF_SEC = 3 * 60L
    /** `maxneighbourtimedifference` e `getMaxglucosedifference`. */
    const val NEIGHBOUR_SEC = 6 * 60L
    const val NEIGHBOUR_MAX_DIFF = 10.0
    /** `mindistance`: pontas de dedo até 30 min antes de outra já usada ficam fora da mesma conta. */
    const val MIN_DISTANCE_SEC = 30 * 60L
    /** Segundo argumento de `moderateA`/`moderateB`. */
    const val MODERATION = 2.4
    /** Abaixo deste peso total, ou com pontos pouco espalhados, a reta passa pela origem. */
    const val MIN_TOTAL_WEIGHT = 5.0
    const val SPREAD_FACTOR = 0.7

    /** `mkweight`: peso pela idade em segundos; 1 agora, cerca de 0,54 em 5 dias e 0,24 em 10. */
    fun mkweight(ageSec: Double): Double = 2.0 / (1.0 + exp(2.3148148148148148e-6 * ageSec))

    /** `reweight` do `calculate`: menos peso para pontas de dedo altas. */
    fun reweight(bloodMgdl: Double): Double =
        0.626088 - 0.000652176 * bloodMgdl +
            1.0 / (2.5 + 1.47929 * ln(0.0536647 * (18.6342 + exp(0.01625 * bloodMgdl))).pow(2))

    fun moderateA(a: Double, n: Double, mod: Double = MODERATION): Double = a - (a - 1.0) * exp(-(n / mod))

    fun moderateB(b: Double, n: Double, mod: Double = MODERATION): Double = b * (1.0 - exp(-n / mod))

    /** `getA`: inclinação dos mínimos quadrados ponderados, na forma em pares do Juggluco. */
    internal fun getA(w: List<Double>, x: List<Double>, y: List<Double>): Double {
        var num = 0.0
        var den = 0.0
        for (i in 0 until x.size - 1) {
            var tn = 0.0
            var td = 0.0
            for (j in i + 1 until x.size) {
                val dx = x[i] - x[j]
                tn += w[j] * dx * (y[i] - y[j])
                td += w[j] * dx * dx
            }
            num += w[i] * tn
            den += w[i] * td
        }
        return num / den
    }

    /** `getB`: deslocamento dos mínimos quadrados ponderados, na forma em pares do Juggluco. */
    internal fun getB(w: List<Double>, x: List<Double>, y: List<Double>): Double {
        var num = 0.0
        var den = 0.0
        for (i in 0 until x.size - 1) {
            var tn = 0.0
            var td = 0.0
            for (j in i + 1 until x.size) {
                val dx = x[i] - x[j]
                tn += w[j] * dx * (x[i] * y[j] - x[j] * y[i])
                td += w[j] * dx * dx
            }
            num += w[i] * tn
            den += w[i] * td
        }
        return num / den
    }

    /** `sd_mgdL`: desvio-padrão dividido pelo número de valores (não por n − 1), como no Juggluco. */
    internal fun sd(values: List<Double>): Double {
        if (values.isEmpty()) return Double.NaN
        val mean = values.average()
        return sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
    }

    /** `firstnotless`: o primeiro índice em [start, end) com hora maior ou igual a [timeSec]. */
    private fun firstNotLess(points: List<Libre2EuSensorPoint>, start: Int, end: Int, timeSec: Long): Int {
        var lo = start
        var hi = end
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (points[mid].timeSec < timeSec) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** `wrongNeighbours`: uma leitura até 6 min antes ou depois difere mais de 10 mg/dL desta. */
    internal fun wrongNeighbours(points: List<Libre2EuSensorPoint>, start: Int, end: Int, pos: Int): Boolean {
        val value = points[pos]
        val min = value.mgdl - NEIGHBOUR_MAX_DIFF
        val max = value.mgdl + NEIGHBOUR_MAX_DIFF
        val startInterval = value.timeSec - NEIGHBOUR_SEC
        var i = pos - 1
        while (i >= start) {
            val p = points[i]
            if (p.timeSec <= startInterval) break
            if (p.mgdl < min || p.mgdl > max) return true
            i--
        }
        val endInterval = value.timeSec + NEIGHBOUR_SEC
        i = pos + 1
        while (i < end) {
            val p = points[i]
            if (p.timeSec >= endInterval) break
            if (p.mgdl < min || p.mgdl > max) return true
            i++
        }
        return false
    }

    /**
     * `findNextCGM`: o índice da leitura na hora da ponta de dedo ou logo depois (até [maxDiff]); sem
     * ela, a anterior, se for no máximo 3 min antes. −2: sem leitura; −1: glicemia instável.
     */
    internal fun findNextCgm(points: List<Libre2EuSensorPoint>, start: Int, end: Int, numTimeSec: Long, maxDiff: Long): Int {
        if (start == end) return -2
        var pos = firstNotLess(points, start, end, numTimeSec)
        if (pos >= end || points[pos].timeSec - numTimeSec > maxDiff) {
            pos -= 1
            if (pos <= start) return -2
        }
        if (points[pos].timeSec + MAX_DIFFERENCE_SEC < numTimeSec) return -2
        if (wrongNeighbours(points, start, end, pos)) return -1
        return pos
    }

    /** O resultado de [calculate]: a calibração (ou null) e o que houve com a ponta de dedo da hora pedida. */
    internal data class CalcResult(
        val para: Libre2EuCaliPara?,
        val status: Libre2EuCalibrationEntry.Status,
        val sensorMgdl: Double?
    )

    /**
     * `calculate<ScanData>(sens, newtime)`: a calibração na hora [newTimeSec], com as pontas de dedo até
     * essa hora, da mais nova para a mais antiga. Só existe se a mais nova usada for a de [newTimeSec].
     * [fingersticks] e [points] em ordem de hora; [slope] é o "Change slope" do Juggluco.
     */
    internal fun calculate(
        fingersticks: List<Libre2EuFingerstick>,
        points: List<Libre2EuSensorPoint>,
        newTimeSec: Long,
        slope: Boolean
    ): CalcResult {
        if (points.isEmpty()) return CalcResult(null, Libre2EuCalibrationEntry.Status.NO_SENSOR, null)
        val oldTime = points.first().timeSec
        val y = ArrayList<Double>()
        val x = ArrayList<Double>()
        val w = ArrayList<Double>()
        var endSen = points.size
        var nextTime = Long.MAX_VALUE
        var firstCalibration = true
        var status = Libre2EuCalibrationEntry.Status.NO_SENSOR
        var sensorAtNew: Double? = null
        val endNum = fingersticks.indexOfLast { it.timeSec <= newTimeSec }
        for (k in endNum downTo 0) {
            val num = fingersticks[k]
            val numTime = num.timeSec
            val isNew = numTime == newTimeSec
            if (numTime < oldTime) {
                if (isNew) status = Libre2EuCalibrationEntry.Status.BEFORE_SENSOR
                break
            }
            if (numTime > nextTime) continue
            if (num.excluded) {
                if (isNew) status = Libre2EuCalibrationEntry.Status.EXCLUDED
                continue
            }
            val posAfter = findNextCgm(points, 0, endSen, numTime, MAX_DIFF_SEC)
            if (posAfter < 0) {
                if (isNew) {
                    status = if (posAfter == -1) Libre2EuCalibrationEntry.Status.UNSTEADY
                    else Libre2EuCalibrationEntry.Status.NO_SENSOR
                }
                continue
            }
            val weight = mkweight((newTimeSec - numTime).toDouble())
            if (weight <= 0.0) continue
            val after = points[posAfter]
            if (after.mgdl <= MIN_MGDL || after.mgdl >= MAX_MGDL) {
                if (isNew) status = Libre2EuCalibrationEntry.Status.OUT_OF_RANGE
                continue
            }
            nextTime = numTime - MIN_DISTANCE_SEC
            val streamValue: Double
            if (after.timeSec > numTime) {
                // Leitura depois da ponta de dedo: interpola com a de antes.
                val posBefore = posAfter - 1
                if (posBefore < 0) {
                    if (isNew) status = Libre2EuCalibrationEntry.Status.NO_SENSOR
                    continue
                }
                val before = points[posBefore]
                if (numTime - before.timeSec > MAX_DIFF_SEC) {
                    if (isNew) status = Libre2EuCalibrationEntry.Status.NO_SENSOR
                    continue
                }
                if (before.mgdl <= MIN_MGDL || before.mgdl >= MAX_MGDL) {
                    if (isNew) status = Libre2EuCalibrationEntry.Status.OUT_OF_RANGE
                    continue
                }
                streamValue = before.mgdl +
                    (after.mgdl - before.mgdl) * (numTime - before.timeSec) / (after.timeSec - before.timeSec)
                endSen = posBefore
            } else {
                endSen = posAfter
                streamValue = after.mgdl
            }
            if (firstCalibration) {
                if (numTime < newTimeSec) return CalcResult(null, status, sensorAtNew)
                firstCalibration = false
                status = Libre2EuCalibrationEntry.Status.USED
                sensorAtNew = streamValue
            }
            y += num.mgdl
            w += weight * reweight(num.mgdl)
            x += streamValue
        }
        if (x.isEmpty()) return CalcResult(null, status, sensorAtNew)
        val totWeight = w.sum()
        val para = if (slope) {
            if (totWeight < MIN_TOTAL_WEIGHT || sd(x) <= sd(points.map { it.mgdl }) * SPREAD_FACTOR) {
                // Poucos pontos ou pouco espalhados: a reta passa pela origem (vira uma razão).
                y += 0.0
                w += 1.0
                x += 0.0
            }
            Libre2EuCaliPara(newTimeSec, totWeight, moderateA(getA(w, x, y), totWeight), moderateB(getB(w, x, y), totWeight))
        } else {
            // "Change slope" desligado: só o deslocamento (média ponderada das diferenças).
            val preB = x.indices.sumOf { w[it] * (y[it] - x[it]) } / totWeight
            Libre2EuCaliPara(newTimeSec, totWeight, 1.0, moderateB(preB, totWeight))
        }
        if (para.a.isNaN() || para.b.isNaN()) return CalcResult(null, status, sensorAtNew)
        return CalcResult(para, status, sensorAtNew)
    }

    /**
     * `changeCali`/`reCalcCali` refeitos do zero: o que houve com cada ponta de dedo, e a calibração de
     * cada uma usada, em ordem de hora.
     */
    fun evaluate(
        fingersticks: List<Libre2EuFingerstick>,
        points: List<Libre2EuSensorPoint>,
        slope: Boolean
    ): List<Libre2EuCalibrationEntry> {
        val sticks = fingersticks.sortedBy { it.timeSec }
        val sorted = points.sortedBy { it.timeSec }
        return sticks.map { stick ->
            val r = calculate(sticks, sorted, stick.timeSec, slope)
            Libre2EuCalibrationEntry(stick, r.status, r.sensorMgdl, r.para)
        }
    }

    /** As calibrações de [entries], uma por hora, em ordem. */
    fun calibrations(entries: List<Libre2EuCalibrationEntry>): List<Libre2EuCaliPara> =
        entries.mapNotNull { it.calibration }.distinctBy { it.timeSec }.sortedBy { it.timeSec }

    /** `calibrateValue`: até a hora da calibração, a × v + b; depois, o efeito cai com a idade. */
    fun calibrateValue(cali: Libre2EuCaliPara, timeSec: Long, value: Double): Double {
        if (timeSec <= cali.timeSec) return value * cali.a + cali.b
        val w = mkweight((timeSec - cali.timeSec).toDouble())
        if (w <= 0.0) return Double.NaN
        return w * (value * cali.a + cali.b) + (1.0 - w) * value
    }

    /**
     * `Calibrate::bothvalue` sem "Apply to past": a última calibração antes da leitura. Sem nenhuma,
     * null (a leitura fica sem calibração).
     */
    fun calibrate(calibrations: List<Libre2EuCaliPara>, timeSec: Long, value: Double): Double? {
        val cali = calibrations.lastOrNull { it.timeSec < timeSec } ?: return null
        return calibrateValue(cali, timeSec, value).takeUnless { it.isNaN() }
    }
}
