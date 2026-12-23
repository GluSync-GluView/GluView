package com.gluview.app.data.followsource

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/** http foi pedido para um endereço que não é da rede de casa. */
class PublicAddressException : IOException("public address over http")

/**
 * GET http simples, só para a rede de casa. O app bloqueia http de propósito (e continua bloqueando em todo
 * o resto); em vez de abrir a exceção para o app inteiro, este cliente só conecta se o IP resolvido for
 * privado. Não segue redirecionamento e limita tamanho e tempo da resposta.
 */
internal object LanHttp {
    data class Response(val code: Int, val body: String)

    private const val MAX_BYTES = 1_000_000
    private const val TOTAL_MS = 20_000L

    fun get(url: String, headers: List<Pair<String, String>> = emptyList(), connectMs: Int = 5_000, readMs: Int = 8_000,
            resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }): Response {
        val uri = URI(url)
        require(uri.scheme == "http") { "local http only" }
        val port = if (uri.port == -1) 80 else uri.port
        val address = resolve(uri.host.trim('[', ']')).firstOrNull { FollowUrl.isPrivate(it) } ?: throw PublicAddressException()
        val path = (uri.rawPath.ifEmpty { "/" }) + (uri.rawQuery?.let { "?$it" } ?: "")
        Socket().use { socket ->
            socket.connect(InetSocketAddress(address, port), connectMs)
            socket.soTimeout = readMs
            val head = buildString {
                append("GET $path HTTP/1.1\r\nHost: ${uri.host}:$port\r\nConnection: close\r\n")
                headers.forEach { (k, v) -> append("$k: ${v.filter { it.code in 32..126 }}\r\n") }
                append("\r\n")
            }
            socket.getOutputStream().apply { write(head.toByteArray(Charsets.ISO_8859_1)); flush() }
            return read(Limited(socket.getInputStream(), System.currentTimeMillis() + TOTAL_MS))
        }
    }

    private fun read(input: Limited): Response {
        val status = input.line().split(' ', limit = 3)
        val code = status.getOrNull(1)?.toIntOrNull()?.takeIf { status[0].startsWith("HTTP/") } ?: throw IOException("not http")
        val headers = HashMap<String, String>()
        while (true) {
            val l = input.line()
            if (l.isEmpty()) break
            headers[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':', "").trim()
        }
        val body = when {
            code == 204 || code == 304 -> ByteArray(0)
            headers["transfer-encoding"]?.contains("chunked", true) == true -> {
                val out = ByteArrayOutputStream()
                while (true) {
                    val size = input.line().substringBefore(';').trim().toIntOrNull(16) ?: throw IOException("bad chunk")
                    if (size <= 0) break
                    out.write(input.exactly(size))
                    input.line()
                }
                out.toByteArray()
            }
            headers["content-length"]?.toIntOrNull() != null -> input.exactly(headers.getValue("content-length").toInt())
            else -> input.rest()
        }
        return Response(code, body.toString(Charsets.UTF_8))
    }

    /** Lê contando bytes e tempo: um aparelho com defeito não prende a tela nem enche a memória. */
    private class Limited(private val raw: InputStream, private val deadlineMs: Long) {
        private val input = raw.buffered()
        private var count = 0

        private fun next(): Int {
            if (System.currentTimeMillis() > deadlineMs) throw java.net.SocketTimeoutException("response timeout")
            val b = input.read()
            if (b >= 0 && ++count > MAX_BYTES) throw IOException("response too large")
            return b
        }

        fun line(): String {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = next()
                if (b < 0) { if (out.size() == 0) throw IOException("connection closed"); break }
                if (b == '\n'.code) break
                if (b != '\r'.code) out.write(b)
            }
            return out.toString("ISO-8859-1")
        }

        fun exactly(n: Int): ByteArray {
            if (n < 0 || n > MAX_BYTES) throw IOException("response too large")
            return ByteArray(n) { val b = next(); if (b < 0) throw IOException("truncated response"); b.toByte() }
        }

        fun rest(): ByteArray {
            val out = ByteArrayOutputStream()
            while (true) { val b = next(); if (b < 0) break; out.write(b) }
            return out.toByteArray()
        }
    }
}
