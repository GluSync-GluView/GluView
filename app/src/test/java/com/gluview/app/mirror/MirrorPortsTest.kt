package com.gluview.app.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Porta ocupada e senha do servidor web local. */
class MirrorPortsTest {
    @Test fun `tentativas de abrir a porta vao de 5 s a 5 min`() {
        assertEquals(listOf(5L, 10L, 20L, 40L, 80L, 160L, 300L, 300L), (0..7).map { MirrorManager.portRetryDelayMs(it) / 1000 })
        assertEquals(300_000L, MirrorManager.portRetryDelayMs(1_000))
    }

    @Test fun `senha so vale com o servidor aberto no wi-fi`() {
        val s = MirrorSettings(httpEnabled = true, httpOnWifi = false, httpSecret = "segredo12345")
        assertEquals("desligou o Wi-Fi: a senha guardada não trava mais o relógio", null, MirrorManager.httpConfigOf(s).secret)
        assertEquals("segredo12345", MirrorManager.httpConfigOf(s.copy(httpOnWifi = true)).secret)
    }

    @Test fun `so o que e do servidor web o reinicia`() {
        val s = MirrorSettings(httpEnabled = true)
        assertEquals(MirrorManager.httpConfigOf(s), MirrorManager.httpConfigOf(s.copy(sharePort = 9999, publicHost = "x", stunEnabled = false, patientName = "Ana")))
        assertNotEquals(MirrorManager.httpConfigOf(s), MirrorManager.httpConfigOf(s.copy(httpPort = 9999)))
    }
}
