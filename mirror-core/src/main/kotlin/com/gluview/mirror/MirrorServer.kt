package com.gluview.mirror

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Lado do PACIENTE: espera os seguidores pareados (TCP), manda o histórico que faltar e depois
 * cada leitura nova. Funciona na mesma rede Wi-Fi e também pela internet quando o endereço do
 * paciente é alcançável (IPv6, VPN, redirecionamento de porta). Não guarda nada em servidor.
 *
 * @param keyFor chave do par pelo id; null = par desconhecido ou revogado (conexão recusada).
 * @param history leituras medidas depois de `sinceMs` (o servidor limita a 24 h e 2.000 itens).
 */
class MirrorServer(
    private val port: Int,
    private val keyFor: (ByteArray) -> ByteArray?,
    private val history: (sinceMs: Long) -> List<MirrorReading>,
    private val meta: () -> MirrorMeta,
    private val clock: () -> Long = System::currentTimeMillis,
    private val listener: Listener = object : Listener {},
    private val bindAddress: InetAddress? = null,
    private val pingIntervalMs: Long = 30_000L,
    /** Quem conecta tem este tempo para provar que é um par conhecido. */
    private val helloTimeoutMs: Long = 15_000L,
    /** Endereços atuais do paciente (F2.4), mandados no "bem-vindo" para o seguidor guardar. */
    private val candidates: () -> List<MirrorCandidate> = { emptyList() },
    /** De quanto em quanto tempo o histórico recuperado depois (o sensor voltou ao alcance) vai para quem já está conectado. */
    private val catchUpMs: Long = 5 * 60_000L
) {
    interface Listener {
        fun onFollowerConnected(pairIdHex: String, remote: String) {}
        fun onFollowerDisconnected(pairIdHex: String, reason: String) {}
        fun onError(message: String) {}
    }

    private class Session(val pairId: ByteArray, val key: ByteArray, val socket: Socket, val out: DataOutputStream, val order: Long) {
        val seq = AtomicLong(0)
        val pairHex: String = MirrorCrypto.hex(pairId)
        @Volatile var lastSentEpoch = 0L
        /** Respondeu ao número aleatório deste servidor: é o seguidor ao vivo, e não uma gravação repetida. */
        @Volatile var proven = false
        /** Medições já mandadas nesta conexão (só com a sessão na mão). */
        val sent = HashSet<Long>()
        var lastCatchUp = 0L
    }

    private val opened = AtomicLong(0)
    private val random = SecureRandom()
    /** Pares que já responderam ao número aleatório: deles não se aceita mais a entrada sem resposta (GluView antigo). */
    private val provenPairs: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val sessions = ConcurrentHashMap<Session, Unit>()
    /** Conexões que ainda não provaram quem são, por endereço (a porta pode estar aberta na internet). */
    private val strangers = HashMap<InetAddress, Int>()
    private val deadlines = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "gluview-mirror-prazo").apply { isDaemon = true } }
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "gluview-mirror").apply { isDaemon = true } }
    /** Avisos de vida e leituras novas: uma thread só, em ordem. */
    private val pinger = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "gluview-mirror-ping").apply { isDaemon = true } }
    @Volatile private var server: ServerSocket? = null

    val boundPort: Int get() = server?.localPort ?: -1
    val connectedPairs: Set<String> get() = sessions.keys.map { it.pairHex }.toSet()

    fun start() {
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(bindAddress, port))
        server = s
        pool.execute { acceptLoop(s) }
        pinger.scheduleWithFixedDelay({ sessions.keys.forEach { send(it, mapOf("t" to "ping", "now" to clock())) } },
            pingIntervalMs, pingIntervalMs, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        ArrayList(sessions.keys).forEach { close(it, "parado") }
        pinger.shutdownNow(); pool.shutdownNow(); deadlines.shutdownNow()
    }

    /**
     * Nova leitura do paciente: vai para todos os seguidores conectados (sem repetir). Só entra na fila e
     * volta: o serviço chama da thread principal, em que o Android proíbe usar a rede (a escrita falhava e
     * derrubava o seguidor) e em que um seguidor parado travaria o app.
     */
    fun publish(reading: MirrorReading) {
        // Servidor já parado recusa a tarefa: não há a quem mandar.
        runCatching {
            pinger.execute {
                sessions.keys.forEach { s ->
                    synchronized(s) {
                        // Marca no futuro: o relógio deste celular voltou depois do último envio.
                        if (reading.epochMs > s.lastSentEpoch || s.lastSentEpoch > clock() + FollowerState.FUTURE_TOLERANCE_MS) sendReadings(s, listOf(reading))
                        catchUp(s)
                    }
                }
            }
        }
    }

    /** Em partes de 200, marcando até onde este seguidor já recebeu. */
    private fun sendReadings(s: Session, items: List<MirrorReading>, late: Boolean = false): Boolean {
        for (chunk in items.chunked(200)) {
            if (!send(s, mapOf("t" to "readings", "items" to chunk.map { it.toMap() }, "now" to clock()))) return false
            synchronized(s) { chunk.forEach { s.sent += it.epochMs } }
            if (!late) s.lastSentEpoch = chunk.last().epochMs
        }
        return true
    }

    /**
     * Leituras mais velhas que a última mandada (o sensor voltou ao alcance e entregou o que guardou): sem isto
     * o buraco ficava no gráfico do seguidor para sempre, porque ele só pede o que é mais novo que a última.
     */
    private fun catchUp(s: Session) {
        val now = clock()
        if (now - s.lastCatchUp in 0 until catchUpMs) return
        s.lastCatchUp = now
        s.sent.removeIf { it < now - 2 * CATCH_UP_WINDOW_MS }
        val missing = runCatching { after(now - CATCH_UP_WINDOW_MS) }.getOrDefault(emptyList())
            .filter { it.epochMs < s.lastSentEpoch && it.epochMs !in s.sent }
        if (missing.isNotEmpty()) sendReadings(s, missing, late = true)
    }

    /** Revogou o seguidor: avisa e derruba na hora. Os outros pares não são afetados. */
    fun revoke(pairId: ByteArray) {
        sessions.keys.filter { it.pairId.contentEquals(pairId) }.forEach {
            send(it, mapOf("t" to "bye", "reason" to "revoked"))
            close(it, "revogado")
        }
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val sock = try { s.accept() } catch (e: IOException) {
                // Falha passageira (sem descritores livres) não pode desligar o espelho.
                if (!s.isClosed) runCatching { Thread.sleep(200) }
                continue
            }
            val from = sock.inetAddress
            if (!admit(from)) { runCatching { sock.close() }; continue }
            runCatching { pool.execute { handle(sock) } }.onFailure { leave(from); runCatching { sock.close() } }
        }
    }

    private fun admit(from: InetAddress): Boolean = synchronized(strangers) {
        val same = strangers[from] ?: 0
        if (same >= MAX_STRANGERS_PER_ADDRESS || strangers.values.sum() >= MAX_STRANGERS) return false
        strangers[from] = same + 1
        true
    }

    private fun leave(from: InetAddress) = synchronized(strangers) {
        val left = (strangers[from] ?: 0) - 1
        if (left > 0) strangers[from] = left else strangers.remove(from)
    }

    private fun handle(sock: Socket) {
        var session: Session? = null
        val from = sock.inetAddress
        var stranger = true
        // O prazo é do hello inteiro: um byte por vez nunca estouraria o soTimeout.
        val deadline = runCatching { deadlines.schedule({ runCatching { sock.close() } }, helloTimeoutMs, TimeUnit.MILLISECONDS) }.getOrNull()
        try {
            sock.soTimeout = helloTimeoutMs.toInt()
            sock.tcpNoDelay = true
            val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
            val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))
            val first = MirrorProtocol.readRaw(input)
            val key = keyFor(first.pairId) ?: run { sock.close(); return } // par desconhecido/revogado: sem resposta
            val hello = MirrorProtocol.open(first, key)
            if (first.seq != 1L || hello.str("t") != "hello") throw IOException("início inválido")
            val challenge = hello.str("c") ?: throw IOException("sem desafio")
            val since = (hello.long("since") ?: 0L).let { val now = clock(); if (it > now + FollowerState.FUTURE_TOLERANCE_MS) 0L else it }
                .coerceAtLeast(clock() - 24 * 3_600_000L)

            val s = Session(first.pairId, key, sock, out, opened.incrementAndGet())
            session = s
            // O hello pode ser uma gravação repetida: só quem tem a chave devolve este número. GluView antigo não o conhece.
            val nonce = MirrorCrypto.b64(ByteArray(16).also(random::nextBytes))
            val answers = (hello.long("v") ?: 1L) >= 2L
            if (!answers && s.pairHex in provenPairs) throw IOException("seguidor sem resposta ao número")
            val m = meta()
            val addrs = runCatching { MirrorCandidate.ordered(candidates()).map { it.encode() } }.getOrDefault(emptyList())
            if (!send(s, mapOf("t" to "welcome", "c" to challenge, "n" to nonce, "name" to m.patientName,
                    "th" to m.thresholds.toMap(), "unit" to m.unit, "addrs" to addrs, "now" to clock()))) return
            var lastSeq = first.seq
            if (answers) {
                val raw = MirrorProtocol.readRaw(input)
                if (!raw.pairId.contentEquals(s.pairId) || raw.seq <= lastSeq) throw IOException("quadro fora de ordem")
                lastSeq = raw.seq
                val proof = MirrorProtocol.open(raw, key)
                if (proof.str("t") != "ok" || proof.str("n") != nonce) throw IOException("número não confere")
                s.proven = true; provenPairs += s.pairHex
            }
            deadline?.cancel(false); leave(from); stranger = false
            s.lastSentEpoch = since
            if (!sendReadings(s, after(since))) return
            // A leitura que chegou enquanto o histórico ia não passou por [publish] para este seguidor: vai
            // agora, antes de qualquer outra.
            synchronized(s) {
                sessions[s] = Unit
                s.lastCatchUp = clock()
                if (!sendReadings(s, after(s.lastSentEpoch))) return
            }
            // Trocas de rede deixam conexões mortas até vencer o prazo: sai a mais velha, e nunca a de quem respondeu
            // ao número por causa de quem não respondeu.
            sessions.keys.filter { it.pairHex == s.pairHex && it.proven == s.proven }.sortedByDescending { it.order }
                .drop(MAX_SESSIONS_PER_PAIR).forEach { close(it, "conexão repetida") }
            listener.onFollowerConnected(s.pairHex, sock.remoteSocketAddress?.toString().orEmpty())

            sock.soTimeout = (pingIntervalMs * 3).toInt()
            while (!sock.isClosed) {
                val raw = MirrorProtocol.readRaw(input)
                if (!raw.pairId.contentEquals(s.pairId) || raw.seq <= lastSeq) throw IOException("quadro fora de ordem")
                lastSeq = raw.seq
                val msg = MirrorProtocol.open(raw, key)
                if (msg.str("t") == "bye") break
            }
            close(s, "seguidor saiu")
        } catch (e: SocketTimeoutException) {
            session?.let { close(it, "sem resposta") } ?: runCatching { sock.close() }
        } catch (e: Exception) {
            session?.let { close(it, e.message ?: "erro") } ?: runCatching { sock.close() }
            if (session == null) listener.onError("conexão recusada: ${e.message}")
        } finally {
            if (stranger) { deadline?.cancel(false); leave(from) }
        }
    }

    private fun after(epochMs: Long): List<MirrorReading> =
        history(epochMs).filter { it.epochMs > epochMs }.sortedBy { it.epochMs }.takeLast(2_000)

    /**
     * Número e escrita juntos: a leitura nova, o aviso de vida e a revogação saem de threads diferentes, e o
     * seguidor derruba a conexão se um quadro chega fora de ordem.
     */
    private fun send(s: Session, msg: Map<String, Any?>): Boolean = try {
        synchronized(s) { MirrorProtocol.writeFrame(s.out, s.pairId, s.key, s.seq.incrementAndGet(), msg) }
        true
    } catch (e: Exception) {
        close(s, "falha ao enviar"); false
    }

    private fun close(s: Session, reason: String) {
        val was = sessions.remove(s) != null
        runCatching { s.socket.close() }
        if (was) listener.onFollowerDisconnected(s.pairHex, reason)
    }

    companion object {
        const val MAX_STRANGERS = 16
        const val MAX_STRANGERS_PER_ADDRESS = 4
        const val MAX_SESSIONS_PER_PAIR = 3
        private const val CATCH_UP_WINDOW_MS = 6 * 3_600_000L
    }
}
