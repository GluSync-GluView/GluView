package com.gluview.mirror

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket

/** Sem senha, um site aberto no navegador do celular não lê a glicemia; relógios e apps seguem lendo. */
class LocalHttpServerWebPageTest {
    private val data = object : LocalHttpServer.DataSource {
        override fun readings(count: Int, sinceMs: Long?) = listOf(MirrorReading(System.currentTimeMillis(), 123.0, "Flat"))
        override fun thresholds() = MirrorThresholds(60.0, 75.0, 170.0, 240.0)
        override fun unit() = "MG_DL"
    }
    private val open = LocalHttpServer(0, localOnly = true, secret = null, data = data)
    private val closed = LocalHttpServer(0, localOnly = false, secret = "segredo12345", data = data)

    @After fun tearDown() { open.stop(); closed.stop() }

    private fun LocalHttpServer.code(vararg headers: Pair<String, String>, target: String = "/sgv.json") = route("GET", target, mapOf(*headers)).status

    @Test fun `relogio, app e pessoa que digitou o endereco leem`() {
        assertEquals(200, open.code())
        for (h in listOf("127.0.0.1:17580", "127.0.0.1", "localhost:17580", "LOCALHOST", "[::1]:17580")) assertEquals(h, 200, open.code("host" to h))
        assertEquals(200, open.code("host" to "127.0.0.1:17580", "sec-fetch-site" to "none"))
        assertEquals(200, open.code("host" to "127.0.0.1:17580", "sec-fetch-site" to "same-origin", "origin" to "http://127.0.0.1:17580"))
    }

    @Test fun `pagina de outro site nao le`() {
        assertEquals(403, open.code("host" to "127.0.0.1:17580", "sec-fetch-site" to "cross-site"))
        assertEquals(403, open.code("host" to "127.0.0.1:17580", "origin" to "https://site.example"))
        assertEquals(403, open.code("host" to "127.0.0.1:17580", "origin" to "https://127.0.0.1.site.example"))
        // O site aponta o próprio nome para 127.0.0.1.
        assertEquals(403, open.code("host" to "site.example:17580"))
        assertEquals(403, open.code("host" to "localhost.site.example"))
    }

    @Test fun `com senha vale a senha, de onde vier`() {
        assertEquals(401, closed.code("host" to "192.168.0.5:17580"))
        assertEquals(200, closed.code("host" to "192.168.0.5:17580", "api-secret" to "segredo12345", "origin" to "https://site.example"))
    }

    @Test fun `so a resposta com senha pode ser lida por uma pagina`() {
        fun raw(s: LocalHttpServer, target: String): String {
            s.start()
            return Socket(InetAddress.getLoopbackAddress(), s.boundPort).use {
                it.getOutputStream().write("GET $target HTTP/1.1\r\nHost: 127.0.0.1:${s.boundPort}\r\n\r\n".toByteArray())
                it.getInputStream().readBytes().toString(Charsets.UTF_8)
            }
        }
        raw(open, "/sgv.json").let { assertTrue(it, it.startsWith("HTTP/1.1 200")); assertFalse("Access-Control" in it) }
        raw(closed, "/sgv.json?token=segredo12345").let { assertTrue(it, it.startsWith("HTTP/1.1 200")); assertTrue("Access-Control-Allow-Origin: *" in it) }
    }
}
