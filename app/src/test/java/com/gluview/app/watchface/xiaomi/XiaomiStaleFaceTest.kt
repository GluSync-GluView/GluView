package com.gluview.app.watchface.xiaomi

import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.watchface.xiaomi.XiaomiWatchfacePusher.Companion.isStale
import com.gluview.app.watchface.xiaomi.XiaomiWatchfacePusher.Companion.needsStaleFace
import com.gluview.app.watchface.xiaomi.XiaomiWatchfacePusher.FaceData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** O visor é uma imagem parada: quando a leitura envelhece, alguém precisa trocar o número por "sem sinal". */
class XiaomiStaleFaceTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private fun r(ageMin: Int) = GlucoseReading(120.0, "Flat", "→", "", GlucoseZone.NORMAL, 0, false, 0, now - ageMin * min)
    private fun needs(ageMin: Int, shown: Long = 0L, lastTryMin: Int = 60) =
        needsStaleFace(r(ageMin), now, 20, shown, now - lastTryMin * min, 5 * min)

    @Test fun `leitura velha pede o visor sem numero uma vez`() {
        assertFalse(needs(19)); assertTrue(needs(20)); assertTrue(needs(600))
        assertFalse("já mostrado para esta medição", needs(25, shown = r(25).epochMs))
        assertTrue("outra medição que envelheceu", needs(25, shown = r(300).epochMs))
    }

    @Test fun `envio que falhou tenta de novo no intervalo`() {
        assertFalse(needs(30, lastTryMin = 4)); assertTrue(needs(30, lastTryMin = 5))
    }

    @Test fun `leitura ja marcada como velha`() {
        assertTrue(isStale(r(1).copy(isStale = true), now, 20))
        assertTrue(isStale(r(1).copy(zone = GlucoseZone.STALE), now, 20))
        assertFalse(isStale(r(1), now, 20))
        assertTrue("sem hora da medição, vale a idade informada", isStale(r(1).copy(epochMs = 0, minutesAgo = 45), now, 20))
    }

    @Test fun `a linha traz a hora da medicao, nunca uma idade que envelhece`() {
        fun d(stale: Boolean, person: String? = null) = FaceData("120", "+3", "14:05", "→", stale, 0, "sem sinal", person).detail
        assertEquals("+3 · 14:05", d(false))
        assertEquals("sem sinal · 14:05", d(true))
        assertEquals("Ana · +3 · 14:05", d(false, "Ana"))
        assertEquals("Ana · sem sinal · 14:05", d(true, "Ana"))
    }
}
