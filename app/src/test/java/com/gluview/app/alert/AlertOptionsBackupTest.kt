package com.gluview.app.alert

import android.app.Application
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Quem desligou os avisos novos não pode voltar a recebê-los por ter restaurado um backup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AlertOptionsBackupTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore

    @Before fun setUp() { store = ReadingStore(tmp.root) }
    @After fun tearDown() = store.close()

    private suspend fun options() = store.prefs.alertAfterSnooze.first() to store.prefs.keepLowAlarmWithoutSignal.first()

    @Test fun `os dois avisos novos vem ligados e voltam do backup como estavam`() = runBlocking {
        assertEquals(true to true, options())
        for (saved in listOf(false to false, true to false, false to true)) {
            store.prefs.saveAlertAfterSnooze(saved.first)
            store.prefs.saveKeepLowAlarmWithoutSignal(saved.second)
            val backup = store.prefs.toJsonString()
            store.prefs.saveAlertAfterSnooze(!saved.first)
            store.prefs.saveKeepLowAlarmWithoutSignal(!saved.second)
            store.prefs.fromJsonString(backup)
            assertEquals(saved, options())
        }
    }

    @Test fun `backup de versao antiga nao religa o que a pessoa desligou`() = runBlocking {
        val old = org.json.JSONObject(store.prefs.toJsonString())
            .apply { remove("alert_after_snooze"); remove("keep_low_alarm_no_signal") }.toString()
        store.prefs.saveAlertAfterSnooze(false)
        store.prefs.saveKeepLowAlarmWithoutSignal(false)
        store.prefs.fromJsonString(old)
        assertEquals(false to false, options())
    }
}
