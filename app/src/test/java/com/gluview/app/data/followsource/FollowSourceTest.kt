package com.gluview.app.data.followsource

import com.gluview.app.bedside.BedsideConfig
import com.gluview.app.data.ownnightscout.FakeNightscoutServer
import com.gluview.app.data.ownnightscout.OwnNsAuth
import com.gluview.app.data.ownnightscout.OwnNsNetIssue
import com.gluview.app.data.ownnightscout.OwnNsPayload
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Fonte direta da cabeceira: endereço, leitura das respostas e a conexão restrita à rede de casa. */
class FollowSourceTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L

    // ── Endereço ──
    private fun ok(raw: String, kind: FollowKind = FollowKind.JUGGLUCO) = (FollowUrl.check(raw, kind) as FollowUrl.Check.Ok).url

    @Test fun enderecoDeCasa_ganhaHttpEAPorta() {
        assertEquals("http://192.168.0.20:17580", ok("192.168.0.20"))
        assertEquals("http://192.168.0.20:17580", ok(" http://192.168.0.20/sgv.json ").substringBefore("/sgv"))
        assertEquals("http://10.0.0.5:8080", ok("10.0.0.5:8080", FollowKind.XDRIP))
        assertEquals("http://192.168.0.9", ok("192.168.0.9", FollowKind.NIGHTSCOUT))
        assertEquals("http://raspberrypi:1337", ok("raspberrypi:1337", FollowKind.NIGHTSCOUT))
    }

    @Test fun internet_soComHttps() {
        assertEquals("https://ana.example.com", ok("ana.example.com", FollowKind.NIGHTSCOUT))
        assertEquals("https://ana.example.com", ok("https://ana.example.com/api/v1/entries", FollowKind.NIGHTSCOUT))
        for (u in listOf("http://ana.example.com", "http://8.8.8.8", "http://172.32.0.1", "http://192.169.0.1", "http://11.0.0.1:17580"))
            assertEquals(u, FollowUrl.Check.PublicHttp, FollowUrl.check(u, FollowKind.NIGHTSCOUT))
        for (u in listOf("", "   ", "ftp://192.168.0.1", "http://", "não é endereço"))
            assertEquals(u, FollowUrl.Check.Invalid, FollowUrl.check(u, FollowKind.NIGHTSCOUT))
    }

    // ── Leituras ──
    private fun e(sgv: Any, at: Long, extra: String = "") = """{"type":"sgv","sgv":$sgv,"date":$at,"direction":"Flat"$extra}"""
    private fun parse(vararg e: String) = FollowEntries.parse(e.joinToString(",", "[", "]"), now)!!

    @Test fun ordena_eTiraRepetidas() {
        val p = parse(e(100, now - 10 * min), e(110, now - 5 * min), e(110, now - 5 * min), e(120, now))
        assertEquals(listOf(120.0, 110.0, 100.0), p.entries.map { it.sgvMgDl })
        assertEquals(10, FollowEntries.delta(p.entries))
        assertNull("buraco grande não tem variação", FollowEntries.delta(parse(e(100, now - 30 * min), e(120, now)).entries))
    }

    @Test fun horaNoFuturo_eRecusada() {
        val p = parse(e(120, now + 60 * min))
        assertEquals(0, p.entries.size)
        assertEquals(1, p.future)
        assertEquals("pequena diferença entre relógios passa", 1, parse(e(120, now + 2 * min)).entries.size)
    }

    @Test fun mmolEOutrosValoresImpossiveis_naoViramGlicemia() {
        // A API do Nightscout é sempre em mg/dL. 6.4 ou 22 seriam mmol/L (ou código do sensor): nunca "22 mg/dL".
        assertEquals(0, parse(e(6.4, now), e(22, now - min), e(0, now - 2 * min), e(900, now - 3 * min)).entries.size)
        assertEquals("units_hint só diz como mostrar", 115.0, parse(e(115, now, ""","units_hint":"mmol"""")).entries.single().sgvMgDl, 0.0)
    }

    @Test fun formatosQueNaoServem() {
        assertNull(FollowEntries.parse("<html>", now))
        assertNull(FollowEntries.parse("""{"status":"ok"}""", now))
        assertEquals(0, FollowEntries.parse("[]", now)!!.entries.size)
        // Sem `date` em ms, usa o texto; em segundos, ignora.
        val iso = java.time.Instant.ofEpochMilli(now - min).toString()
        assertEquals(now - min, parse("""{"sgv":99,"dateString":"$iso"}""").entries.single().epochMs)
        assertEquals(0, parse("""{"sgv":99,"date":${now / 1000}}""").entries.size)
        assertEquals("medição de dedo não entra", 0, parse("""{"type":"mbg","mbg":99,"sgv":99,"date":$now}""").entries.size)
    }

    // ── Rede ──
    private val client = FollowSourceClient(https = { error("não deveria usar https") },
        lan = { r -> LanHttp.get(r.url.toString(), r.headers.map { it.first to it.second }).let { it.code to it.body } })

    private fun addReadings(s: FakeNightscoutServer, vararg v: Pair<Int, Long>) = v.forEach { (sgv, at) ->
        s.entries["$at"] = OwnNsPayload.entry(at, sgv.toDouble(), "Flat")
    }

    /** Servidor de uma resposta só, com o texto cru que o teste quiser. */
    private fun raw(response: String, test: (String, () -> String) -> Unit) = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { ss ->
        var request = ""
        val t = thread(isDaemon = true) {
            runCatching { while (true) ss.accept().use { s ->
                val input = s.getInputStream().bufferedReader(); val sb = StringBuilder()
                while (true) { val l = input.readLine() ?: break; if (l.isEmpty()) break; sb.appendLine(l) }
                request += sb; s.getOutputStream().apply { write(response.toByteArray()); flush() }
            } }
        }
        test("http://127.0.0.1:${ss.localPort}") { request }
        t.interrupt()
    }

    @Test fun leDoJugglucoComSenha_ePedePelaRotaDele() {
        val body = "[${e(140, now)}]"
        raw("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n\r\n$body") { url, seen ->
            val r = runBlocking { client.fetch(FollowSettings(FollowKind.JUGGLUCO, url, OwnNsAuth.TOKEN, "segredo"), 3, now) }
            assertEquals(140.0, (r as FollowResult.Ok).entries.single().sgvMgDl, 0.0)
            assertTrue(seen(), seen().startsWith("GET /sgv.json?count=3 HTTP/1.1"))
            assertTrue("senha só como hash", seen().contains("api-secret: " + OwnNsPayload.sha1Hex("segredo")))
            assertFalse(seen().contains("segredo"))
        }
    }

    @Test fun respostaEmBlocos_eSemTamanho() {
        val a = "[${e(150, now)}"; val b = "]"
        raw("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n${a.length.toString(16)}\r\n$a\r\n1\r\n$b\r\n0\r\n\r\n") { url, _ ->
            assertEquals(a + b, LanHttp.get(url).body)
        }
        raw("HTTP/1.0 200 OK\r\n\r\n[]") { url, _ -> assertEquals("[]", LanHttp.get(url).body) }
    }

    @Test fun erros_viramMotivos() {
        fun of(response: String): FollowResult {
            var r: FollowResult? = null
            raw(response) { url, _ -> r = runBlocking { client.fetch(FollowSettings(FollowKind.XDRIP, url), 3, now) } }
            return r!!
        }
        assertEquals(FollowResult.Denied, of("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n"))
        assertEquals(FollowResult.Http(404), of("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n"))
        // Redirecionamento não é seguido: a senha não vai para outro servidor.
        assertEquals(FollowResult.Http(302), of("HTTP/1.1 302 Found\r\nLocation: http://example.com/\r\nContent-Length: 0\r\n\r\n"))
        assertEquals(FollowResult.NotGlucose, of("HTTP/1.1 200 OK\r\nContent-Length: 6\r\n\r\n<html>"))
        assertEquals(FollowResult.Empty, of("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n[]"))
        val future = "[${e(100, now + 90 * min)}]"
        assertEquals(FollowResult.Clock, of("HTTP/1.1 200 OK\r\nContent-Length: ${future.length}\r\n\r\n$future"))
        assertTrue(of("isto não é http\r\n\r\n") is FollowResult.Unreachable)
        val closed = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertEquals(FollowResult.Unreachable(OwnNsNetIssue.REFUSED),
            runBlocking { client.fetch(FollowSettings(FollowKind.XDRIP, "http://127.0.0.1:$closed"), 3, now) })
    }

    @Test fun nomeQueLevaParaForaDeCasa_naoConecta() {
        try {
            LanHttp.get("http://tv.local/sgv.json", resolve = { listOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) })
            fail("conectou num endereço público")
        } catch (e: PublicAddressException) { }
        assertTrue(FollowUrl.isPrivate(InetAddress.getByName("fd00::1")))
        assertFalse(FollowUrl.isPrivate(InetAddress.getByName("2001:4860:4860::8888")))
    }

    @Test fun respostaGrandeDemais_eCortada() = raw("HTTP/1.1 200 OK\r\nContent-Length: 50000000\r\n\r\n[") { url, _ ->
        assertTrue(runBlocking { client.fetch(FollowSettings(FollowKind.XDRIP, url), 3, now) } is FollowResult.Unreachable)
    }

    // ── Consulta contínua ──
    @Test fun consultaJunta_guardaOQueTinha_eDizQuandoCaiu() = runBlocking {
        var clock = now
        val asked = mutableListOf<Int>()
        var answer: FollowResult = FollowResult.Ok(listOf(FollowEntry(now - 5 * min, 100.0, "Flat"), FollowEntry(now - 200 * min, 90.0, "Flat")))
        val feed = FollowFeed({ _, n -> asked += n; answer }, 180 * min) { clock }
        val s = FollowSettings(FollowKind.XDRIP, "http://127.0.0.1:1")
        feed.step(s)
        assertEquals("fora da janela do gráfico sai", 1, feed.state.value.entries.size)
        clock += min; answer = FollowResult.Ok(listOf(FollowEntry(now, 104.0, "Flat"), FollowEntry(now - 5 * min, 100.0, "Flat"))); feed.step(s)
        assertEquals(listOf(104.0, 100.0), feed.state.value.entries.map { it.sgvMgDl })
        assertEquals("a janela inteira só na primeira vez", listOf(FollowFeed.FULL_COUNT, FollowFeed.TAIL_COUNT), asked)
        clock += min; answer = FollowResult.Unreachable(OwnNsNetIssue.TIMEOUT); feed.step(s)
        assertEquals("a última leitura fica, com a hora dela", 2, feed.state.value.entries.size)
        assertFalse(feed.state.value.isDown(clock, now, 2 * min))
        assertTrue(feed.state.value.isDown(clock + 2 * min, now, 2 * min))
        answer = FollowResult.Empty; feed.step(s)
        assertFalse("respondeu: não é queda de conexão", feed.state.value.isDown(clock + 60 * min, now, 2 * min))
    }

    // ── Guardar ──
    @Test fun ajuste_vaiEVolta_semMostrarASenha() {
        val s = FollowSettings(FollowKind.NIGHTSCOUT, "https://ana.example.com", OwnNsAuth.TOKEN, "tok-123", "Ana")
        assertEquals(s, FollowSettings.decode(s.encode()))
        assertFalse(s.toString().contains("tok-123"))
        assertNull(FollowSettings.decode(null)); assertNull(FollowSettings.decode("lixo"))
        assertNull("endereço adulterado", FollowSettings.decode(s.encode().replace("https:", "http:")))
        val c = BedsideConfig(source = BedsideConfig.SOURCE_DIRECT)
        assertEquals(c, BedsideConfig.decode(c.encode()))
    }
}
