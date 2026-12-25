package com.gluview.app.data.sensor

/**
 * Variação entre duas leituras seguidas do MESMO sensor. Depois de um buraco, ou na troca de sensor, não há
 * variação: comparar com um valor de horas antes daria uma seta e um "+80" que ninguém mediu.
 */
class ReadingDelta(private val maxGapMs: Long = MAX_GAP_MS) {
    data class Change(val mgDl: Int, val minutes: Double) {
        val ratePerMin: Double get() = mgDl / minutes
    }

    private var sensor = ""
    private var atMs = 0L
    private var value: Int? = null

    /** [mgDl] null = o sensor disse só "LO"/"HI": não há variação para ela nem a partir dela. */
    @Synchronized
    fun next(sensor: String, atMs: Long, mgDl: Int?): Change? {
        val before = value.takeIf { this.sensor == sensor }
        val elapsed = atMs - this.atMs
        this.sensor = sensor; this.atMs = atMs; value = mgDl
        if (before == null || mgDl == null || elapsed <= 0 || elapsed > maxGapMs) return null
        return Change(mgDl - before, elapsed / 60_000.0)
    }

    @Synchronized
    fun reset() { value = null; atMs = 0L; sensor = "" }

    companion object {
        const val MAX_GAP_MS = 15 * 60_000L
    }
}
