package com.gluview.app.data.datastore

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.data.sibionics.EcoStartRequest
import com.gluview.app.data.source.DataSourceType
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
import java.io.File

/** Desistir de iniciar um GS1 Eco devolve o sensor de antes, e só enquanto o novo não começou. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EcoStartPreferencesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var p: AppPreferences

    @Before fun setUp() {
        p = AppPreferences(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "t.preferences_pb") },
            ApplicationProvider.getApplicationContext())
    }
    @After fun tearDown() = scope.cancel()

    private val eco = DataSourceType.SIBIONICS_GS1_ECO.id
    private suspend fun configured() = listOf(p.dataSource.first(), p.ecoTransmitter.first(), p.ecoMac.first(), p.ecoSensorCode.first())
    /** Como o assistente grava: primeiro os códigos, depois a fonte. */
    private suspend fun configure(transmitter: String, code: String, start: EcoStartRequest?) {
        p.saveEcoSensor(transmitter, "mac-$transmitter", code, start); p.saveDataSource(eco)
    }

    @Test fun `desistir volta ao sensor de outra marca, mesmo depois de tentar de novo`() = runBlocking {
        p.saveDataSource(DataSourceType.LIBRE3.id)
        configure("P1", "NOVO", EcoStartRequest(100))
        configure("P1", "NOVO", EcoStartRequest(100, confirmedSecs = 400, endSessionStart = 7))
        assertEquals(EcoStartRequest(100, 400, 7), p.ecoStart.first())
        assertTrue(p.ecoStartUnfinished.first())
        assertTrue(p.undoEcoStart())
        assertEquals(listOf(DataSourceType.LIBRE3.id, "", "", ""), configured())
        assertEquals(null, p.ecoStart.first())
        assertFalse("só uma vez", p.undoEcoStart())
    }

    @Test fun `depois que o sensor novo comeca nao ha o que desfazer`() = runBlocking {
        configure("P1", "ANTIGO", null)
        configure("P1", "NOVO", EcoStartRequest(100))
        p.clearEcoStart()
        assertFalse(p.undoEcoStart())
        assertEquals(listOf(eco, "P1", "mac-P1", "NOVO"), configured())
        assertEquals(null, p.ecoStart.first())
        p.expireEcoStart()
        assertEquals("nada a vencer", null, p.ecoStart.first())
    }

    @Test fun `um sensor que nunca comecou nao vira o anterior, por mais que se tente`() = runBlocking {
        configure("P1", "ANTIGO", null)
        configure("P1", "NOVO", EcoStartRequest(100, endSessionStart = 7))
        p.useEcoEndAllowed()
        assertEquals("a autorização some, e fica anotado que ela foi usada", EcoStartRequest(100, endedOld = true), p.ecoStart.first())
        configure("P1", "NOVO", EcoStartRequest(100, confirmedSecs = 300))
        assertEquals(EcoStartRequest(100, 300, endedOld = true), p.ecoStart.first())
        configure("P1", "NOVO", EcoStartRequest(100, confirmedSecs = 400, endSessionStart = 7))
        assertEquals("o antigo apareceu de novo: não tinha sido encerrado", EcoStartRequest(100, 400, 7, endedOld = false), p.ecoStart.first())
        assertTrue(p.undoEcoStart())
        assertEquals("o antigo, com o código dele", listOf(eco, "P1", "mac-P1", "ANTIGO"), configured())

        configure("P2", "OUTRO", EcoStartRequest(400))
        assertEquals("tentativa nova, sem herdar a anterior", EcoStartRequest(400), p.ecoStart.first())
    }

    @Test fun `desistir com o inicio em duvida guarda o caminho de volta`() = runBlocking {
        p.saveDataSource(DataSourceType.LIBRE3.id)
        configure("P1", "NOVO", EcoStartRequest(100, endSessionStart = 7))
        p.expireEcoStart()
        assertEquals(EcoStartRequest(100, confirmedSecs = 0), p.ecoStart.first())
        assertTrue(p.undoEcoStart())
        assertEquals(DataSourceType.LIBRE3.id, p.dataSource.first())
    }

    @Test fun `codigo corrigido - guarda desde quando reenviar`() = runBlocking {
        p.saveHcGlucoseWrittenUntil(9_000)
        p.markEcoRecalculated(5_000)
        p.markEcoRecalculated(7_000)
        assertEquals(5_000L to 5_000L, p.ecoResendFrom.first() to p.hcGlucoseWrittenUntil.first())
        p.clearEcoResend()
        assertEquals(0L, p.ecoResendFrom.first())
    }

    @Test fun `so ler ou trocar de fonte nao deixa nada a desfazer`() = runBlocking {
        p.saveDataSource(DataSourceType.LIBRE3.id)
        configure("P1", "NOVO", EcoStartRequest(100))
        configure("P1", "NOVO", null)
        assertFalse(p.ecoStartUnfinished.first())
        configure("P2", "NOVO", EcoStartRequest(100))
        p.saveDataSource(DataSourceType.GLUSYNC.id) // "parar de usar este sensor"
        assertFalse(p.undoEcoStart())
        assertEquals(DataSourceType.GLUSYNC.id, p.dataSource.first())
    }
}
