package com.gluview.app.data.sibionics

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.data.local.eco.EcoRawRecordEntity
import com.gluview.app.data.local.eco.EcoRecordDatabase
import com.gluview.app.data.local.eco.RoomEcoRecordStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O leitor inteiro contra um transmissor simulado e o banco de verdade. O relógio é do teste: dias passam em
 * milissegundos. O simulador segue o que se sabe do transmissor: aceita a apresentação mesmo com a chave errada e só não
 * manda dados, derruba a conexão a cada 1000 registros de histórico e só tem os registros da sessão atual.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EcoReaderTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EcoRecordDatabase::class.java)
        .allowMainThreadQueries().build()
    private val store = RoomEcoRecordStore(db.dao())

    @After fun close() = db.close()

    /** Celular, ar e transmissor. */
    private inner class World(
        val key: V120AppKey = V120AppKey.INTERNATIONAL,
        var startSecs: Long = START,
        val store: EcoRecordStore = this@EcoReaderTest.store
    ) : EcoLink, EcoClock {
        var elapsed = 0L
        var inRange = true
        var bluetooth = true
            set(value) { field = value; if (!value) remembers = false }
        /** O Android sabe o tipo do endereço; sem isso, só a busca conecta. Some com o Bluetooth ou com o celular. */
        var remembers = false
        var phoneClockOffset = 0L
        var firstAvailable = 1
        /** Mexe em cada pacote antes de entregar; null = perdido no ar. */
        var air: (ByteArray) -> ByteArray? = { it }
        var pageSize = 1000
        /** O transmissor aceita a conexão, mas a derruba logo depois da apresentação. */
        var dropsAfterAuth = false
        /** Há um sensor em andamento no transmissor. */
        var running = true
        /** Recebeu o 0x10: o sensor só termina quando a conexão cai. */
        var ending = false
        /** O transmissor recusa iniciar, sem estar ocupado. */
        var refusesStart = false
        /** Aceita o 0x10, mas o sensor continua lá. */
        var ignoresEnd = false
        /** Diz que há um sensor a encerrar logo antes de responder ao 0x07. */
        var asksResetFirst = false
        /** Derruba a conexão a cada pedido de dados: é o que uma chave errada faz. */
        var dropsOnRequest = false
        /** Pedido adiante do registro mais novo fica sem resposta, e nada ao vivo vem depois. */
        var ignoresFuture = false

        val opened = mutableListOf<EcoConnect>()
        val sent = mutableListOf<V120Command>()
        var packets = 0
        val events = ArrayDeque<EcoEvent>()
        private var link = 0
        private var open = false
        private var live = false
        private var liveSent = 0

        override fun nowSecs() = START + elapsed / 1000 + phoneClockOffset
        override fun elapsedMs() = elapsed
        val realSecs get() = START + elapsed / 1000
        val newest get() = ((realSecs - startSecs) / 60).toInt()

        override fun open(mac: String, name: String, how: EcoConnect): Int {
            ended()
            link++; opened += how; open = false; live = false
            return link
        }
        override fun close() { ended(); link++; open = false; live = false }

        override fun send(command: V120Command) {
            sent += command
            val plain = command.plain
            when (plain[1].toInt() and 0xFF) {
                1 -> {
                    emit(byteArrayOf(4, 1, 1, 0))
                    if (dropsAfterAuth) drop()
                }
                7 -> error("só pelo changeSensor")
                8 -> if (dropsOnRequest) drop() else if (!running) emit(byteArrayOf(4, 8, 0, 3)) else if (key == V120AppKey.INTERNATIONAL) history(maxOf((plain[2].toInt() and 0xFF) or ((plain[3].toInt() and 0xFF) shl 8), firstAvailable))
            }
        }

        override fun changeSensor(command: V120Command) {
            sent += command
            when (command.plain[1].toInt() and 0xFF) {
                0x07 -> when {
                    refusesStart -> emit(byteArrayOf(4, 7, 0, 3))
                    asksResetFirst -> {
                        running = true; startSecs = nowSecs(); asksResetFirst = false
                        emit(byteArrayOf(4, 0xF0.toByte(), 4, 0)); emit(byteArrayOf(4, 7, 1, 0))
                    }
                    running -> emit(byteArrayOf(4, 7, 0, 4))
                    else -> { running = true; startSecs = (0..3).sumOf { (command.plain[2 + it].toLong() and 0xFF) shl (8 * it) }; emit(byteArrayOf(4, 7, 1, 0)) }
                }
                0x10 -> {
                    assertEquals("a autorização é gasta antes do envio", 1, endUsed)
                    ending = running && !ignoresEnd; emit(byteArrayOf(4, 0x10, if (running) 1 else 0, 0)) }
                else -> error("comando que o GluView não deveria enviar: ${command.name}")
            }
        }

        private fun ended() { if (ending) { ending = false; running = false } }

        private fun history(from: Int) {
            val end = newest
            if (ignoresFuture && from > end + 1) return
            var next = from
            while (next <= minOf(end, from + pageSize - 1)) {
                val to = minOf(next + 9, end, from + pageSize - 1)
                emitRecords(next, to, remainingAfterLast = end - to)
                next = to + 1
            }
            liveSent = end
            if (next <= end) drop() else live = true
        }

        private fun emitRecords(from: Int, to: Int, remainingAfterLast: Int) {
            val time = startSecs + from * 60L
            var body = byteArrayOf(8, (to - from + 1).toByte()) + le(from, 2) + le((time and 0xFFFF).toInt(), 2) + le((time shr 16).toInt(), 2)
            for (i in from..to) body += le(320 + i % 7, 2) + le(i % 5, 2) + le(50 + i % 90, 2) + le(0, 2)
            emit(byteArrayOf((body.size + 3).toByte()) + body + le(remainingAfterLast, 2))
        }

        /** [frame] sem a soma. */
        private fun emit(frame: ByteArray) {
            packets++
            val sum = (-frame.sumOf { it.toInt() }).toByte()
            air(SibionicsV120Frames.crypt(frame + sum))?.let { events += EcoEvent.Packet(link, it) }
        }

        fun drop() { ended(); if (open) { events += EcoEvent.Lost(link); open = false; live = false } }

        private fun reachable() = inRange && bluetooth

        /** Um passo de um segundo. */
        fun tick() {
            elapsed += 1000
            if (!open && link > 0 && opened.isNotEmpty() && reachable() && pendingOpen != link && (remembers || opened.last() == EcoConnect.SCAN)) {
                remembers = true; pendingOpen = link; open = true; events += EcoEvent.Ready(link)
            }
            if (open && !reachable()) drop()
            if (live && newest > liveSent) { liveSent++; emitRecords(liveSent, liveSent, 0) }
        }
        private var pendingOpen = 0
        val logged = mutableListOf<Pair<String, Map<String, Any>>>()
        var endUsed = 0
        var started = 0
        /** Registro mais antigo no banco nas primeiras vezes em que quem calcula a glicemia foi avisado. */
        val oldestSeen = mutableListOf<Int>()
        private fun seen(s: EcoStoredSession) {
            if (s.nextIndex > 1 && oldestSeen.size < 3) oldestSeen += runBlocking { store.records(s.id, 1, s.nextIndex, 1) }.first().index
        }
        fun reader(code: String = "SENSORAAAAAAAA", request: EcoStartRequest? = null) = EcoReader(MAC, "P225043KMM", code, this, store, this,
            request = request, onEndUsed = { endUsed++ }, onStarted = { started++ }, onStored = ::seen, onStatus = { statuses += it.phase }, logger = { message, extras -> logged += message to extras })
        val statuses = mutableListOf<EcoStatus.Phase>()

        private fun le(v: Int, size: Int) = ByteArray(size) { (v shr (8 * it)).toByte() }
    }

    /** Roda [reader] por [seconds] como faz a SibionicsEcoSource: um evento por vez, ou o prazo. */
    private suspend fun World.run(reader: EcoReader, seconds: Int, each: (Int) -> Unit = {}) {
        repeat(seconds) { s ->
            each(s); tick()
            while (true) {
                val event = events.removeFirstOrNull() ?: if (reader.waitMs() == 0L) EcoEvent.Timeout else break
                try { reader.on(event) } catch (e: Exception) { reader.recover(e::class.simpleName.orEmpty()) }
            }
        }
    }

    private suspend fun records(session: Long = 1): List<EcoRawRecordEntity> = db.dao().records(session)

    private fun assertComplete(records: List<EcoRawRecordEntity>, to: Int, from: Int = 1) {
        assertEquals((from..to).toList(), records.map { it.idx })
        records.forEach {
            assertEquals(it.idx % 90 + 50, it.currentRaw)
            assertEquals(320 + it.idx % 7, it.temperatureRaw)
            assertEquals(START + it.idx * 60L, it.timeSecs)
        }
    }

    @Test fun `le 14 dias de historico em paginas e segue ao vivo, sem buraco nem repetido`() = runBlocking {
        val w = World().apply { elapsed = 14 * 86_400_000L }
        val r = w.reader(); r.start()
        w.run(r, 1800)
        assertComplete(records(), w.newest)
        assertEquals(EcoStatus.Phase.RECEIVING, r.status.phase)
        assertEquals(0, r.status.missing)
        assertEquals(0, r.status.pending)
        assertEquals("uma conexão por página de mil e nada mais", 21, w.opened.size)
        assertTrue(w.sent.none { it.changesSensor })
    }

    @Test fun `uma hora sem sinal - recupera o que faltou`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000 }
        val r = w.reader(); r.start()
        w.run(r, 7200) { s -> w.inRange = s !in 1800..5400 }
        assertComplete(records(), w.newest)
        assertEquals(0, r.status.missing)
    }

    @Test fun `bluetooth desligado por uma hora - reconecta assim que liga`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000 }
        val r = w.reader(); r.start()
        w.run(r, 3600) { s -> if (s == 60) w.bluetooth = false }
        w.bluetooth = true
        w.events += EcoEvent.BluetoothOn
        w.run(r, 5)
        assertEquals(EcoStatus.Phase.RECEIVING, r.status.phase)
        assertComplete(records(), w.newest)
    }

    @Test fun `app fechado no meio do historico - outro leitor continua de onde parou`() = runBlocking {
        val w = World().apply { elapsed = 3 * 86_400_000L }
        val first = w.reader(); first.start()
        w.run(first, 2)
        val before = records().size
        assertTrue("parou no meio: $before", before in 500..3000)
        w.close(); w.events.clear()
        val second = w.reader(); second.start()
        assertEquals(before, second.status.stored)
        w.run(second, 120)
        assertComplete(records(), w.newest)
    }

    @Test fun `chave errada - para depois de tres conexoes e nunca tenta iniciar o sensor`() = runBlocking {
        val w = World(key = V120AppKey.CHINA).apply { elapsed = 7_200_000 }
        val r = w.reader(); r.start()
        w.run(r, 3600)
        assertEquals(EcoStatus.Phase.REFUSED, r.status.phase)
        assertEquals(3, w.opened.size)
        assertEquals(Long.MAX_VALUE, r.waitMs())
        assertTrue(w.sent.none { it.changesSensor })
        assertTrue(records().isEmpty())
    }

    @Test fun `tudo em dia - um minuto sem registro novo nao e recusa`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000 }
        val r = w.reader(); r.start()
        w.run(r, 121)
        val opened = w.opened.size
        w.drop() // o registro deste minuto já chegou: o próximo é daqui a quase um minuto
        w.run(r, 180)
        assertEquals("uma reconexão só", opened + 1, w.opened.size)
        assertEquals(EcoStatus.Phase.RECEIVING, r.status.phase)
        assertComplete(records(), w.newest)
    }

    @Test fun `sensor ja lido com varias conexoes ruins seguidas - nao vira recusa`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000 }
        val r = w.reader(); r.start()
        w.run(r, 120)
        w.dropsAfterAuth = true; w.drop()
        w.run(r, 600)
        assertFalse(EcoStatus.Phase.REFUSED in w.statuses)
        assertTrue("com calma: ${w.opened.size}", w.opened.size in 10..25)
        w.dropsAfterAuth = false
        w.run(r, 90)
        assertEquals(EcoStatus.Phase.RECEIVING, r.status.phase)
        assertComplete(records(), w.newest)
    }

    @Test fun `pacotes estragados e perdidos no ar - tudo chega mesmo assim`() = runBlocking {
        val w = World().apply { elapsed = 5 * 86_400_000L }
        var n = 0
        w.air = { p -> n++; when { n % 17 == 0 -> null; n % 23 == 0 -> p.copyOf().also { it[5] = (it[5] + 1).toByte() }; else -> p } }
        val r = w.reader(); r.start()
        w.run(r, 7200)
        w.air = { it }
        w.run(r, 600)
        assertComplete(records(), w.newest)
    }

    @Test fun `resposta da apresentacao estragada - tenta de novo em segundos`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000 }
        val r = w.reader(); r.start()
        w.run(r, 120)
        var spoil = true
        w.air = { p -> if (spoil) { spoil = false; p.copyOf().also { it[1] = (it[1] + 1).toByte() } } else p }
        val sent = w.sent.size
        w.drop(); w.run(r, 30)
        assertFalse("o pacote foi estragado", spoil)
        assertEquals("apresentou-se de novo e pediu os registros", listOf(1, 1, 0xF0, 8),
            w.sent.drop(sent).map { it.plain[1].toInt() and 0xFF })
        w.run(r, 90)
        assertComplete(records(), w.newest)
    }

    @Test fun `log guarda os comandos e os pacotes ao vivo por inteiro`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000 }
        val r = w.reader(); r.start()
        w.run(r, 130)
        fun hex(message: String) = w.logged.filter { it.first == message }.map { (_, extras) ->
            (extras.getValue("hex") as String).split(" ").map { it.toInt(16).toByte() }.toByteArray() }
        assertEquals(w.sent.map { it.wire.toList() }, hex("Comando enviado").map { it.toList() })
        val live = SibionicsV120Frames.decode(hex("Registros em dia").last()) as V120Reply.Data
        assertEquals(w.newest, live.records.last().index)
    }

    @Test fun `registro que nao existe mais no transmissor nao prende a leitura`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000; firstAvailable = 40 }
        val r = w.reader(); r.start()
        w.run(r, 900)
        assertComplete(records(), w.newest, from = 40)
        assertEquals(39, r.status.missing)
        assertTrue("sem reconexão sem fim: ${w.opened.size}", w.opened.size <= 4)
    }

    @Test fun `sensor trocado no app oficial - duas sessoes, sem misturar`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000 }
        val r = w.reader(); r.start()
        w.run(r, 300)
        val oldCount = records(1).size
        w.startSecs = w.realSecs; w.drop()
        w.run(r, 3600)
        assertEquals(oldCount, records(1).size)
        val second = records(2)
        assertEquals((1..w.newest).toList(), second.map { it.idx })
        val stored = db.dao().latest("P225043KMM")!!
        assertEquals(2L, stored.id)
        assertEquals("ninguém leu a caixa nova", "", stored.sensorCode)
        assertEquals(w.startSecs, r.status.startSecs)
        // Agora a pessoa lê a caixa: a sessão sem código recebe o código.
        w.close(); w.events.clear()
        w.reader(code = "SENSORBBBBBBBB").start()
        assertEquals("SENSORBBBBBBBB", db.dao().latest("P225043KMM")!!.sensorCode)
    }

    @Test fun `sensor trocado e transmissor que ignora pedido adiante - descobre sozinho`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000; ignoresFuture = true }
        val r = w.reader(); r.start()
        w.run(r, 300)
        w.startSecs = w.realSecs; w.drop()
        w.run(r, 240)
        assertEquals((1..w.newest).toList(), records(2).map { it.idx })
        assertEquals(EcoStatus.Phase.RECEIVING, r.status.phase)
        assertFalse("troca não é relógio errado", EcoStatus.Phase.WRONG_CLOCK in w.statuses)
    }

    @Test fun `hora do transmissor que pula de um lado para o outro nao vira reconexao sem fim`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000 }
        val r = w.reader(); r.start()
        w.run(r, 120)
        val opened = w.opened.size
        // Cada conexão mostra outro início: é o que se veria com o relógio sendo acertado para lá e para cá.
        var seen = opened
        w.run(r, 3600) { if (w.opened.size > seen) { seen = w.opened.size; w.startSecs = if (seen % 2 == 0) START else START + 3_600 } }
        assertTrue("reconexões em uma hora: ${w.opened.size - opened}", w.opened.size - opened < 40)
    }

    @Test fun `conferir a troca com o mesmo sensor nao baixa tudo de novo`() = runBlocking {
        val w = World().apply { elapsed = 86_400_000L }
        val r = w.reader(); r.start()
        w.run(r, 300)
        w.dropsAfterAuth = true; w.drop(); w.run(r, 90); w.dropsAfterAuth = false
        val packets = w.packets
        w.run(r, 300)
        assertTrue("só o que faltava, mais a conferência: ${w.packets - packets}", w.packets - packets < 150)
        assertComplete(records(), w.newest)
        assertEquals(w.newest + 1, db.dao().latest("P225043KMM")!!.nextIndex)
    }

    @Test fun `caixa errada lida primeiro - ler a certa corrige o codigo do sensor em uso`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000 }
        val wrong = w.reader(code = "SENSORAAAAAAAA"); wrong.start()
        w.run(wrong, 120)
        w.close(); w.events.clear()
        val r = w.reader(code = "SENSORBBBBBBBB"); r.start()
        w.run(r, 300)
        val now = db.dao().latest("P225043KMM")!!
        assertEquals("o mesmo sensor, com o código certo", 1L to "SENSORBBBBBBBB", now.id to now.sensorCode)
        assertComplete(records(1), w.newest)
        assertTrue(w.sent.none { it.changesSensor })
    }

    // ── Iniciar sensor ─────────────────────────────────────────────────────────

    private fun World.changes() = sent.filter { it.changesSensor }.map { it.name }

    @Test fun `sensor novo em transmissor livre - inicia, e le desde o primeiro minuto`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000; running = false }
        val r = w.reader(request = EcoStartRequest(w.nowSecs())); r.start()
        w.run(r, 20)
        assertEquals(EcoStatus.Phase.STARTED, r.status.phase)
        assertEquals(1, w.started)
        w.run(r, 600)
        assertEquals(listOf("iniciar sensor"), w.changes())
        assertEquals(1, w.started)
        assertTrue(w.newest in 9..11)
        assertEquals((1..w.newest).toList(), records().map { it.idx })
        assertEquals("SENSORAAAAAAAA", db.dao().latest("P225043KMM")!!.sensorCode)
    }

    @Test fun `transmissor com o sensor antigo - nao encerra sozinho, para e diz qual e`() = runBlocking {
        val w = World().apply { elapsed = 5 * 86_400_000L }
        val r = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs())); r.start()
        w.run(r, 600)
        assertEquals(EcoStatus.Phase.BUSY, r.status.phase)
        assertEquals(START, r.status.busySince)
        w.run(r, 3600)
        assertEquals("sem resposta da pessoa, o pedido vence e o sensor de antes volta a ser lido", EcoStatus.Phase.START_EXPIRED, r.status.phase)
        assertEquals("só tentou iniciar, o que o transmissor recusa sem mudar nada", listOf("iniciar sensor"), w.changes())
        assertTrue(w.running && w.startSecs == START)
        assertTrue("o antigo não pode ficar com o código do novo", records().isEmpty())
        assertEquals(Long.MAX_VALUE, r.waitMs())
        assertEquals(0, w.started)
    }

    @Test fun `com a autorizacao da pessoa - encerra o antigo e inicia o novo`() = runBlocking {
        val w = World().apply { elapsed = 14 * 86_400_000L }
        val old = w.reader(); old.start(); w.run(old, 1800)
        val oldCount = records(1).size
        w.close(); w.events.clear()
        val r = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs(), endSessionStart = START)); r.start()
        w.run(r, 900)
        assertEquals(listOf("iniciar sensor", "encerrar sensor", "iniciar sensor"), w.changes())
        assertEquals("o histórico do antigo fica como estava", oldCount, records(1).size)
        assertEquals((1..w.newest).toList(), records(2).map { it.idx })
        assertEquals("SENSORBBBBBBBB", db.dao().latest("P225043KMM")!!.sensorCode)
        assertEquals(w.startSecs, r.status.startSecs)
    }

    @Test fun `autorizacao de encerrar vale so para aquele sensor`() = runBlocking {
        val w = World(startSecs = START + 86_400).apply { elapsed = 5 * 86_400_000L }
        val r = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs(), endSessionStart = START)); r.start()
        w.run(r, 600)
        assertEquals(EcoStatus.Phase.BUSY, r.status.phase)
        assertEquals(START + 86_400, r.status.busySince)
        assertFalse("encerrar sensor" in w.changes())
    }

    @Test fun `app fechado logo depois de iniciar - reconhece o sensor novo e nao encerra`() = runBlocking {
        for (seconds in listOf(12, 200)) {
            db.clearAllTables()
            val w = World().apply { elapsed = 7_200_000; running = false }
            // A resposta do início se perde no ar: o app nem sabe que o sensor começou.
            w.air = { p -> if (SibionicsV120Frames.crypt(p)[1].toInt() == 7) null else p }
            val request = EcoStartRequest(w.nowSecs(), endSessionStart = START)
            val first = w.reader(request = request); first.start()
            w.run(first, seconds)
            assertTrue(w.running)
            val began = w.startSecs
            w.air = { it }; w.close(); w.events.clear()
            val r = w.reader(request = request); r.start()
            w.run(r, 400)
            assertFalse("aos $seconds s", "encerrar sensor" in w.changes())
            assertEquals(began, w.startSecs)
            assertEquals(1, w.started)
            assertEquals("a glicemia depende dos primeiros registros", setOf(1), w.oldestSeen.toSet())
            assertEquals((1..w.newest).toList(), db.dao().records(db.dao().latest("P225043KMM")!!.id).map { it.idx })
        }
    }

    @Test fun `transmissor recusa iniciar - tenta tres vezes, para e avisa`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000; running = false; refusesStart = true }
        val r = w.reader(request = EcoStartRequest(w.nowSecs())); r.start()
        w.run(r, 600)
        assertEquals(EcoStatus.Phase.START_REFUSED, r.status.phase)
        assertEquals(List(3) { "iniciar sensor" }, w.changes())
    }

    // Encerrar um sensor não tem volta: nada pode sair sem um toque recente da pessoa, nem valer duas vezes.

    @Test fun `pedido vencido - nada e enviado, nem com autorizacao de encerrar`() = runBlocking {
        for (busy in listOf(true, false)) {
            val w = World().apply { elapsed = 5 * 86_400_000L; running = busy }
            val asked = w.nowSecs() - EcoStartFlow.VALID_SECS - 1
            val r = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(asked, endSessionStart = if (busy) START else 0L)); r.start()
            w.run(r, 3600)
            assertEquals("com sensor no transmissor: $busy", EcoStatus.Phase.START_EXPIRED, r.status.phase)
            assertTrue(w.changes().isEmpty())
            assertEquals(busy, w.running)
            assertEquals(Long.MAX_VALUE, r.waitMs())
        }
    }

    @Test fun `transmissor nao aparece - o pedido vence sozinho e o sensor antigo segue vivo`() = runBlocking {
        val w = World().apply { elapsed = 86_400_000L; inRange = false }
        val r = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs(), endSessionStart = START)); r.start()
        w.run(r, 890)
        assertEquals(EcoStatus.Phase.CONNECTING, r.status.phase)
        w.run(r, 15)
        assertEquals(EcoStatus.Phase.START_EXPIRED, r.status.phase)
        w.inRange = true
        w.run(r, 600)
        assertEquals(EcoStatus.Phase.START_EXPIRED, r.status.phase)
        assertTrue(w.changes().isEmpty() && w.running)
    }

    @Test fun `celular dormiu esperando o registro - a hora e conferida antes de encerrar`() = runBlocking {
        for (known in listOf(true, false)) {
            val w = World().apply { elapsed = 86_400_000L; pageSize = 5000 } // sem fim de página: mudo, mas conectado
            // O registro (ou o fim do prazo, se ele nunca chega) só é tratado uma hora depois.
            w.air = { p -> if (SibionicsV120Frames.crypt(p)[1].toInt() != 8) p else { w.phoneClockOffset = 3600; p.takeIf { known } } }
            val r = w.reader(code = "SENSORBBBBBBBB",
                request = EcoStartRequest(w.nowSecs(), endSessionStart = if (known) START else EcoStartRequest.UNKNOWN_START)); r.start()
            w.run(r, 300)
            assertEquals("com data: $known", EcoStatus.Phase.START_EXPIRED, r.status.phase)
            assertFalse("encerrar sensor" in w.changes())
            assertTrue(w.running)
        }
    }

    @Test fun `desistir com o inicio em duvida - so confere, e le o sensor novo se ele comecou`() = runBlocking {
        for (began in listOf(true, false)) {
            db.clearAllTables()
            val w = World().apply { elapsed = 86_400_000L; running = false; refusesStart = !began }
            w.air = { p -> if (SibionicsV120Frames.crypt(p)[1].toInt() == 7) null else p }
            val asked = w.nowSecs()
            val r = w.reader(request = EcoStartRequest(asked)); r.start()
            assertFalse(r.startUnsure)
            w.run(r, 12)
            assertTrue("0x07 enviado, resposta perdida", r.startUnsure)
            w.close(); w.events.clear(); w.sent.clear()
            val again = w.reader(request = EcoStartRequest(asked, confirmedSecs = 0)); again.start()
            w.run(again, 400)
            assertTrue("nenhum comando depois de desistir", w.changes().isEmpty())
            assertEquals(if (began) EcoStatus.Phase.RECEIVING else EcoStatus.Phase.START_EXPIRED, again.status.phase)
            assertFalse(again.startUnsure)
        }
        // Tentar de novo não esquece a dúvida: desistir antes de reconectar também precisa conferir.
        assertTrue(World().reader(request = EcoStartRequest(100, confirmedSecs = 300)).startUnsure)
        assertFalse(World().reader(request = EcoStartRequest(100, confirmedSecs = 300, endSessionStart = 7)).startUnsure)
    }

    @Test fun `relogio do celular voltou - o pedido tambem vence`() = runBlocking {
        val w = World().apply { elapsed = 86_400_000L }
        val r = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs() + 3600, endSessionStart = START)); r.start()
        w.run(r, 300)
        assertEquals(EcoStatus.Phase.START_EXPIRED, r.status.phase)
        assertTrue(w.changes().isEmpty())
    }

    @Test fun `pedido vencido, mas o sensor novo ja tinha comecado - so le`() = runBlocking {
        val w = World(startSecs = START + 86_400).apply { elapsed = 86_400_000L + 3_600_000 }
        val r = w.reader(request = EcoStartRequest(START + 86_400 - 5, endSessionStart = START)); r.start()
        w.run(r, 120)
        assertEquals(EcoStatus.Phase.RECEIVING, r.status.phase)
        assertTrue(w.changes().isEmpty())
        assertEquals(1, w.started)
        assertEquals("nunca começa do meio: sem os primeiros não há glicemia", setOf(1), w.oldestSeen.toSet())
        assertEquals((1..w.newest).toList(), records().map { it.idx })
    }

    @Test fun `autorizacao serve uma vez so - transmissor que nao encerra volta a perguntar`() = runBlocking {
        val w = World().apply { elapsed = 86_400_000L; ignoresEnd = true }
        val r = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs(), endSessionStart = START)); r.start()
        w.run(r, 800)
        assertEquals(EcoStatus.Phase.BUSY, r.status.phase)
        assertFalse("ele segue lá: a tela não pode dizer que foi encerrado", r.status.endedOld)
        assertEquals(1, w.changes().count { it == "encerrar sensor" })
        assertEquals(1, w.endUsed)
        assertEquals(0, w.started)
    }

    @Test fun `autorizacao para um sensor sem data nao encerra um com data`() = runBlocking {
        val w = World().apply { elapsed = 86_400_000L }
        val r = w.reader(code = "SENSORBBBBBBBB",
            request = EcoStartRequest(w.nowSecs(), endSessionStart = EcoStartRequest.UNKNOWN_START)); r.start()
        w.run(r, 300)
        assertEquals(EcoStatus.Phase.BUSY, r.status.phase)
        assertEquals(START, r.status.busySince)
        assertFalse("encerrar sensor" in w.changes())
    }

    @Test fun `aviso de encerrar antes da confirmacao do inicio - o sensor novo vale`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000; running = false; asksResetFirst = true }
        val r = w.reader(request = EcoStartRequest(w.nowSecs())); r.start()
        w.run(r, 300)
        assertEquals(EcoStatus.Phase.RECEIVING, r.status.phase)
        assertEquals(listOf("iniciar sensor"), w.changes())
        assertEquals(1, w.started)
    }

    @Test fun `chave errada ao iniciar - para depois de tres conexoes sem encerrar nada`() = runBlocking {
        val w = World().apply { elapsed = 86_400_000L; dropsOnRequest = true }
        val r = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs(), endSessionStart = START)); r.start()
        w.run(r, 800)
        assertEquals(EcoStatus.Phase.REFUSED, r.status.phase)
        assertEquals(3, w.opened.size)
        assertFalse("encerrar sensor" in w.changes())
    }

    @Test fun `some depois de encerrar - volta a procurar, e o novo comeca se der tempo`() = runBlocking {
        val w = World().apply { elapsed = 86_400_000L }
        val r = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs(), endSessionStart = START)); r.start()
        w.run(r, 600) { if ("encerrar sensor" in w.changes()) w.inRange = false }
        assertFalse(w.running)
        assertEquals("uma tentativa direta, e o resto com o Android", listOf(EcoConnect.SCAN, EcoConnect.DIRECT, EcoConnect.WAIT), w.opened.take(3))
        w.inRange = true
        w.run(r, 250)
        assertEquals(EcoStatus.Phase.RECEIVING, r.status.phase)
        assertEquals(listOf("iniciar sensor", "encerrar sensor", "iniciar sensor"), w.changes())
    }

    @Test fun `antigo encerrado e novo recusado - a situacao diz as duas coisas`() = runBlocking {
        val w = World().apply { elapsed = 86_400_000L }
        val r = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs(), endSessionStart = START)); r.start()
        w.run(r, 600) { if ("encerrar sensor" in w.changes()) w.refusesStart = true }
        assertEquals(EcoStatus.Phase.START_REFUSED, r.status.phase)
        assertTrue(r.status.endedOld)
        // Tentar de novo não esquece que o antigo já foi encerrado, até o novo começar.
        w.close(); w.events.clear(); w.sent.clear()
        val again = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs(), endedOld = true)); again.start()
        w.run(again, 100)
        assertTrue(again.status.phase == EcoStatus.Phase.START_REFUSED && again.status.endedOld)
        w.refusesStart = false; w.close(); w.events.clear()
        val last = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs(), endedOld = true)); last.start()
        w.run(last, 100)
        assertTrue(last.status.phase == EcoStatus.Phase.RECEIVING && !last.status.endedOld)
    }

    @Test fun `sensor novo so apaga o comeco repetido, e corrigir o codigo avisa qual glicemia nao vale`() = runBlocking {
        val replaced = mutableListOf<Pair<String, Long>>()
        val s = RoomEcoRecordStore(db.dao()) { code, start -> replaced += code to start }
        for (start in listOf(START - 86_400, START + 60, START + 86_400)) s.open("P225043KMM", start, "SENSORAAAAAAAA")
        s.startOver("P225043KMM", START)
        assertEquals(START + 86_400, db.dao().latest("P225043KMM")!!.startSecs)
        assertEquals(null, db.dao().near("P225043KMM", START + 60, 10))
        assertEquals(START - 86_400, db.dao().near("P225043KMM", START - 86_400, 10)!!.startSecs)
        s.open("P225043KMM", START + 86_405, "SENSORBBBBBBBB")
        s.open("P225043KMM", START + 86_405, "SENSORBBBBBBBB")
        assertEquals(listOf("SENSORAAAAAAAA" to START + 86_400), replaced)
    }

    @Test fun `iniciado de novo minutos depois - nao mistura com o comeco anterior`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000; running = false }
        val first = w.reader(request = EcoStartRequest(w.nowSecs())); first.start()
        w.run(first, 300)
        val began = w.startSecs
        w.close(); w.events.clear()
        val r = w.reader(code = "SENSORBBBBBBBB", request = EcoStartRequest(w.nowSecs(), endSessionStart = began)); r.start()
        w.run(r, 300)
        val now = db.dao().latest("P225043KMM")!!
        assertEquals("SENSORBBBBBBBB", now.sensorCode)
        assertEquals((1..w.newest).toList(), db.dao().records(now.id).map { it.idx })
        assertEquals(now.startSecs + 60, db.dao().records(now.id).first().timeSecs)
    }

    @Test fun `mesmo codigo iniciado de novo e app fechado antes do primeiro registro - fica com a sessao nova`() = runBlocking {
        val w = World().apply { elapsed = 86_400_000L }
        val old = w.reader(); old.start()
        w.run(old, 60)
        w.close(); w.events.clear(); w.running = false
        val first = w.reader(request = EcoStartRequest(w.nowSecs())); first.start()
        w.run(first, 20)
        assertEquals(EcoStatus.Phase.STARTED, first.status.phase)
        assertEquals("o pedido já foi dado como cumprido", 1, w.started)
        w.close(); w.events.clear()
        val r = w.reader(); r.start()
        w.run(r, 400)
        val now = db.dao().latest("P225043KMM")!!
        assertEquals("sem o código não haveria glicemia", "SENSORAAAAAAAA" to w.startSecs, now.sensorCode to now.startSecs)
        assertEquals((1..w.newest).toList(), db.dao().records(now.id).map { it.idx })
        assertEquals(listOf("iniciar sensor"), w.changes())
    }

    @Test fun `transmissor conta o inicio de outra hora - o sensor iniciado aqui nao perde o codigo`() = runBlocking {
        val w = World().apply { elapsed = 86_400_000L; running = false }
        val r = w.reader(request = EcoStartRequest(w.nowSecs())); r.start()
        w.run(r, 20)
        assertEquals(EcoStatus.Phase.STARTED, r.status.phase)
        w.startSecs -= 1_200
        w.run(r, 400)
        val all = db.dao().latest("P225043KMM")!!
        assertEquals("SENSORAAAAAAAA" to w.startSecs, all.sensorCode to all.startSecs)
        assertEquals((1..w.newest).toList(), db.dao().records(all.id).map { it.idx })
    }

    @Test fun `hora errada no celular - nao grava nada e tenta de novo depois`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000; phoneClockOffset = -86_400 }
        val r = w.reader(); r.start()
        w.run(r, 120)
        assertEquals(EcoStatus.Phase.WRONG_CLOCK, r.status.phase)
        assertTrue(records().isEmpty())
        w.phoneClockOffset = 0
        w.run(r, 400)
        assertComplete(records(), w.newest)
    }

    @Test fun `erro ao gravar - o registro nao se perde`() = runBlocking {
        var broken = true
        val failing = object : EcoRecordStore by store {
            override suspend fun save(sessionId: Long, records: List<EcoRecord>, nextIndex: Int): Int {
                if (broken) throw java.io.IOException("disco cheio")
                return store.save(sessionId, records, nextIndex)
            }
        }
        val w = World(store = failing).apply { elapsed = 7_200_000 }
        val r = w.reader(); r.start()
        w.run(r, 60)
        assertTrue(records().isEmpty())
        broken = false
        w.run(r, 120)
        assertComplete(records(), w.newest)
    }

    @Test fun `aviso atrasado da conexao anterior nao derruba a atual`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000 }
        val r = w.reader(); r.start()
        w.run(r, 120)
        val opened = w.opened.size
        r.on(EcoEvent.Lost(0)); r.on(EcoEvent.Packet(0, byteArrayOf(1, 2, 3))); r.on(EcoEvent.BluetoothOn)
        assertEquals(opened, w.opened.size)
        assertEquals(EcoStatus.Phase.RECEIVING, r.status.phase)
    }

    @Test fun `transmissor sumido - alterna espera e busca, sem prazo final`() = runBlocking {
        val w = World().apply { elapsed = 7_200_000; inRange = false }
        val r = w.reader(); r.start()
        w.run(r, 86_400)
        assertEquals(listOf(EcoConnect.SCAN, EcoConnect.WAIT, EcoConnect.SCAN, EcoConnect.WAIT), w.opened.take(4))
        assertTrue("um dia inteiro: ${w.opened.size}", w.opened.size in 100..250)
        assertFalse(r.waitMs() == Long.MAX_VALUE)
    }

    private companion object {
        const val MAC = "AA:BB:CC:DD:EE:FF"
        const val START = 1_790_000_000L
    }
}
