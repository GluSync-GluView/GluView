package com.gluview.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** Garmin e Zepp OS pedem o /watch.json de dentro do celular e não têm onde guardar a senha do Wi-Fi. */
class LocalHttpServerWatchTest {
    private val now = 1_800_000_000_000L
    private val data = object : LocalHttpServer.DataSource {
        override fun readings(count: Int, sinceMs: Long?) = listOf(MirrorReading(now, 100.0, "Flat"))
        override fun thresholds() = MirrorThresholds()
        override fun unit() = "MG_DL"
    }
    private val server = LocalHttpServer(0, localOnly = false, secret = "segredo12345", data = data) { now }
    private fun status(path: String, fromDevice: Boolean, vararg h: Pair<String, String>) =
        server.route("GET", path, mapOf("host" to "127.0.0.1:17580") + h, fromDevice).status

    @Test fun `com senha ligada o relogio deste celular continua lendo`() {
        assertEquals(200, status("/watch.json?app=garmin", fromDevice = true))
        assertEquals("de outro aparelho, só com a senha", 401, status("/watch.json", fromDevice = false))
        assertEquals("os outros endereços pedem a senha", 401, status("/sgv.json", fromDevice = true))
    }

    @Test fun `pagina web aberta no celular nao se passa por relogio`() {
        assertEquals(401, status("/watch.json", fromDevice = true, "origin" to "https://exemplo.com"))
        assertEquals(401, status("/watch.json", fromDevice = true, "sec-fetch-site" to "cross-site"))
        assertEquals(401, status("/watch.json", fromDevice = true, "host" to "exemplo.com"))
        assertEquals(200, status("/watch.json", fromDevice = true, "origin" to "https://exemplo.com", "api-secret" to "segredo12345"))
    }

    @Test fun `so redes privadas`() {
        fun private(ip: String) = server.isPrivateNetwork(InetAddress.getByName(ip))
        listOf("127.0.0.1", "192.168.0.31", "10.1.2.3", "172.16.0.9", "169.254.1.1", "100.101.102.103", "::1", "fe80::1", "fd00::5")
            .forEach { assertTrue(it, private(it)) }
        listOf("8.8.8.8", "200.147.3.157", "100.63.0.1", "100.128.0.1", "2804:14c::1").forEach { assertFalse(it, private(it)) }
    }
}
