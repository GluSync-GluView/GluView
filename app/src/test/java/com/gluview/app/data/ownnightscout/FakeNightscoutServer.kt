package com.gluview.app.data.ownnightscout

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID

/**
 * Plano 27, E5 — Nightscout de mentira para os testes (HTTP/1.1 mínimo sobre ServerSocket, só no
 * próprio aparelho): imita o que o cgm-remote-monitor faz na API v1 e que o envio do GluView usa —
 * upsert de entradas por {date, type} e de tratamentos por {created_at, eventType}, `_id` na
 * resposta, exclusão por `_id`, busca por `find[campo]`, status.json, verifyauth e autenticação por
 * `api-secret` (SHA-1) ou `?token=`.
 */
class FakeNightscoutServer(private val secret: String, private val token: String? = null) : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val entries = LinkedHashMap<String, JSONObject>()
    val treatments = LinkedHashMap<String, JSONObject>()
    val requests = mutableListOf<String>()
    /** Próximas respostas forçadas (ex.: 500 = servidor caído), consumidas em ordem. */
    val failNext = ArrayDeque<Int>()
    /** false = POST de tratamento responde sem `_id` (servidores que devolvem só "ok"). */
    @Volatile var returnIds = true
    /** "normal" = filtra por find[campo]; "ignore" = ignora o filtro e devolve tudo; "reject" = 400 (como o GluSync). */
    @Volatile var findMode = "normal"

    val url: String get() = "http://127.0.0.1:${server.localPort}"

    private val acceptor = Thread({
        while (!server.isClosed) {
            val s = runCatching { server.accept() }.getOrNull() ?: break
            Thread({ serve(s) }, "fake-ns-conn").apply { isDaemon = true }.start()
        }
    }, "fake-ns").apply { isDaemon = true; start() }

    /**
     * Espera a thread do accept sair. No Linux, enquanto ela não sai, o accept em andamento ainda
     * segura a porta: a conexão feita logo depois do close() podia ser aceita, e o teste "sem rede"
     * falhava de vez em quando no CI (1.8.6 e 1.8.7).
     */
    override fun close() {
        runCatching { server.close() }
        acceptor.join(5_000)
    }

    private class Req(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: String)

    private fun serve(sock: Socket) = sock.use {
        val input = BufferedInputStream(sock.getInputStream())
        val requestLine = readLine(input) ?: return@use
        val parts = requestLine.split(' ')
        if (parts.size < 2) return@use
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = ByteArray(len)
        var read = 0
        while (read < len) { val n = input.read(body, read, len - read); if (n < 0) break; read += n }
        val target = parts[1]
        val query = target.substringAfter('?', "").split('&').filter { it.contains('=') }.associate { p ->
            p.split('=', limit = 2).let { URLDecoder.decode(it[0], "UTF-8") to URLDecoder.decode(it[1], "UTF-8") }
        }
        val req = Req(parts[0], target.substringBefore('?'), query, headers, String(body, Charsets.UTF_8))
        val (code, text) = synchronized(this) { runCatching { handle(req) }.getOrElse { 500 to """{"erro":"${it.message}"}""" } }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = sock.getOutputStream()
        out.write(("HTTP/1.1 $code OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
    }

    private fun authorized(r: Req): Boolean =
        r.headers["api-secret"] == OwnNsPayload.sha1Hex(secret) || (token != null && r.query["token"] == token)

    private fun handle(r: Req): Pair<Int, String> {
        requests += "${r.method} ${r.path}"
        failNext.removeFirstOrNull()?.let { return it to """{"status":$it}""" }
        return when {
            r.path == "/api/v1/status.json" -> 200 to
                """{"status":"ok","name":"nightscout","version":"15.0.2","apiEnabled":true,"settings":{"customTitle":"NS de teste"}}"""
            r.path == "/api/v1/verifyauth" -> 200 to (if (authorized(r))
                """{"status":200,"message":{"canRead":true,"canWrite":true,"isAdmin":true,"message":"OK","rolefound":"FOUND","permissions":"ROLE"}}"""
            else """{"status":200,"message":{"canRead":true,"canWrite":false,"isAdmin":false,"message":"UNAUTHORIZED","rolefound":"NOTFOUND","permissions":"DEFAULT"}}""")
            !authorized(r) -> 401 to """{"status":401,"message":"Unauthorized"}"""
            r.method == "POST" && r.path == "/api/v1/entries" -> {
                val arr = JSONArray(r.body)
                val out = JSONArray()
                for (i in 0 until arr.length()) {
                    val e = arr.getJSONObject(i)
                    val key = "${e.getLong("date")}|${e.getString("type")}"
                    val doc = JSONObject(e.toString()).put("_id", entries[key]?.getString("_id") ?: UUID.randomUUID().toString())
                    entries[key] = doc
                    out.put(doc)
                }
                200 to out.toString()
            }
            r.method == "POST" && r.path == "/api/v1/treatments" -> {
                val t = JSONObject(r.body)
                val existing = treatments.values.firstOrNull {
                    it.optString("created_at") == t.optString("created_at") && it.optString("eventType") == t.optString("eventType")
                }
                val id = existing?.getString("_id") ?: UUID.randomUUID().toString()
                val doc = JSONObject(t.toString()).put("_id", id)
                treatments[id] = doc
                200 to (if (returnIds) JSONArray().put(doc).toString() else "[{}]")
            }
            r.method == "DELETE" && r.path.startsWith("/api/v1/treatments/") ->
                (if (treatments.remove(r.path.removePrefix("/api/v1/treatments/")) != null) 200 else 404) to "{}"
            r.method == "GET" && r.path == "/api/v1/treatments.json" && findMode == "reject" ->
                400 to """{"erro":"Filtro não suportado"}"""
            r.method == "GET" && r.path == "/api/v1/treatments.json" && findMode == "ignore" ->
                200 to JSONArray().also { a -> treatments.values.forEach { a.put(JSONObject(it.toString())) } }.toString()
            r.method == "GET" && r.path == "/api/v1/treatments.json" -> {
                val filters = r.query.filterKeys { it.startsWith("find[") }.mapKeys { it.key.removePrefix("find[").removeSuffix("]") }
                val found = treatments.values.filter { t -> filters.all { (k, v) -> t.optString(k) == v } }
                200 to JSONArray().also { a -> found.forEach { a.put(JSONObject(it.toString())) } }.toString()
            }
            else -> 404 to "{}"
        }
    }

    fun requestCount(prefix: String) = synchronized(this) { requests.count { it.startsWith(prefix) } }
}
