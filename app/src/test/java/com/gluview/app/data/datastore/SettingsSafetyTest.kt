package com.gluview.app.data.datastore

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.gluview.app.alert.AlertType
import com.gluview.app.data.diary.DiaryBackup
import com.gluview.app.data.reminder.ReminderScheduler
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Ajustes que estragam no disco e backups com valores que calariam ou enlouqueceriam um alarme. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SettingsSafetyTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore

    @Before fun setUp() { store = ReadingStore(tmp.root) }
    @After fun tearDown() = store.close()

    /** Uma execução do app: os dois arquivos, como o AppModule monta. */
    private inner class Run {
        private val scope = CoroutineScope(Dispatchers.IO + Job())
        val copy = SettingsCopy(PreferenceDataStoreFactory.create(ReplaceFileCorruptionHandler { emptyPreferences() }, scope = scope) { saved })
        val main: DataStore<Preferences> =
            SureDataStore(PreferenceDataStoreFactory.create(ReplaceFileCorruptionHandler { copy.restore() }, scope = scope) { file })
        val prefs = AppPreferences(main, store.context)
        fun follow() = scope.launch { copy.follow(main, everyMs = 0) }
        fun stop() = runBlocking { scope.coroutineContext.job.cancelAndJoin() }
    }
    private val file get() = File(tmp.root, "ajustes.preferences_pb")
    private val saved get() = File(tmp.root, "ajustes_copy.preferences_pb")

    private fun configure() {
        val run = Run()
        runBlocking {
            run.prefs.saveThresholds(60f, 80f, 170f, 240f)
            run.prefs.saveDataSource(DataSourceType.LIBRE3.id)
            run.prefs.setAlertEnabled(GlucoseZone.LOW, AlertType.ALARM, true)
        }
        // Depois de o arquivo existir: no Windows, ler enquanto ele nasce dá erro (no Android a troca é de uma vez só).
        run.follow()
        waitUntil("a cópia") { saved.exists() && saved.length() == file.length() }
        run.stop()
    }

    private fun assertRecovered(run: Run) = runBlocking {
        assertEquals(GlucoseThresholds(60f, 80f, 170f, 240f), run.prefs.glucoseThresholds.first())
        assertEquals(DataSourceType.LIBRE3.id, run.prefs.dataSource.first())
        assertTrue(run.prefs.isAlertEnabled(GlucoseZone.LOW, AlertType.ALARM))
        assertEquals(SettingsRecovery.RESTORED, run.prefs.settingsRecovery.first())
    }

    @Test fun `arquivo estragado volta com os limites, o sensor e os alertas, e avisa ate a pessoa conferir`() {
        configure()
        file.writeBytes(ByteArray(200) { -1 })
        val run = Run()
        assertRecovered(run)
        runBlocking {
            run.prefs.saveThresholds(55f, 75f, 170f, 240f) // volta a gravar
            run.prefs.clearSettingsRecovery()
            assertNull(run.prefs.settingsRecovery.first())
        }
        run.stop()
        val next = Run()
        assertEquals(75f, runBlocking { next.prefs.lowThreshold.first() })
        assertNull(runBlocking { next.prefs.settingsRecovery.first() })
        next.stop()
    }

    @Test fun `arquivo cortado para zero bytes tambem volta`() {
        configure()
        file.writeBytes(ByteArray(0))
        val run = Run()
        run.follow()
        waitUntil("os ajustes de volta") { runBlocking { run.prefs.settingsRecovery.first() } != null }
        assertRecovered(run)
        run.stop()
    }

    @Test fun `sem copia, volta ao padrao e diz que perdeu`() = runBlocking {
        file.writeBytes(ByteArray(200) { -1 })
        val run = Run()
        assertEquals(GlucoseThresholds.DEFAULT, run.prefs.glucoseThresholds.first())
        assertEquals(SettingsRecovery.LOST, run.prefs.settingsRecovery.first())
        run.stop()
    }

    @Test fun `instalacao nova nao avisa nada`() {
        val run = Run()
        runBlocking { run.prefs.saveDataSource(DataSourceType.LIBRE3.id) }
        run.follow()
        waitUntil("a cópia") { saved.exists() }
        assertNull(runBlocking { run.prefs.settingsRecovery.first() })
        run.stop()
    }

    @Test fun `limite guardado que nunca alarmaria volta ao padrao`() = runBlocking {
        val d = GlucoseThresholds.DEFAULT
        for ((bad, good) in listOf(
            listOf(55f, 0f, 180f, 250f) to d, listOf(Float.NaN, 80f, 180f, 250f) to d.copy(low = 80f),
            listOf(55f, 70f, 1000f, 250f) to d, listOf(55f, 120f, 110f, 250f) to d, listOf(65f, 60f, 220f, 200f) to GlucoseThresholds(65f, 60f, 220f, 200f)
        )) {
            store.prefs.saveThresholds(bad[0], bad[1], bad[2], bad[3])
            assertEquals("$bad", good, store.prefs.glucoseThresholds.first())
        }
        store.prefs.saveReAlarm(true, 0)
        assertEquals(1, store.prefs.reAlarmInterval.first())
    }

    // ── Backup ──
    private suspend fun backup(vararg changes: Pair<String, Any>) =
        JSONObject(store.prefs.toJsonString()).apply { changes.forEach { (k, v) -> put(k, v) } }.toString()

    private suspend fun refused(json: String): InvalidBackup.Part? {
        val before = store.prefs.toJsonString()
        val check = runCatching { store.prefs.checkBackup(json) }.exceptionOrNull()
        val apply = runCatching { store.prefs.fromJsonString(json) }.exceptionOrNull()
        assertTrue("$check / $apply", (check == null) == (apply == null))
        if (apply != null) assertEquals("nada mudou", before, store.prefs.toJsonString())
        return (apply as? InvalidBackup)?.part
    }

    @Test fun `backup com valor que nao serve e recusado inteiro, dizendo onde`() = runBlocking {
        val limits = InvalidBackup.Part.LIMITS; val alerts = InvalidBackup.Part.ALERTS; val profile = InvalidBackup.Part.PROFILE
        for ((change, part) in listOf<Pair<Pair<String, Any>, InvalidBackup.Part>>(
            ("threshold_low" to 0) to limits, ("threshold_low" to 300) to limits, ("threshold_urgent_high" to 9000) to limits,
            ("realarm_interval" to 0) to alerts, ("predictive_minutes" to -5) to alerts, ("call_alert_delay" to 0) to alerts, ("quiet_end_hour" to 24) to alerts,
            ("profile_target_low" to 200) to profile, ("profile_wake_min" to 2000) to profile, ("therapy_profile" to "{") to profile
        )) assertEquals("$change", part, refused(backup("theme_mode" to "DARK", change)))
        assertEquals(InvalidBackup.Part.FILE, refused("{}"))
        assertNull("texto que não é JSON", refused("nada")); assertEquals("SYSTEM", store.prefs.themeMode.first())
    }

    @Test fun `backup feito na tela volta igual, tambem com os limites encostados`() = runBlocking {
        store.prefs.saveThresholds(65f, 60f, 220f, 200f)
        val json = backup("theme_mode" to "DARK")
        store.prefs.saveThresholds(55f, 70f, 180f, 250f)
        assertNull(refused(json))
        assertEquals(GlucoseThresholds(65f, 60f, 220f, 200f), store.prefs.glucoseThresholds.first()); assertEquals("DARK", store.prefs.themeMode.first())
    }

    @Test fun `diario com um item estragado nao entra pela metade`() = runBlocking {
        val db = store.db
        val diary = DiaryBackup(db.eventLogDao(), db.diaryCatalogDao(), db.reminderDao(), ReminderScheduler(store.context, db.reminderDao()), store.prefs, db)
        val entry = JSONObject().put("uuid", "e1").put("type", "insulin").put("occurredAt", 1_000L).put("updatedAt", 1L).put("value", 3.0)
        val broken = JSONObject().put("entries", JSONArray().put(entry)).put("foods", JSONArray().put(JSONObject().put("name", "sem uuid")))
        assertTrue(runCatching { diary.import(broken) }.isFailure)
        assertNull("nem o registro que estava bom", db.eventLogDao().getByUuid("e1"))
        assertEquals(1, diary.import(JSONObject().put("entries", JSONArray().put(entry))))
        assertEquals(3.0, db.eventLogDao().getByUuid("e1")!!.value, 0.0)
    }
}
