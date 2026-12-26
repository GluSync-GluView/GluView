package com.gluview.wear.complication

import android.app.Application
import org.robolectric.RuntimeEnvironment
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import com.gluview.wear.contract.SnapshotSource
import com.gluview.wear.contract.SnapshotUnit
import com.gluview.wear.contract.SnapshotZone
import com.gluview.wear.contract.WatchFaceSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** O número da complicação leva prazo: vencido, o relógio mostra "--" sem esperar o celular nem o sistema. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ComplicationValidityTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val now = 1_794_150_000_000L
    private fun snap(ageMin: Long) = WatchFaceSnapshot(
        sgvMgdl = 112, deltaMgdl = 0, direction = "Flat", measuredAtMs = now - ageMin * 60_000,
        zone = SnapshotZone.NORMAL, urgentLowMgdl = 55, lowMgdl = 70, highMgdl = 180, urgentHighMgdl = 250,
        unit = SnapshotUnit.MG_DL, use24h = true, source = SnapshotSource.PHONE, staleAfterMin = 20,
    )
    private fun text(d: androidx.wear.watchface.complications.data.ComplicationData) =
        (d as ShortTextComplicationData).text.getTextAt(context.resources, Instant.ofEpochMilli(now)).toString()
    private fun timeline(s: WatchFaceSnapshot?) = whileFresh(s, now,
        stale = GlucoseComplicationService.build(context, ComplicationType.SHORT_TEXT, s, Long.MAX_VALUE, null)!!) {
        GlucoseComplicationService.build(context, ComplicationType.SHORT_TEXT, s, now, null)!!
    }

    @Test fun `vale ate a medicao mais o prazo, e depois vira tracos`() {
        val t = timeline(snap(5))
        val entry = t.timelineEntries.single()
        assertTrue(text(entry.complicationData).startsWith("112"))
        assertEquals(now + 15 * 60_000 + 1, entry.validity.end.toEpochMilli())
        assertEquals("--", text(t.defaultComplicationData))
    }

    @Test fun `leitura ja velha ou nenhuma nao tem trecho com numero`() {
        assertTrue(timeline(snap(25)).timelineEntries.isEmpty())
        assertTrue(whileFresh(null, now, NoDataComplicationData()) { error("não devia montar") }.timelineEntries.isEmpty())
    }
}
