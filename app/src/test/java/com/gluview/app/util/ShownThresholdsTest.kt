package com.gluview.app.util

import android.app.Application
import com.gluview.app.domain.model.FollowedReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Carro, notificação e cabeceira de quem acompanha usam os limites do paciente, mesmo antes de o servidor responder. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShownThresholdsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `limites do paciente so no modo seguidor e so do paciente certo`() {
        val store = ReadingStore(tmp.root)
        val patient = GlucoseThresholds(60f, 80f, 160f, 220f)
        runBlocking {
            val p = store.prefs
            val own = p.shownThresholds()
            p.saveActiveFollowedPatient("ana", "Ana")
            p.saveFollowedLastReading(FollowedReading("ana", 100.0, "Flat", "→", 0, System.currentTimeMillis(), patient))
            assertEquals("conta com sensor próprio", own, p.shownThresholds())
            p.saveMyRoles(listOf("caregiver"))
            assertEquals(patient, p.shownThresholds())
            p.saveActiveFollowedPatient("rui", "Rui")
            assertEquals("do anterior não servem", own, p.shownThresholds())
            assertEquals(null, p.followedLimits(null))
        }
        store.close()
    }
}
