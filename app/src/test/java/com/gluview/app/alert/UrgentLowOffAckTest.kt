package com.gluview.app.alert

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.screen.home.PatientHomeContent
import com.gluview.app.ui.theme.GluViewTheme
import com.gluview.app.visualaudit.Scenarios
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** "Estou ciente" da urgente baixa sem alerta: fica gravado, e cai quando o alerta é religado. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR")
class UrgentLowOffAckTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefs: AppPreferences

    @Before fun setUp() {
        prefs = AppPreferences(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "teste.preferences_pb") }, context)
    }

    @After fun tearDown() = scope.cancel()

    private suspend fun acknowledged() = prefs.urgentLowOffAcknowledged.first()

    private suspend fun turnOffAndAcknowledge() {
        AlarmHealth.PHONE_ALERT_TYPES.forEach { prefs.setAlertEnabled(GlucoseZone.URGENT_LOW, it, false) }
        prefs.acknowledgeUrgentLowOff()
    }

    @Test fun `religar qualquer alerta da urgente baixa desfaz a ciencia`() = runBlocking {
        assertFalse("começa sem ciência", acknowledged())
        for (type in AlarmHealth.PHONE_ALERT_TYPES) {
            turnOffAndAcknowledge()
            assertTrue(acknowledged())
            prefs.setAlertEnabled(GlucoseZone.URGENT_LOW, type, true)
            assertFalse("$type religado", acknowledged())
        }
    }

    @Test fun `mexer no que nao religa a urgente baixa mantem a ciencia`() = runBlocking {
        turnOffAndAcknowledge()
        prefs.setAlertEnabled(GlucoseZone.LOW, AlertType.ALARM, true)
        prefs.setAlertEnabled(GlucoseZone.URGENT_LOW, AlertType.PUSHOVER, true)
        prefs.setAlertEnabled(GlucoseZone.URGENT_LOW, AlertType.DND_VIBRATE, true)
        prefs.setAlertEnabled(GlucoseZone.URGENT_LOW, AlertType.ALARM, false)
        assertTrue(acknowledged())
    }

    @Test fun `a ciencia nao vai no backup e restaurar alertas a desfaz`() = runBlocking {
        turnOffAndAcknowledge()
        val backup = prefs.toJsonString()
        assertFalse("urgent_low_off_ack" in backup)
        prefs.fromJsonString(backup)
        assertFalse(acknowledged())
    }

    private fun showHome(issue: AlarmIssue, onAcknowledge: (AlarmIssue) -> Unit) = compose.setContent {
        GluViewTheme {
            PatientHomeContent(Scenarios.homeScenarios.getValue("normal_sensor")(true).copy(alarmIssue = issue),
                {}, {}, {}, {}, {}, onAcknowledgeAlarmIssue = onAcknowledge)
        }
    }

    @Test fun `o botao da Home avisa qual problema recebeu ciencia`() {
        val got = mutableListOf<AlarmIssue>()
        showHome(AlarmIssue.URGENT_LOW_OFF) { got += it }
        compose.onNodeWithText(context.getString(R.string.alarm_health_acknowledge)).performClick()
        assertEquals(listOf(AlarmIssue.URGENT_LOW_OFF), got)
    }

    @Test fun `bloqueio do Android nao oferece ciencia`() {
        showHome(AlarmIssue.NOTIFICATIONS_OFF) {}
        compose.onAllNodesWithText(context.getString(R.string.alarm_health_see_alerts)).assertCountEquals(1)
        compose.onAllNodesWithText(context.getString(R.string.alarm_health_acknowledge)).assertCountEquals(0)
    }

    /** Com fonte grande o 2º botão vai para a linha de baixo: o cartão precisa crescer, não cortar. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // sem isto o texto não tem largura de verdade e nunca quebra
    @Test fun `com fonte em 200 por cento os dois botoes aparecem inteiros`() {
        compose.setContent {
            GluViewTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    Box(Modifier.width(300.dp)) {
                        GluCallout("Aviso", title = "Título", actionLabel = "Ver alertas", onAction = {},
                            secondaryLabel = "Estou ciente", onSecondary = {})
                    }
                }
            }
        }
        val first = compose.onNodeWithText("Ver alertas").getUnclippedBoundsInRoot()
        val second = compose.onNodeWithText("Estou ciente")
        val whole = second.getUnclippedBoundsInRoot()
        assertTrue("o teste só vale com quebra de linha", whole.top >= first.bottom)
        val visible = second.getBoundsInRoot()
        assertTrue("botão cortado: ${visible.height} de ${whole.height}", visible.height >= whole.height - 1.dp)
    }
}
