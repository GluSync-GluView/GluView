package com.gluview.wear.ui

import com.gluview.wear.contract.SnapshotZone
import com.gluview.wear.contract.WatchFaceSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Cores por zona (ARGB) — as do app do celular no tema escuro (GlucoseZoneColors); cinza quando o dado é velho. */
object Display {
    const val COLOR_STALE = 0xFF9E9E9E.toInt()
    const val COLOR_TEXT_DIM = 0xFFB0B0B0.toInt()
    const val COLOR_WARNING = 0xFFFFB74D.toInt()

    fun zoneColor(snapshot: WatchFaceSnapshot?, nowMs: Long): Int {
        if (snapshot == null || snapshot.isStale(nowMs)) return COLOR_STALE
        return when (snapshot.zone) {
            SnapshotZone.URGENT_LOW -> 0xFFFF6659.toInt()
            SnapshotZone.LOW, SnapshotZone.QUICK_DROP -> 0xFFFFB74D.toInt()
            SnapshotZone.NORMAL -> 0xFF66BB6A.toInt()
            SnapshotZone.HIGH -> 0xFFFFA726.toInt()
            SnapshotZone.URGENT_HIGH -> 0xFFFF5449.toInt()
        }
    }

    /** Hora da MEDIÇÃO (não "há X min" — decisão de 08/07 do plano 05), no formato do usuário. */
    fun measuredTime(snapshot: WatchFaceSnapshot, locale: Locale = Locale.getDefault()): String =
        SimpleDateFormat(if (snapshot.use24h) "HH:mm" else "h:mm a", locale).format(Date(snapshot.measuredAtMs))

    /** "Ana · Baixa": no modo seguidor, todo aviso diz de quem é. */
    fun withSubject(snapshot: WatchFaceSnapshot, text: String): String =
        snapshot.subject?.let { "$it · $text" } ?: text

    /** Nome que cabe em [max] letras (os espaços do mostrador são curtos). */
    fun shortSubject(snapshot: WatchFaceSnapshot?, max: Int): String? = snapshot?.subject?.let {
        if (it.length <= max) it else it.substringBefore(' ').let { first -> if (first.length <= max) first else first.take(max - 1) + "…" }
    }

    fun unitLabel(snapshot: WatchFaceSnapshot): String =
        if (snapshot.unit == com.gluview.wear.contract.SnapshotUnit.MMOL_L) "mmol/L" else "mg/dL"
}
