package com.gluview.app.data.diary

import android.app.Application
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.repository.CloudAccessRepository
import com.gluview.app.testing.FakeAndroidKeyStore
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit

/** Diário contra uma nuvem de mentira: a pessoa mexe no registro enquanto ele está sendo enviado. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DiaryCloudSyncTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var sync: DiaryCloudSync
    private val dao get() = store.db.eventLogDao()
    private val cloud = LinkedHashMap<String, JSONObject>()
    private val calls = mutableListOf<String>()
    /** Roda com o pedido já no servidor e a resposta ainda a caminho. */
    private var during: suspend (String, String) -> Unit = { _, _ -> }
    private var refuse: (JSONObject) -> Int = { 0 }
    /** Resposta da lista no lugar da de verdade (código, corpo). */
    private var listAnswer: Pair<Int, String>? = null
    /** Existem no servidor, mas a lista não traz. */
    private val unlisted = mutableSetOf<String>()
    private var serverNow: () -> Long? = System::currentTimeMillis
    private var ids = 0
    private val t0 = System.currentTimeMillis() - 3_600_000L

    @Before fun setUp() = runBlocking<Unit> {
        FakeAndroidKeyStore.install()
        store = ReadingStore(tmp.root)
        store.prefs.saveBaseUrl("https://glusync.test"); store.prefs.saveTokens("t", "r", Long.MAX_VALUE)
        store.prefs.saveUserEmail("a@x"); store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_APPROVED)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request(); val id = r.url.pathSegments.last()
            val body = r.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }?.let(::JSONObject)
            calls += r.method
            var code = body?.let(refuse) ?: 0
            var out = "[]"
            if (code == 0) {
                code = 200
                when (r.method) {
                    "GET" -> if (id != "treatments") {
                        calls += "GET 1"
                        cloud[id]?.let { out = it.toString() } ?: run { code = 404 }
                    } else listAnswer?.let { code = it.first; out = it.second } ?: run { out = page(r.url) }
                    "POST" -> { val new = "id${++ids}"; cloud[new] = body!!; out = "[{\"_id\":\"$new\"}]" }
                    "PUT" -> if (id in cloud) cloud[id] = body!! else code = 404
                    "DELETE" -> if (cloud.remove(id) == null) code = 404
                }
            }
            if (r.method != "GET") runBlocking { during(r.method, id) }
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .apply { serverNow()?.let { header("Date", java.util.Date(it).toInstant().atOffset(java.time.ZoneOffset.UTC)
                    .format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)) } }
                .body(out.toResponseBody("application/json".toMediaType())).build()
        }.build()
        sync = DiaryCloudSync(store.context, Retrofit.Builder().baseUrl("https://glusync.test/").client(http).build(), dao, store.prefs, store.logger)
    }
    @After fun tearDown() = store.close()

    /** Como o servidor: o período pedido, do mais novo para o mais velho, até o limite. */
    private fun page(url: okhttp3.HttpUrl): String {
        val from = url.queryParameter("find[date][\$gte]")?.toLong() ?: 0L
        val to = url.queryParameter("find[date][\$lte]")?.toLong() ?: Long.MAX_VALUE
        return JSONArray(cloud.filterKeys { it !in unlisted }.map { (k, v) -> JSONObject(v.toString()).put("_id", k) }
            .filter { it.getLong("date") in from..to }.sortedByDescending { it.getLong("date") }
            .take(url.queryParameter("count")!!.toInt())).toString()
    }

    /** Outro celular mudou o registro [uuid] na nuvem. */
    private fun editThere(uuid: String, value: Double) = cloud.values.map { it.getJSONObject(DiaryTreatmentMapper.GLUVIEW_KEY) }
        .single { it.getString("uuid") == uuid }.put("value", value).put("updatedAt", t0 + 60_000)
    private fun idOf(uuid: String) = cloud.entries.single { it.value.getJSONObject(DiaryTreatmentMapper.GLUVIEW_KEY).getString("uuid") == uuid }.key

    private suspend fun add(uuid: String, value: Double = 10.0, type: DiaryType = DiaryType.NOTE, source: String = EventLogEntity.SOURCE_MANUAL, at: Long = t0) =
        dao.insert(EventLogEntity(occurredAt = at, type = type.key, value = value, uuid = uuid, source = source, ownerEmail = "a@x", updatedAt = t0))
    private suspend fun edit(uuid: String, value: Double) = dao.getByUuid(uuid)!!.let { dao.update(it.copy(value = value, dirty = true, updatedAt = it.updatedAt + 1000)) }
    private fun values() = cloud.values.map { it.getJSONObject(DiaryTreatmentMapper.GLUVIEW_KEY).getDouble("value") }
    private suspend fun visible() = dao.getAll("a@x").map { it.value }

    @Test fun `corrigir durante o envio nao perde a correcao`() = runBlocking {
        add("n", 10.0)
        during = { m, _ -> if (m == "POST") edit("n", 12.0) }
        sync.sync()
        assertEquals(listOf(12.0), visible())
        sync.sync()
        assertEquals("a correção chegou lá, no mesmo registro", listOf(12.0), values())
        during = { m, _ -> if (m == "PUT") { during = { _, _ -> }; edit("n", 14.0) } }
        edit("n", 13.0); sync.sync(); sync.sync()
        assertEquals(listOf(14.0), values()); assertEquals(listOf(14.0), visible())
        val n = calls.count { it != "GET" }; sync.sync()
        assertEquals("tudo em dia: nada a enviar", n, calls.count { it != "GET" })
    }

    @Test fun `apagar durante o envio nao faz o registro voltar`() = runBlocking {
        add("n")
        during = { m, _ -> if (m == "POST") dao.remove("n", t0 + 5000) }
        sync.sync()
        assertEquals(emptyList<Double>(), visible())
        repeat(2) { sync.sync() }
        assertEquals(0, cloud.size); assertEquals(emptyList<Double>(), visible()); assertNull(dao.getByUuid("n"))
    }

    @Test fun `dose trocada durante o envio vira registro novo, e o antigo sai da nuvem`() = runBlocking {
        add("n", 30.0, DiaryType.MEAL)
        during = { m, _ -> if (m == "POST") { during = { _, _ -> }; edit("n", 45.0) } }
        repeat(2) { sync.sync() }
        assertEquals(listOf(45.0), values()); assertEquals(listOf(45.0), visible())
        assertEquals("o AndroidAPS só conta a dose nova com outro uuid", false,
            cloud.values.single().getJSONObject(DiaryTreatmentMapper.GLUVIEW_KEY).getString("uuid") == "n")
    }

    @Test fun `um registro recusado nao prende os outros`() = runBlocking {
        add("ruim", 1.0, at = t0 - 1000); add("bom", 2.0)
        refuse = { if (it.optJSONObject(DiaryTreatmentMapper.GLUVIEW_KEY)?.optDouble("value") == 1.0) 400 else 0 }
        assertEquals(DiaryCloudSync.Result.OK, sync.sync())
        assertEquals(listOf(2.0), values())
        assertEquals("o recusado continua no celular", setOf(1.0, 2.0), visible().toSet())
        refuse = { 503 }; add("outro", 3.0)
        assertEquals("servidor fora do ar: tenta depois", DiaryCloudSync.Result.FAILED, sync.sync())
    }

    @Test fun `trocar de conta no meio para o envio`() = runBlocking {
        add("um", 1.0, at = t0 - 1000); add("dois", 2.0)
        during = { _, _ -> store.prefs.saveUserEmail("b@x") }
        assertEquals(DiaryCloudSync.Result.FAILED, sync.sync())
        assertEquals(listOf(1.0), values())
    }

    @Test fun `exercicio do Health Connect nunca sai do aparelho`() = runBlocking {
        add("hc-1", 30.0, DiaryType.EXERCISE, EventLogEntity.SOURCE_HEALTH_CONNECT)
        edit("hc-1", 35.0); add("n", 1.0)
        sync.sync()
        assertEquals(listOf(1.0), values())
        assertEquals("nem para o Nightscout próprio", listOf("n"), dao.getLiveForExport("a@x", 0).map { it.uuid })
        assertEquals("mas continua no diário", setOf(35.0, 1.0), visible().toSet())
    }

    @Test fun `exercicio importado e apagado nao volta, e o que ja tinha subido sai de la`() = runBlocking {
        add("hc-1", 30.0, DiaryType.EXERCISE, EventLogEntity.SOURCE_HEALTH_CONNECT)
        dao.remove("hc-1", t0 + 1)
        assertEquals(emptyList<Double>(), visible())
        assertEquals("a marca impede a importação de novo", true, dao.getByUuid("hc-1")?.deleted)
        // Mandado por uma versão antiga.
        add("hc-2", 40.0, DiaryType.EXERCISE); sync.sync(); assertEquals(1, cloud.size)
        dao.getByUuid("hc-2")!!.let { dao.update(it.copy(source = EventLogEntity.SOURCE_HEALTH_CONNECT)) }
        dao.remove("hc-2", t0 + 2)
        repeat(2) { sync.sync() }
        assertEquals(0, cloud.size); assertEquals(true, dao.getByUuid("hc-2")?.deleted); assertEquals(emptyList<Double>(), visible())
    }

    @Test fun `duas rodadas ao mesmo tempo nao criam o registro duas vezes`() = runBlocking {
        add("n")
        val runs = List(3) { Thread { runBlocking { sync.sync() } }.apply { start() } }
        runs.forEach { it.join() }
        assertEquals(1, cloud.size); assertEquals(1, calls.count { it == "POST" })
    }

    // ── O diário não se apaga sozinho ──

    @Test fun `resposta vazia ou sem conteudo nao apaga nada`() = runBlocking {
        listOf(1.0, 2.0, 3.0).forEach { add("n$it", it) }
        sync.sync()
        for (answer in listOf("[]", "", "null", "{}")) {
            listAnswer = 200 to answer
            sync.sync()
            assertEquals("resposta \"$answer\"", 3, visible().size)
        }
    }

    @Test fun `apagado em outro celular so sai daqui quando o servidor confirma`() = runBlocking {
        listOf(1.0, 2.0, 3.0, 4.0).forEach { add("n${it.toInt()}", it) }
        sync.sync()
        unlisted += idOf("n1")          // a lista veio sem ele, mas ele existe
        cloud.remove(idOf("n2"))        // apagado de verdade
        edit("n3", 30.0); val gone = idOf("n3"); cloud.remove(gone)   // apagado lá, corrigido aqui
        sync.sync()
        assertEquals(setOf(1.0, 30.0, 4.0), visible().toSet())
        sync.sync()
        assertEquals("a correção daqui volta para a nuvem", true, 30.0 in values())
    }

    @Test fun `sumico em massa nao apaga o diario`() = runBlocking {
        repeat(40) { add("n$it", it + 1.0, at = t0 - it * 60_000L) }
        sync.sync(); assertEquals(40, cloud.size)
        cloud.keys.toList().drop(1).forEach { cloud.remove(it) }
        repeat(3) { sync.sync() }
        assertEquals(40, visible().size)
    }

    @Test fun `com a hora do celular errada nada e apagado`() = runBlocking {
        listOf(1.0, 2.0).forEach { add("n${it.toInt()}", it) }
        sync.sync(); cloud.remove(idOf("n2"))
        serverNow = { System.currentTimeMillis() - 10L * 24 * 3_600_000 }
        sync.sync(); assertEquals(2, visible().size)
        serverNow = { null }
        sync.sync(); assertEquals("servidor sem hora: não dá para saber", 2, visible().size)
        serverNow = System::currentTimeMillis
        sync.sync(); assertEquals(listOf(1.0), visible())
    }

    @Test fun `mudanca de outro celular num registro antigo chega na busca do dia`() = runBlocking {
        val now = System.currentTimeMillis(); val day = 24L * 3_600_000
        serverNow = { null }
        add("velho", 1.0, at = now - 30 * day); add("novo", 2.0)
        sync.sync(now)
        editThere("velho", 9.0)
        sync.sync(now + 6 * 3_600_000)
        assertEquals("ainda não: só os últimos dias são consultados a cada vez", setOf(1.0, 2.0), visible().toSet())
        sync.sync(now + day + 3_600_000)
        assertEquals(setOf(9.0, 2.0), visible().toSet())
        serverNow = { now + 3 * day }
        cloud.remove(idOf("velho"))
        sync.sync(now + 3 * day)
        assertEquals("a exclusão também", listOf(2.0), visible())
    }

    @Test fun `diario maior que uma pagina chega inteiro`() = runBlocking {
        val n = DiaryCloudSync.PULL_LIMIT + 300
        repeat(n) { i ->
            val at = t0 - (i / 2) * 60_000L // dois por minuto: a virada de página cai em registros da mesma hora
            cloud["r$i"] = DiaryTreatmentMapper.toTreatment(EventLogEntity(occurredAt = at, type = "note", value = i + 1.0, uuid = "u$i", updatedAt = at), "x")
        }
        sync.sync()
        assertEquals(n, visible().size)
    }

    @Test fun `exclusao informada pela propria lista vale na hora`() = runBlocking {
        listOf(1.0, 2.0).forEach { add("n${it.toInt()}", it) }
        sync.sync()
        cloud[idOf("n2")]!!.put("isValid", false)
        sync.sync()
        assertEquals(listOf(1.0), visible())
        assertEquals("sem perguntar de um em um", 0, calls.count { it == "GET 1" })
    }
}
