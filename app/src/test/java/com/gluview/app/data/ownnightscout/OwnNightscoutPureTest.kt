package com.gluview.app.data.ownnightscout

import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.local.entity.OwnNsTreatmentEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plano 27, E5 — a parte pura do Nightscout próprio (endereço, autenticação, formato, fila, diário). */
class OwnNightscoutPureTest {

    // ── Endereço ──
    @Test fun `endereco vira a raiz https sem barra rota consulta nem porta padrao`() {
        assertEquals("https://meu.herokuapp.com", OwnNsUrl.normalize("meu.herokuapp.com"))
        assertEquals("https://meu.herokuapp.com", OwnNsUrl.normalize("  https://Meu.HerokuApp.com/  "))
        assertEquals("https://meu.herokuapp.com", OwnNsUrl.normalize("https://meu.herokuapp.com:443/api/v1/entries.json?count=5"))
        assertEquals("https://ns.exemplo.com/sub", OwnNsUrl.normalize("https://ns.exemplo.com/sub/api/v1"))
        assertEquals("https://ns.exemplo.com:8443", OwnNsUrl.normalize("https://ns.exemplo.com:8443/#/"))
        assertEquals("http://192.168.0.10:1337", OwnNsUrl.normalize("http://192.168.0.10:1337/"))
        assertEquals("https://ns.exemplo.com", OwnNsUrl.normalize("https://token-abc@ns.exemplo.com/?token=x"))
    }

    @Test fun `endereco invalido ou de outro protocolo da null`() {
        assertNull(OwnNsUrl.normalize(""))
        assertNull(OwnNsUrl.normalize("   "))
        assertNull(OwnNsUrl.normalize("ftp://ns.exemplo.com"))
        assertNull(OwnNsUrl.normalize("https://"))
        assertNull(OwnNsUrl.normalize("ns exemplo com"))
    }

    @Test fun `so https conta como seguro e mesmo servidor compara normalizado`() {
        assertTrue(OwnNsUrl.isSecure("https://a.com"))
        assertFalse(OwnNsUrl.isSecure("http://a.com"))
        assertTrue(OwnNsUrl.sameServer("A.com/", "https://a.com/api/v1/"))
        assertFalse(OwnNsUrl.sameServer("a.com", "b.com"))
        assertFalse(OwnNsUrl.sameServer("", ""))
    }

    @Test fun `origem compara so esquema host e porta`() {
        assertEquals("https://glusync.onrender.com", OwnNsUrl.origin("https://glusync.onrender.com/api/glusync/v1/"))
        assertEquals("https://ns.exemplo.com:8443", OwnNsUrl.origin("ns.exemplo.com:8443/sub"))
        assertNull(OwnNsUrl.origin(""))
    }

    @Test fun `token colado na URL e reconhecido`() {
        assertEquals("app-1a2b3c4d5e6f7a8b", OwnNsUrl.tokenIn("https://ns.exemplo.com/?token=app-1a2b3c4d5e6f7a8b"))
        assertEquals("a b", OwnNsUrl.tokenIn("ns.exemplo.com/?x=1&token=a%20b"))
        assertNull(OwnNsUrl.tokenIn("https://ns.exemplo.com/"))
        assertNull(OwnNsUrl.tokenIn("https://ns.exemplo.com/?token="))
    }

    // ── Autenticação e chamadas ──
    @Test fun `api-secret e o SHA-1 hex minusculo do segredo sem espacos`() {
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", OwnNsPayload.sha1Hex("abc"))
        assertEquals("621af2e218d67866f2d0e4fbf87a202e3c8ce0e1", OwnNsPayload.sha1Hex(" minhasenhanightscout \n"))
    }

    @Test fun `segredo vai no cabecalho e nunca na URL`() {
        val req = OwnNsRequests.build(OwnNsConfig("https://ns.exemplo.com", OwnNsAuth.SECRET, "minhasenhanightscout"),
            "POST", "/api/v1/entries", "[]")
        assertEquals("621af2e218d67866f2d0e4fbf87a202e3c8ce0e1", req.header("api-secret"))
        assertEquals("https://ns.exemplo.com/api/v1/entries", req.url.toString())
        assertFalse(req.url.toString().contains("minhasenha"))
        assertEquals("POST", req.method)
    }

    @Test fun `token vai na consulta e sem cabecalho api-secret`() {
        val req = OwnNsRequests.build(OwnNsConfig("https://ns.exemplo.com", OwnNsAuth.TOKEN, " app-123 "),
            "GET", "/api/v1/treatments.json", query = listOf("find[identifier]" to "u-1", "count" to "1"))
        assertNull(req.header("api-secret"))
        assertEquals("app-123", req.url.queryParameter("token"))
        assertEquals("u-1", req.url.queryParameter("find[identifier]"))
        assertEquals("1", req.url.queryParameter("count"))
    }

