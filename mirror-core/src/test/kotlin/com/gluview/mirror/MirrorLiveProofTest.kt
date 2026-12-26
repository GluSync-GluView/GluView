package com.gluview.mirror

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** Quem repete uma conexão gravada não aparece como seguidor; e o histórico que chega atrasado vai para quem está conectado. */
class MirrorLiveProofTest {
    private val pairId = MirrorCrypto.newPairId()
    private val key = MirrorCrypto.newKey()
    private val now = System.currentTimeMillis()
    private val min = 60_000L
    private val stored = CopyOnWriteArrayList((1..6).map { MirrorReading(now - it * min, 100.0 + it, "Flat") })
    private val loop = InetAddress.getLoopbackAddress()
    private val closed = CopyOnWriteArrayList<String>()
    private val server = MirrorServer(0, { if (it.contentEquals(pairId)) key else null }, { since -> stored.filter { it.epochMs > since } },
        { MirrorMeta("P", MirrorThresholds(), "MG_DL") }, bindAddress = loop, pingIntervalMs = 500L, catchUpMs = 0L,
        listener = object : MirrorServer.Listener { override fun onFollowerDisconnected(pairIdHex: String, reason: String) { closed += reason } })
        .also { it.start() }
    private val sockets = ArrayList<Socket>()

    @After fun tearDown() { sockets.forEach { runCatching { it.close() } }; server.stop() }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!ok()) { check(System.nanoTime() < end) { what }; Thread.sleep(10) }
    }

    private class Link(val socket: Socket) {
        val input = DataInputStream(socket.getInputStream()); val out = DataOutputStream(socket.getOutputStream())
    }

    private fun hello(version: Int, seq: Long = 1): Link = Link(Socket(loop, server.boundPort).also { sockets += it }).also {
        MirrorProtocol.writeFrame(it.out, pairId, key, seq, mapOf("t" to "hello", "c" to "x", "since" to now, "v" to version))
    }

    private fun Link.next(): Map<*, *> = MirrorProtocol.open(MirrorProtocol.readRaw(input), key)

    @Test fun `hello repetido nao conta como seguidor conectado nem recebe o historico`() {
        val replay = hello(2)
        val welcome = replay.next()
        assertEquals("welcome", welcome["t"])
        Thread.sleep(300)
        assertEquals(emptySet<String>(), server.connectedPairs)
        // Resposta de outra conexão não serve.
        MirrorProtocol.writeFrame(replay.out, pairId, key, 2, mapOf("t" to "ok", "n" to "de-ontem"))
        waitFor("derrubar") { runCatching { replay.next() }.isFailure }
        assertEquals(emptySet<String>(), server.connectedPairs)
    }

    @Test fun `quem devolve o numero entra, e dali em diante o par nao entra sem ele`() {
        val live = hello(2)
        MirrorProtocol.writeFrame(live.out, pairId, key, 2, mapOf("t" to "ok", "n" to live.next()["n"]))
        waitFor("conectar") { server.connectedPairs.isNotEmpty() }
        val old = hello(1)
        waitFor("recusar o hello antigo") { runCatching { old.next() }.isFailure }
        assertEquals(setOf(MirrorCrypto.hex(pairId)), server.connectedPairs)
        assertTrue(closed.toString(), closed.isEmpty())
    }

    @Test fun `seguidor com GluView antigo continua entrando`() {
        hello(1)
        waitFor("conectar") { server.connectedPairs.isNotEmpty() }
    }

    @Test fun `conexoes repetidas do mesmo par - ficam as tres mais novas`() {
        repeat(5) { hello(1); waitFor("abrir") { server.connectedPairs.isNotEmpty() }; Thread.sleep(50) }
        waitFor("fechar as mais velhas") { closed.count { it == "conexão repetida" } == 2 }
    }

    @Test fun `leituras recuperadas depois chegam a quem ja esta conectado`() {
        val state = FollowerState()
        val got = CopyOnWriteArrayList<Long>()
        val client = MirrorClient(pairId, key, { listOf(InetSocketAddress(loop, server.boundPort)) }, { state.lastEpoch() }, object : MirrorClient.Listener {
            override fun onReadings(items: List<MirrorReading>) { got += items.map { it.epochMs }; state.merge(items, System.currentTimeMillis()) }
        }).also { it.start() }
        try {
            waitFor("histórico") { state.all().size == 6 }
            val late = (20..25).map { MirrorReading(now - it * min, 90.0, "Flat") }
            stored += late
            val fresh = MirrorReading(now, 120.0, "Flat").also { stored += it }
            server.publish(fresh)
            waitFor("atrasadas") { state.all().size == 13 }
            assertEquals("a atual continua a mais nova", fresh, state.latest())
            server.publish(MirrorReading(now + 1, 121.0, "Flat").also { stored += it })
            waitFor("a seguinte") { state.latest()?.epochMs == now + 1 }
            assertEquals("nada repetido", got.size, got.toSet().size)
        } finally { client.stop() }
    }
}
