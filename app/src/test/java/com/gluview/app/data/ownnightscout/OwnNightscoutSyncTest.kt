package com.gluview.app.data.ownnightscout

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.data.local.AppDatabase
import com.gluview.app.data.local.entity.EventLogEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Plano 27, E5 — envio ao Nightscout próprio de ponta a ponta contra um Nightscout de mentira em
 * HTTP local ([FakeNightscoutServer]) e o banco Room de verdade (em memória): fila sem buraco nem
 * repetição, servidor caído, segredo errado, fonte nuvem, troca de servidor e diário (cria, edita,
 * apaga, inclusive no modo só local, em que o diário apaga na hora o que nunca foi à nuvem).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OwnNightscoutSyncTest {

    private class FakeStore(var settings: OwnNsSettings, var secret: String) : OwnNsStore {
        var cursor = "" to 0L
        var diaryUrlValue = ""
        var lastError = ""
        var lastOk = 0L
        var cloud = false
        override suspend fun settings() = settings
        override suspend fun credential() = secret
        override suspend fun cursor() = cursor
        override suspend fun saveCursor(url: String, ms: Long) { cursor = url to ms }
        var handled = 0L
        override suspend fun handledUpTo() = handled
        override suspend fun saveHandledUpTo(ms: Long) { handled = ms }
        override suspend fun diaryUrl() = diaryUrlValue
        override suspend fun saveDiaryUrl(url: String) { diaryUrlValue = url }
        override suspend fun saveResult(atMs: Long, error: String) { if (error.isEmpty()) { lastOk = atMs; lastError = "" } else lastError = error }
        override suspend fun fromCloud() = cloud
        override suspend fun owner() = ""
    }

    private class FakeSource : OwnNsSource {
        val rows = mutableListOf<OwnNsReadingQueue.Row>()
        override suspend fun readings(fromMs: Long) = rows.filter { it.dateMs >= fromMs }
        override suspend fun describe(entries: List<EventLogEntity>) = entries.associate { it.uuid to "nota ${it.uuid}" }
    }

    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var ns: FakeNightscoutServer
    private lateinit var store: FakeStore
    private val source = FakeSource()
    private lateinit var sync: OwnNightscoutSync
    private val now = 1_765_000_000_000L
    private val min5 = 5 * 60_000L

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        ns = FakeNightscoutServer(secret = "segredo-do-teste-123", token = "app-token-1")
        store = FakeStore(OwnNsSettings(enabled = true, url = ns.url), "segredo-do-teste-123")
        sync = OwnNightscoutSync(store, source, db.eventLogDao(), db.ownNsTreatmentDao(), { _, _, _ -> })
    }

    @After fun tearDown() { ns.close(); db.close() }

    private fun reading(ms: Long, sgv: Double = 110.0) = OwnNsReadingQueue.Row(ms, sgv, "Flat")

    @Test fun `leituras vao uma vez cada sem buraco e com device GluView`() = runBlocking {
        source.rows += listOf(reading(now - 3 * min5), reading(now - 2 * min5), reading(now - min5))
        assertEquals(OwnNightscoutSync.Result.OK, sync.onNewReading(now))
        assertEquals(3, ns.entries.size)
        assertEquals(1, ns.requestCount("POST /api/v1/entries"))
        assertEquals(ns.url to now - min5, store.cursor)
        assertTrue(ns.entries.values.all { it.getString("device") == "GluView" && it.getString("type") == "sgv" })

        // Sem leitura nova: nada sai.
        sync.onNewReading(now + 1000)
        assertEquals(1, ns.requestCount("POST /api/v1/entries"))

        // Leitura nova: só ela.
        source.rows += reading(now, 130.0)
        sync.onNewReading(now + 2000)
        assertEquals(4, ns.entries.size)
        assertEquals(2, ns.requestCount("POST /api/v1/entries"))
        assertEquals(130, ns.entries["$now|sgv"]!!.getInt("sgv"))
        assertTrue(store.lastOk > 0)
    }

    @Test fun `servidor caido segura o cursor e depois manda o que faltou sem repetir`() = runBlocking {
        source.rows += listOf(reading(now - 2 * min5), reading(now - min5))
        ns.failNext += 502
        assertEquals(OwnNightscoutSync.Result.FAILED, sync.onNewReading(now))
        assertEquals("http 502", store.lastError)
        assertEquals(0L, store.cursor.second)
        assertEquals(0, ns.entries.size)

        source.rows += reading(now)
        assertEquals(OwnNightscoutSync.Result.OK, sync.onNewReading(now + 1000))
        assertEquals(3, ns.entries.size)
        assertEquals("", store.lastError)
        assertEquals(now, store.cursor.second)
    }

    @Test fun `sem rede guarda erro de conexao`() = runBlocking {
        source.rows += reading(now)
        ns.close()
        assertEquals(OwnNightscoutSync.Result.FAILED, sync.onNewReading(now))
        assertEquals(OwnNsError.NETWORK, OwnNsError.kind(store.lastError))
    }

    @Test fun `segredo errado vira erro de acesso e token tambem funciona`() = runBlocking {
        source.rows += reading(now)
        store.secret = "errado"
        assertEquals(OwnNightscoutSync.Result.FAILED, sync.onNewReading(now))
        assertEquals(OwnNsError.AUTH, store.lastError)

        store.settings = store.settings.copy(auth = OwnNsAuth.TOKEN)
        store.secret = "app-token-1"
        assertEquals(OwnNightscoutSync.Result.OK, sync.onNewReading(now))
        assertEquals(1, ns.entries.size)
    }

    @Test fun `leitura que veio da nuvem nao volta e o cursor acompanha o relogio`() = runBlocking {
        source.rows += reading(now - min5)
        store.cloud = true
        assertEquals(OwnNightscoutSync.Result.SKIPPED, sync.onNewReading(now))
        assertEquals(0, ns.requestCount("POST"))
        assertEquals(ns.url to now, store.cursor)
        // Voltou para o sensor local: só o que vier depois.
        store.cloud = false
        source.rows += reading(now + min5)
        sync.onNewReading(now + min5)
        assertEquals(listOf("${now + min5}|sgv"), ns.entries.keys.toList())
    }

    @Test fun `desligado ou sem glicemia nao manda nada`() = runBlocking {
        source.rows += reading(now)
        store.settings = store.settings.copy(sendGlucose = false)
        assertEquals(OwnNightscoutSync.Result.SKIPPED, sync.onNewReading(now))
        store.settings = store.settings.copy(sendGlucose = true, enabled = false)
        assertEquals(OwnNightscoutSync.Result.SKIPPED, sync.onNewReading(now))
        assertEquals(0, ns.requestCount("POST"))
    }

    @Test fun `outro servidor comeca do zero dentro das 24 h`() = runBlocking {
        source.rows += listOf(reading(now - min5), reading(now))
        sync.onNewReading(now)
        FakeNightscoutServer("segredo-do-teste-123").use { other ->
            store.settings = store.settings.copy(url = other.url)
            sync.onNewReading(now + 1000)
            assertEquals(2, other.entries.size)
            assertEquals(other.url to now, store.cursor)
        }
    }

    @Test fun `mais de 100 pendentes vao em lotes e param na primeira falha`() = runBlocking {
        (1..250).forEach { source.rows += reading(now - (250 - it) * 60_000L) }
        assertEquals(OwnNightscoutSync.Result.OK, sync.onNewReading(now))
        assertEquals(3, ns.requestCount("POST /api/v1/entries"))
        assertEquals(250, ns.entries.size)
    }

    // ── Diário ──

    private suspend fun addDiary(uuid: String, at: Long, value: Double = 30.0, updated: Long = at): EventLogEntity {
        val e = EventLogEntity(occurredAt = at, type = "meal", value = value, uuid = uuid, updatedAt = updated)
        db.eventLogDao().insert(e)
        return db.eventLogDao().getByUuid(uuid)!!
    }

    @Test fun `diario cria edita e apaga no Nightscout mesmo no modo so local`() = runBlocking {
        addDiary("ref-1", now - 3_600_000)
        addDiary("ref-2", now - 1_800_000, value = 45.0)
        assertEquals(OwnNightscoutSync.Result.OK, sync.syncDiary(now))
        assertEquals(2, ns.treatments.size)
        val t1 = ns.treatments.values.first { it.getString("identifier") == "ref-1" }
        assertEquals("GluView", t1.getString("enteredBy"))
        assertEquals("Carb Correction", t1.getString("eventType"))
        assertEquals(30, t1.getInt("carbs"))
        assertEquals("nota ref-1", t1.getString("notes"))
        assertEquals(2, db.ownNsTreatmentDao().getAll().size)

        // Nada mudou: nenhuma chamada nova.
        val before = ns.requests.size
        sync.syncDiary(now + 1)
        assertEquals(before, ns.requests.size)

        // Editou o ref-2 (mesmo horário, outro valor): apaga o de lá e cria de novo.
        val e2 = db.eventLogDao().getByUuid("ref-2")!!
        db.eventLogDao().update(e2.copy(value = 50.0, updatedAt = now + 10))
        sync.syncDiary(now + 20)
        assertEquals(2, ns.treatments.size)
        assertEquals(50, ns.treatments.values.first { it.getString("identifier") == "ref-2" }.getInt("carbs"))
        assertEquals(1, ns.requestCount("DELETE"))

        // Apagou o ref-1 (modo só local: some do banco na hora).
        db.eventLogDao().hardDelete(db.eventLogDao().getByUuid("ref-1")!!.id)
        sync.syncDiary(now + 30)
        assertEquals(listOf("ref-2"), ns.treatments.values.map { it.getString("identifier") })
        assertEquals(listOf("ref-2"), db.ownNsTreatmentDao().getAll().map { it.uuid })
    }

    @Test fun `apagado pendente da nuvem tambem sai do Nightscout e o do AAPS nunca vai`() = runBlocking {
        addDiary("ref-1", now - 60_000)
        db.eventLogDao().insert(EventLogEntity(occurredAt = now - 30_000, type = "meal", value = 20.0, uuid = "aaps-1",
            source = EventLogEntity.SOURCE_AAPS))
        sync.syncDiary(now)
        assertEquals(listOf("ref-1"), ns.treatments.values.map { it.getString("identifier") })
        val e = db.eventLogDao().getByUuid("ref-1")!!
        db.eventLogDao().update(e.copy(deleted = true, dirty = true, remoteId = "glusync-1"))
        sync.syncDiary(now + 1)
        assertTrue(ns.treatments.isEmpty())
    }

    @Test fun `registro antigo sai da lista de ligacoes sem ser apagado la`() = runBlocking {
        val day = 24 * 3_600_000L
        addDiary("ref-1", now - 20 * day); sync.syncDiary(now)
        sync.syncDiary(now + 40 * day)
        assertEquals("fora da janela, mas ainda existe aqui", 1, db.ownNsTreatmentDao().getAll().size)
        sync.syncDiary(now + 110 * day)
        assertEquals(0, db.ownNsTreatmentDao().getAll().size)
        assertEquals(1, ns.treatments.size); assertEquals(0, ns.requestCount("DELETE"))
    }

    @Test fun `servidor que nao devolve id apaga procurando pelo identifier`() = runBlocking {
        ns.returnIds = false
        addDiary("ref-1", now - 60_000)
        sync.syncDiary(now)
        assertEquals(null, db.ownNsTreatmentDao().getAll().single().nsId)
        db.eventLogDao().hardDelete(db.eventLogDao().getByUuid("ref-1")!!.id)
        assertEquals(OwnNightscoutSync.Result.OK, sync.syncDiary(now + 1))
        assertTrue(ns.treatments.isEmpty())
        assertEquals(1, ns.requestCount("GET /api/v1/treatments.json"))
    }

    @Test fun `servidor que ignora o filtro nao faz apagar o registro errado`() = runBlocking {
        ns.returnIds = false
        ns.findMode = "ignore"
        addDiary("ref-1", now - 120_000)
        addDiary("ref-2", now - 60_000)
        sync.syncDiary(now)
        assertEquals(2, ns.treatments.size)
        db.eventLogDao().hardDelete(db.eventLogDao().getByUuid("ref-2")!!.id)
        assertEquals(OwnNightscoutSync.Result.OK, sync.syncDiary(now + 1))
        assertEquals(listOf("ref-1"), ns.treatments.values.map { it.getString("identifier") })
    }

    @Test fun `servidor que recusa o filtro nao trava a fila do diario`() = runBlocking {
        ns.returnIds = false
        ns.findMode = "reject"
        addDiary("ref-1", now - 120_000)
        sync.syncDiary(now)
        db.eventLogDao().hardDelete(db.eventLogDao().getByUuid("ref-1")!!.id)
        addDiary("ref-3", now - 30_000)
        assertEquals(OwnNightscoutSync.Result.OK, sync.syncDiary(now + 1))
        assertEquals(listOf("ref-3"), db.ownNsTreatmentDao().getAll().map { it.uuid })
        assertEquals(2, ns.treatments.size) // o ref-1 fica lá (sem como achar), o ref-3 foi
    }

    @Test fun `falha no diario guarda o erro e tenta de novo depois sem duplicar`() = runBlocking {
        addDiary("ref-1", now - 60_000)
        ns.failNext += 503
        assertEquals(OwnNightscoutSync.Result.FAILED, sync.syncDiary(now))
        assertEquals("http 503", store.lastError)
        assertTrue(db.ownNsTreatmentDao().getAll().isEmpty())
        assertEquals(OwnNightscoutSync.Result.OK, sync.syncDiary(now + 1))
        assertEquals(1, ns.treatments.size)
    }

    @Test fun `leituras recuperadas do sensor depois tambem vao, uma vez so`() = runBlocking {
        fun fromSensor(ms: Long, savedAt: Long) = OwnNsReadingQueue.Row(ms, 110.0, "Flat", savedAt)
        source.rows += fromSensor(now, now); sync.onNewReading(now)
        assertEquals(1, ns.entries.size)
        // O sensor entrega o que mediu enquanto o celular estava longe.
        val later = now + min5
        source.rows += (1..150L).map { fromSensor(now - it * 60_000L, later) }
        source.rows += reading(now - 200 * 60_000L) // não veio do sensor deste celular
        source.rows += fromSensor(later, later)
        assertEquals(151, sync.pending(later).readings)
        ns.failNext += 503
        assertEquals(OwnNightscoutSync.Result.FAILED, sync.onNewReading(later))
        assertEquals(OwnNightscoutSync.Result.OK, sync.onNewReading(later + 1))
        assertEquals(152, ns.entries.size); assertEquals(ns.url to later, store.cursor)
        assertEquals(0, sync.pending(later + 1).readings)
        val posts = ns.requestCount("POST /api/v1/entries")
        sync.onNewReading(later + 2)
        assertEquals("nada repetido", posts, ns.requestCount("POST /api/v1/entries"))
    }

    @Test fun `o que chegou com a fonte na nuvem nao vai como atrasado depois`() = runBlocking {
        store.cloud = true; sync.onNewReading(now)
        source.rows += OwnNsReadingQueue.Row(now - min5, 110.0, "Flat", now - 1000)
        store.cloud = false
        assertEquals(OwnNightscoutSync.Result.OK, sync.onNewReading(now + 1000)); assertEquals(0, ns.entries.size)
    }

    @Test fun `fila mostrada na tela`() = runBlocking {
        source.rows += listOf(reading(now - min5), reading(now))
        addDiary("ref-1", now - 60_000)
        assertEquals(OwnNightscoutSync.Pending(2, 1), sync.pending(now))
        sync.onNewReading(now); sync.syncDiary(now)
        assertEquals(OwnNightscoutSync.Pending(0, 0), sync.pending(now))
    }

    // ── Testar conexão ──

    @Test fun `testar conexao reconhece o servidor e o acesso`() = runBlocking {
        val ok = sync.test(OwnNsConfig(ns.url, OwnNsAuth.SECRET, "segredo-do-teste-123")) as OwnNightscoutSync.TestResult.Ok
        assertEquals("NS de teste", ok.info.name)
        assertEquals(OwnNsPayload.Access.WRITE, ok.access)
        val bad = sync.test(OwnNsConfig(ns.url, OwnNsAuth.SECRET, "errado")) as OwnNightscoutSync.TestResult.Ok
        assertEquals(OwnNsPayload.Access.DENIED, bad.access)
        val token = sync.test(OwnNsConfig(ns.url, OwnNsAuth.TOKEN, "app-token-1")) as OwnNightscoutSync.TestResult.Ok
        assertEquals(OwnNsPayload.Access.WRITE, token.access)
        ns.failNext += 404
        assertEquals(OwnNightscoutSync.TestResult.NotNightscout(404), sync.test(OwnNsConfig(ns.url, OwnNsAuth.SECRET, "x")))
        val url = ns.url
        ns.close()
        assertEquals(OwnNightscoutSync.TestResult.Unreachable(OwnNsNetIssue.REFUSED), sync.test(OwnNsConfig(url, OwnNsAuth.SECRET, "x")))
    }
}