    // ── Formato ──
    @Test fun `entrada sgv tem os campos do Nightscout e device GluView`() {
        val o = OwnNsPayload.entry(1_733_300_000_000L, 123.6, "FortyFiveUp")
        assertEquals("sgv", o.getString("type"))
        assertEquals(124, o.getInt("sgv"))
        assertEquals(1_733_300_000_000L, o.getLong("date"))
        assertEquals("2024-12-04T08:13:20Z", o.getString("dateString"))
        assertEquals("FortyFiveUp", o.getString("direction"))
        assertEquals("GluView", o.getString("device"))
        assertEquals("NONE", OwnNsPayload.entry(1L, 100.0, "").getString("direction"))
    }

    @Test fun `id do POST vem de lista ou objeto`() {
        assertEquals("abc", OwnNsPayload.firstId("""[{"_id":"abc","sgv":1}]"""))
        assertEquals("def", OwnNsPayload.firstId("""{"_id":"def"}"""))
        assertNull(OwnNsPayload.firstId("[]"))
        assertNull(OwnNsPayload.firstId("{}"))
        assertNull(OwnNsPayload.firstId("OK"))
        assertNull(OwnNsPayload.firstId(null))
    }

    @Test fun `busca por identifier so aceita o documento do proprio registro`() {
        val raw = """[{"_id":"a","identifier":"outro"},{"_id":"b","gluview":{"uuid":"meu"}},{"_id":"c","identifier":"meu"}]"""
        assertEquals("b", OwnNsPayload.idForIdentifier(raw, "meu"))
        assertNull(OwnNsPayload.idForIdentifier("""[{"_id":"a","identifier":"outro"}]""", "meu"))
        assertNull(OwnNsPayload.idForIdentifier("[]", "meu"))
        assertNull(OwnNsPayload.idForIdentifier("""{"erro":"x"}""", "meu"))
    }

    @Test fun `status json reconhece Nightscout e usa o titulo do site`() {
        val cgm = """{"status":"ok","name":"nightscout","version":"15.0.2","serverTime":"2026-12-04T10:00:00.000Z",
            "apiEnabled":true,"settings":{"customTitle":"Felipe NS"}}"""
        assertEquals(OwnNsPayload.ServerInfo("Felipe NS", "15.0.2"), OwnNsPayload.status(cgm))
        assertEquals(OwnNsPayload.ServerInfo("nightscout", "14.2.6"), OwnNsPayload.status("""{"name":"nightscout","version":"14.2.6"}"""))
        assertNull(OwnNsPayload.status("<html>Application error</html>"))
        assertNull(OwnNsPayload.status("""{"foo":1}"""))
    }

    @Test fun `verifyauth nos formatos novo e antigo`() {
        assertEquals(OwnNsPayload.Access.WRITE, OwnNsPayload.access(
            """{"status":200,"message":{"canRead":true,"canWrite":true,"isAdmin":true,"message":"OK","rolefound":"FOUND","permissions":"ROLE"}}"""))
        assertEquals(OwnNsPayload.Access.DENIED, OwnNsPayload.access(
            """{"status":200,"message":{"canRead":true,"canWrite":false,"isAdmin":false,"message":"UNAUTHORIZED","rolefound":"NOTFOUND","permissions":"DEFAULT"}}"""))
        assertEquals(OwnNsPayload.Access.READ_ONLY, OwnNsPayload.access(
            """{"status":200,"message":{"canRead":true,"canWrite":false,"isAdmin":false,"message":"OK","rolefound":"FOUND","permissions":"ROLE"}}"""))
        assertEquals(OwnNsPayload.Access.WRITE, OwnNsPayload.access("""{"status":200,"message":"OK"}"""))
        assertEquals(OwnNsPayload.Access.DENIED, OwnNsPayload.access("""{"status":401,"message":"UNAUTHORIZED"}"""))
        assertEquals(OwnNsPayload.Access.UNKNOWN, OwnNsPayload.access("nada"))
    }

    // ── Fila da glicemia ──
    private fun row(ms: Long, sgv: Double = 120.0) = OwnNsReadingQueue.Row(ms, sgv, "Flat")

    @Test fun `fila pega so depois do cursor dentro de 24 h sem codigos abaixo de 39 e sem repetidos`() {
        val now = 100L * 3_600_000
        val cursor = now - 3_600_000
        val rows = listOf(row(cursor - 1), row(cursor), row(cursor + 2), row(cursor + 1), row(cursor + 2),
            row(cursor + 3, 38.0), row(now), row(now + 1))
        assertEquals(listOf(cursor + 1, cursor + 2, now), OwnNsReadingQueue.pending(rows, cursor, now).map { it.dateMs })
    }

