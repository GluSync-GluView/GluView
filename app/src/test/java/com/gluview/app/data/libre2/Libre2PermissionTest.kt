package com.gluview.app.data.libre2

import android.app.Application
import com.gluview.app.data.sensor.FakeRadio
import com.gluview.app.testing.ReadingStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Libre 2 sem a permissão de Bluetooth: ler o pareamento lançava exceção e o app fechava a cada vez que o serviço voltava. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Libre2PermissionTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var radio: FakeRadio
    private val mac = "AA:BB:CC:DD:EE:02"

    @Before fun setUp() { store = ReadingStore(tmp.root); radio = FakeRadio(store.context); radio.watch(mac) }
    @After fun tearDown() = store.close()

    @Test fun `sem a permissao nao conecta e nao fecha o app - com ela, conecta`() {
        val ble = Libre2BleManager(store.context, store.logger)
        radio.deny()
        ble.connect(mac)
        assertEquals(0, radio.connections(mac))
        radio.allow()
        ble.connect(mac)
        assertEquals(1, radio.connections(mac))
    }
}
