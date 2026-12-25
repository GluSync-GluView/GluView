package com.gluview.app.data.sensor

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SensorLinkTest {
    @get:Rule val tmp = TemporaryFolder()
    private val min = 60_000L

    @Test fun `segue tentando depois do aviso, que sai uma vez so`() = runTest {
        val at = mutableListOf<Long>(); val warned = mutableListOf<Long>()
        val job = launch { retryUntilConnected(listOf(1 * min, 5 * min), 10 * min, { warned += currentTime / min }) { at += currentTime / min; false } }
        testScheduler.advanceTimeBy(47 * min)
        assertEquals(listOf(1L, 6L, 16L, 26L, 36L, 46L), at)
        assertEquals(listOf(6L), warned)
        job.cancel()
    }

    @Test fun `conectou, para de tentar e nao avisa`() = runTest {
        var tries = 0
        retryUntilConnected(listOf(min, min), min, { error("não devia avisar") }) { n -> tries = n; n == 2 }
        assertEquals(2, tries); assertEquals(2 * min, currentTime)
    }

    @Test fun `sem permissao de Bluetooth nao fecha o app`() {
        val store = ReadingStore(tmp.root)
        assertNull(openGatt(store.logger, "TESTE") { throw SecurityException("BLUETOOTH_CONNECT") })
        assertNull(openGatt(store.logger, "TESTE") { null })
        store.close()
    }

    @Test fun `radio desligado e religado avisa quem esta usando`() {
        val store = ReadingStore(tmp.root)
        val seen = mutableListOf<String>()
        watchBluetoothRadio(store.context, store.logger, "TESTE", { seen += "off" }, { seen += "on" })
        for (s in listOf(BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_ON, BluetoothAdapter.STATE_ON))
            store.context.sendBroadcast(Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, s))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(listOf("off", "off", "on"), seen)
        store.close()
    }
}
