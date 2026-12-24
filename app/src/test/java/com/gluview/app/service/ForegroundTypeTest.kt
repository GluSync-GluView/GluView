package com.gluview.app.service

import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** No Android 15+ o serviço nunca pode depender do tipo `dataSync`, que para depois de 6 h por dia. */
class ForegroundTypeTest {
    @Test fun `do Android 14 em diante nenhum caminho usa o tipo com limite`() {
        for (sdk in 34..36) for (local in listOf(true, false)) for (bt in listOf(true, false)) {
            assertFalse("sdk $sdk local $local bt $bt", ForegroundType.of(sdk, local, bt) == FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            assertFalse(FOREGROUND_SERVICE_TYPE_DATA_SYNC in ForegroundType.fallbacks(sdk, bt))
        }
    }

    @Test fun `sensor por Bluetooth usa o tipo de aparelho conectado`() {
        for (sdk in 29..36) assertEquals(FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, ForegroundType.of(sdk, localSensor = true, bluetoothAllowed = true))
        // Sem a permissão de Bluetooth o Android recusaria esse tipo.
        assertEquals(FOREGROUND_SERVICE_TYPE_SPECIAL_USE, ForegroundType.of(35, localSensor = true, bluetoothAllowed = false))
        assertEquals(listOf(FOREGROUND_SERVICE_TYPE_SPECIAL_USE), ForegroundType.fallbacks(35, bluetoothAllowed = false))
    }

    @Test fun `antes do Android 14 continua o de sempre`() {
        for (sdk in 29..33) assertEquals(FOREGROUND_SERVICE_TYPE_DATA_SYNC, ForegroundType.of(sdk, localSensor = false, bluetoothAllowed = true))
    }

    /** Sem a permissão, o tipo ou a justificativa no manifesto, o Android derruba o app ao subir o serviço. */
    @Test fun `manifesto declara o tipo novo`() {
        val xml = File("src/main/AndroidManifest.xml").readText()
        assertTrue(xml.contains("android.permission.FOREGROUND_SERVICE_SPECIAL_USE"))
        assertTrue(xml.contains("PROPERTY_SPECIAL_USE_FGS_SUBTYPE"))
        assertTrue(Regex("""foregroundServiceType="[^"]*specialUse""").containsMatchIn(xml))
    }
}
