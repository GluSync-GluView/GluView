package com.gluview.mirror

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

/** Abre o servidor e pergunta como um relógio. */
object Ipv6FirstProbe {
    @JvmStatic fun main(args: Array<String>) {
        val server = LocalHttpServer(0, localOnly = true, secret = null, data = object : LocalHttpServer.DataSource {
            override fun readings(count: Int, sinceMs: Long?): List<MirrorReading> = emptyList()
            override fun thresholds() = MirrorThresholds()
            override fun unit() = "MG_DL"
        })
        server.start()
        Socket("127.0.0.1", server.boundPort).use {
            it.getOutputStream().write("GET /status.json HTTP/1.1\r\nHost: 127.0.0.1:${server.boundPort}\r\n\r\n".toByteArray())
            println(it.getInputStream().bufferedReader().readLine())
        }
        server.stop()
    }
}

/** O que chega pela rede local nunca pode derrubar o app: aqui o servidor é aberto de verdade. */
class LocalHttpServerNetworkTest {
    private val crash = AtomicReference<Throwable?>()
    private var broken = false
    private val previous = Thread.getDefaultUncaughtExceptionHandler()
    private val server = LocalHttpServer(0, localOnly = true, secret = null, requestTimeoutMs = 700, data = object : LocalHttpServer.DataSource {
        override fun readings(count: Int, sinceMs: Long?): List<MirrorReading> = if (broken) error("banco fechado") else emptyList()
        override fun thresholds() = MirrorThresholds()
        override fun unit() = "MG_DL"
    })

    // No Android, exceção solta em qualquer thread fecha o app.
    @Before fun setUp() { Thread.setDefaultUncaughtExceptionHandler { _, e -> crash.set(e) }; server.start() }
    @After fun tearDown() { server.stop(); Thread.setDefaultUncaughtExceptionHandler(previous); assertNull(crash.get()) }

    private fun open() = Socket(InetAddress.getLoopbackAddress(), server.boundPort).apply { soTimeout = 5_000 }
    private fun Socket.send(s: String) = apply { getOutputStream().apply { write(s.toByteArray()); flush() } }
    private fun Socket.status(): String = use { runCatching { it.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty() }
    private fun assertAlive() = assertTrue(open().send("GET /status.json HTTP/1.1\r\n\r\n").status().contains("200"))

    @Test fun `conexao cortada no meio do pedido`() {
        repeat(8) { open().send("GET /sgv.json HTT").apply { setSoLinger(true, 0) }.close() } // RST, como o Wi-Fi que cai
        repeat(8) { open().close() }
        Thread.sleep(200)
        assertAlive()
    }

    @Test fun `quem abre e nao fala nada, ou fala devagar, e fechado no prazo`() {
        val idle = List(4) { open() } // ocupam as quatro vagas
        val slow = Thread { runCatching { open().use { s -> repeat(40) { s.send("a"); Thread.sleep(100) } } } }.apply { start() }
        val t0 = System.nanoTime()
        assertAlive()
        assertTrue("esperou demais", System.nanoTime() - t0 < 4_000_000_000L)
        idle.forEach { it.close() }; slow.join()
        assertAlive()
    }

    @Test fun `cabecalho sem fim e recusado`() {
        assertTrue(open().send("GET /" + "a".repeat(9_000)).status().contains("431"))
        assertTrue(open().send("GET / HTTP/1.1\r\n" + "x: y\r\n".repeat(101)).status().contains("431"))
        assertTrue("um cabeçalho normal passa", open().send("GET /status.json HTTP/1.1\r\nx: ${"b".repeat(4_000)}\r\n\r\n").status().contains("200"))
        assertAlive()
    }

    @Test fun `falha ao ler os dados responde erro em vez de fechar o app`() {
        broken = true
        assertEquals("HTTP/1.1 500 Error", open().send("GET /sgv.json HTTP/1.1\r\n\r\n").status())
        broken = false
        assertAlive()
    }

    @Test fun `so neste celular atende em 127_0_0_1 mesmo onde o endereco local padrao e o IPv6`() {
        // Como no Android. No computador isso só se escolhe ao abrir a JVM, por isso outro processo.
        val classes = listOf(Ipv6FirstProbe::class.java, LocalHttpServer::class.java, Regex::class.java)
            .joinToString(File.pathSeparator) { File(it.protectionDomain.codeSource.location.toURI()).path }
        val p = ProcessBuilder(ProcessHandle.current().info().command().get(), "-Xmx64m", "-Djava.net.preferIPv6Addresses=true",
            "-cp", classes, Ipv6FirstProbe::class.java.name).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(out, "HTTP/1.1 200 OK" in out)
    }

    @Test fun `parar com conexoes abertas nao da erro`() {
        val open = List(6) { open() }
        server.stop(); Thread.sleep(200)
        open.forEach { it.close() }
    }
}