    @Test fun `cursor zerado olha so 24 h para tras`() {
        val now = 200L * 3_600_000
        assertEquals(now - OwnNsReadingQueue.WINDOW_MS, OwnNsReadingQueue.fromMs(0L, now))
        val rows = listOf(row(now - OwnNsReadingQueue.WINDOW_MS - 1), row(now - OwnNsReadingQueue.WINDOW_MS), row(now - 5))
        assertEquals(2, OwnNsReadingQueue.pending(rows, 0L, now).size)
    }

    @Test fun `lotes de 100 ate 300 por rodada`() {
        val p = (1..350).map { row(it.toLong()) }
        val b = OwnNsReadingQueue.batches(p)
        assertEquals(listOf(100, 100, 100), b.map { it.size })
        assertEquals(300L, b.last().last().dateMs)
        val json = OwnNsPayload.entries(b[0])
        assertEquals(100, json.length())
        assertEquals(1L, json.getJSONObject(0).getLong("date"))
    }

    // ── Diário ──
    private fun entry(uuid: String, at: Long, updated: Long = at) =
        EventLogEntity(occurredAt = at, type = "meal", value = 30.0, uuid = uuid, updatedAt = updated, ownerEmail = "a@b.c")

    private fun link(uuid: String, sent: Long, id: String? = "id-$uuid") = OwnNsTreatmentEntity(uuid, id, sent, sent)

    @Test fun `diario cria o novo recria o editado e apaga o que sumiu`() {
        val live = listOf(entry("novo", 300), entry("igual", 100), entry("editado", 200, updated = 250))
        val links = listOf(link("igual", 100), link("editado", 200), link("apagado", 50))
        val plan = OwnNsDiaryPlanner.plan(live, links, isAlive = { false })
        assertEquals(3, plan.size)
        assertEquals("apagado", (plan[0] as OwnNsDiaryPlanner.Action.Remove).link.uuid)
        val replace = plan[1] as OwnNsDiaryPlanner.Action.Replace
        assertEquals("editado", replace.entry.uuid)
        assertEquals("id-editado", replace.link.nsId)
        assertEquals("novo", (plan[2] as OwnNsDiaryPlanner.Action.Create).entry.uuid)
    }

    @Test fun `registro ligado mais antigo que a janela mas vivo nao e apagado`() {
        val plan = OwnNsDiaryPlanner.plan(emptyList(), listOf(link("antigo", 1), link("sumiu", 2)), isAlive = { it == "antigo" })
        assertEquals(listOf("sumiu"), plan.map { (it as OwnNsDiaryPlanner.Action.Remove).link.uuid })
    }

    @Test fun `diario respeita o limite por rodada e nada a fazer quando tudo foi`() {
        val many = (1..250).map { entry("u$it", it.toLong()) }
        assertEquals(OwnNsDiaryPlanner.MAX_ACTIONS, OwnNsDiaryPlanner.plan(many, emptyList(), { false }).size)
        val done = listOf(entry("x", 10))
        assertTrue(OwnNsDiaryPlanner.plan(done, listOf(link("x", 10)), { false }).isEmpty())
    }

    @Test fun `erro guarda codigo e detalhe`() {
        assertEquals("http 502", OwnNsError.http(502))
        assertEquals("http", OwnNsError.kind("http 502"))
        assertEquals("502", OwnNsError.detail("http 502"))
        assertEquals("network", OwnNsError.network(null))
        assertEquals("", OwnNsError.detail("auth"))
    }

    @Test fun `tipo de acesso desconhecido cai no segredo`() {
        assertEquals(OwnNsAuth.SECRET, OwnNsAuth.of(null))
        assertEquals(OwnNsAuth.TOKEN, OwnNsAuth.of("token"))
        assertEquals(OwnNsAuth.SECRET, OwnNsAuth.of("outro"))
    }

    @Test fun `teste sem resposta vira motivo legivel mesmo embrulhado`() {
        assertEquals(OwnNsNetIssue.HOST, OwnNsNetIssue.of(java.net.UnknownHostException("Unable to resolve host")))
        assertEquals(OwnNsNetIssue.TIMEOUT, OwnNsNetIssue.of(java.net.SocketTimeoutException("timeout")))
        assertEquals(OwnNsNetIssue.TLS, OwnNsNetIssue.of(javax.net.ssl.SSLHandshakeException("cert")))
        assertEquals(OwnNsNetIssue.REFUSED, OwnNsNetIssue.of(java.net.ConnectException("refused")))
        assertEquals(OwnNsNetIssue.HOST, OwnNsNetIssue.of(java.io.IOException("wrap", java.net.UnknownHostException("x"))))
        assertEquals(OwnNsNetIssue.OTHER, OwnNsNetIssue.of(IllegalStateException("?")))
    }

}
