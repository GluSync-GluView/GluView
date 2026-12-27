package com.gluview.wear.data

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import com.gluview.wear.contract.SnapshotSource
import com.gluview.wear.contract.SnapshotUnit
import com.gluview.wear.contract.SnapshotZone
import com.gluview.wear.contract.WatchFaceSnapshot
import com.gluview.wear.contract.WearAlert
import com.gluview.wear.contract.WearDayInfo
import com.gluview.wear.contract.WearOwner
import com.gluview.wear.contract.WearToken
import com.gluview.wear.ui.Display
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Item 12 da auditoria: depois da troca de conta ou de pessoa, nada da anterior fica no relógio. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WatchOwnerTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()
    private val ana = WearOwner.tag("ana@exemplo.com")
    private val bia = WearOwner.tag("bia@exemplo.com")
    private var server: ServerSocket? = null

    private fun reading(owner: String?, sgv: Int = 112, at: Long = now - 60_000, subject: String? = null) = WatchFaceSnapshot(
        sgvMgdl = sgv, deltaMgdl = -3, direction = "Flat", measuredAtMs = at, zone = SnapshotZone.NORMAL,
        urgentLowMgdl = 54, lowMgdl = 70, highMgdl = 180, urgentHighMgdl = 250, unit = SnapshotUnit.MG_DL,
        use24h = true, source = SnapshotSource.PHONE, owner = owner, subject = subject)

    private fun day(owner: String?) = WearDayInfo(45.0, 6.5, 18.0, "Basal", now + 60_000, listOf("aviso"), emptyList(), emptyList(), now, owner)
    private fun token(owner: String?, url: String = "https://exemplo.com") = WearToken("glsk_x", url, now + 23 * 86_400_000L, owner)

    private fun fill(owner: String?) {
        SnapshotStore.save(context, reading(owner), byteArrayOf(1, 2, 3))
        TokenStore.save(context, token(owner))
        DiaryStore.saveDay(context, day(owner))
    }

    private fun assertEmpty() {
        assertNull(SnapshotStore.load(context))
        assertNull(SnapshotStore.graphPng(context))
        assertNull(TokenStore.load(context))
        assertNull(DiaryStore.loadDay(context))
        assertTrue("nada volta do que está gravado", context.getSharedPreferences("gluview_snapshot", Context.MODE_PRIVATE).all.isEmpty())
    }

    @Before fun setUp() {
        TokenStore.open = { it.getSharedPreferences("token_teste", Context.MODE_PRIVATE) }
        // Os guardados são objetos do processo: começa cada teste sem nada.
        listOf("gluview_owner", "gluview_alarm_state", "token_teste", "gluview_token_refused").forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        SnapshotStore.clearUnless(context, "vazio")
        DiaryStore.clearDayUnless(context, "vazio")
    }

    @After fun tearDown() { server?.close() }

    @Test fun outraConta_apagaLeituraGraficoCredencialEResumo() {
        WatchOwner.set(context, ana)
        fill(ana)
        assertTrue(WatchOwner.set(context, bia))
        assertEmpty()
    }

    @Test fun saiuDaConta_apagaTudo() {
        WatchOwner.set(context, ana)
        fill(ana)
        WatchOwner.set(context, WearOwner.NOBODY)
        assertEmpty()
        assertFalse("a leitura atrasada da conta anterior não volta", SnapshotStore.save(context, reading(ana), null))
        assertNull(SnapshotStore.load(context))
    }

    @Test fun dadosDeVersaoAntiga_semMarca_saemNaPrimeiraMarca() {
        fill(null)
        assertTrue(WatchOwner.set(context, ana))
        assertEmpty()
    }

    @Test fun mesmaMarcaDeNovo_naoApagaNada() {
        WatchOwner.set(context, ana)
        fill(ana)
        assertFalse(WatchOwner.set(context, ana))
        assertEquals(reading(ana), SnapshotStore.load(context))
        assertNotNull(TokenStore.load(context))
        assertNotNull(DiaryStore.loadDay(context))
    }

    @Test fun credencialDaContaNova_queChegouAntesDaMarca_fica() {
        WatchOwner.set(context, ana)
        fill(ana)
        TokenStore.save(context, token(bia)) // a mensagem pode chegar antes do DataItem
        assertEquals(CloudFetcher.Result.NoToken, runBlocking { CloudFetcher.fetch(context, now) })
        WatchOwner.set(context, bia)
        assertEquals(token(bia), TokenStore.load(context))
        assertNull(SnapshotStore.load(context))
    }

    @Test fun celularAntigo_semMarcaNenhuma_segueComoAntes() {
        fill(null)
        assertTrue(SnapshotStore.save(context, reading(null, sgv = 90), null))
        assertEquals(90, SnapshotStore.load(context)!!.sgvMgdl)
        assertNotNull(TokenStore.load(context))
    }

    @Test fun trocaDePessoaAcompanhada_naoMisturaNome() {
        val p1 = WearOwner.tag("cuidador@exemplo.com", "p1")
        val p2 = WearOwner.tag("cuidador@exemplo.com", "p2")
        WatchOwner.set(context, p1)
        SnapshotStore.save(context, reading(p1, subject = "Ana"), null)
        WatchOwner.set(context, p2)
        assertNull(SnapshotStore.load(context))
        assertFalse(SnapshotStore.save(context, reading(p1, subject = "Ana"), null))
        assertTrue(SnapshotStore.save(context, reading(p2, sgv = 200, subject = "Bia"), null))
        assertEquals("Bia · Alta", Display.withSubject(SnapshotStore.load(context)!!, "Alta"))
    }

    @Test fun nomeCurto_cabeNoMostrador() {
        assertEquals("Ana", Display.shortSubject(reading(ana, subject = "Ana"), 7))
        assertEquals("Ana", Display.shortSubject(reading(ana, subject = "Ana Beatriz"), 7))
        assertEquals("Maximi…", Display.shortSubject(reading(ana, subject = "Maximiliano"), 7))
        assertNull(Display.shortSubject(reading(ana), 7))
        assertNull(Display.shortSubject(null, 7))
    }

    @Test fun avisosSobreAContaAnterior_somem() {
        WatchOwner.set(context, ana)
        fill(ana)
        AlarmStore.update(context) { it.copy(noSignalForMs = 5L, zone = SnapshotZone.LOW, zoneAtMs = 5L, cloudFailures = 3) }
        AlertNotifier.show(context, WearAlert(now, "LOW", "Baixa", "62", emptyList()), AlertNotifier.ID_LOW_HIGH)
        WatchOwner.set(context, bia)
        assertEquals(com.gluview.wear.contract.WearAlarmState(), AlarmStore.state(context))
        assertEquals(0, shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.size)
    }

    // ── Busca na nuvem ──

    private fun cloud(status: String = "200 OK", onRequest: () -> Unit = {}): String {
        val s = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).also { server = it }
        thread(isDaemon = true) {
            s.accept().use { c ->
                val request = c.getInputStream().bufferedReader()
                while (request.readLine().orEmpty().isNotEmpty()) Unit
                onRequest()
                val body = """{"data":[{"date":${now - 30_000},"sgv":61,"direction":"Flat"}]}"""
                c.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
            }
        }
        return "http://127.0.0.1:${s.localPort}"
    }

    @Test fun leituraDaNuvem_ficaComAMarcaDaCredencial() {
        WatchOwner.set(context, ana)
        TokenStore.save(context, token(ana, cloud()))
        assertEquals(CloudFetcher.Result.Updated, runBlocking { CloudFetcher.fetch(context, now) })
        assertEquals(61, SnapshotStore.load(context)!!.sgvMgdl)
        assertEquals(ana, SnapshotStore.load(context)!!.owner)
    }

    @Test fun trocouDeContaDuranteABusca_aRespostaEhJogadaFora() {
        WatchOwner.set(context, ana)
        TokenStore.save(context, token(ana, cloud { WatchOwner.set(context, bia) }))
        assertEquals(CloudFetcher.Result.NoToken, runBlocking { CloudFetcher.fetch(context, now) })
        assertNull(SnapshotStore.load(context))
    }

    @Test fun saiuDaContaDuranteABusca_celularAntigo_tambemEhJogadaFora() {
        TokenStore.save(context, token(null, cloud { TokenStore.clear(context) }))
        assertEquals(CloudFetcher.Result.NoToken, runBlocking { CloudFetcher.fetch(context, now) })
        assertNull(SnapshotStore.load(context))
    }

    @Test fun credencialRecusada_avisaOCelular_eNaoVoltaATentarComAMesma() {
        val told = mutableListOf<com.gluview.wear.contract.WearTokenRefusal>()
        val real = TokenStore.tell
        TokenStore.tell = { _, r -> told += r }
        try {
            WatchOwner.set(context, ana)
            val refused = token(ana, cloud(status = "401 Unauthorized"))
            TokenStore.save(context, refused)
            assertEquals(CloudFetcher.Result.NoToken, runBlocking { CloudFetcher.fetch(context, now) })
            assertNull(TokenStore.load(context))
            assertEquals(listOf(com.gluview.wear.contract.WearTokenRefusal.of(refused.accessToken, now)), told)
            assertTrue("o celular manda a mesma de novo", TokenStore.wasRefused(context, refused, now + 60_000))
            assertFalse("a nova entra", TokenStore.wasRefused(context, refused.copy(accessToken = "glsk_nova"), now + 60_000))
            assertFalse("a recusa pode ter sido passageira", TokenStore.wasRefused(context, refused, now + com.gluview.wear.contract.WearTokenRefusal.AGAIN_MS))
            runBlocking { TokenStore.tellRefused(context, refused, now + 60_000) }
            assertEquals("lembra no máximo de hora em hora", 1, told.size)
        } finally { TokenStore.tell = real }
    }

    @Test fun leituraAtrasadaDoCelular_naoApagaAMaisNovaDaNuvem() {
        SnapshotStore.save(context, reading(null, sgv = 61, at = now - 30_000).copy(source = SnapshotSource.CLOUD), null)
        assertTrue(SnapshotStore.save(context, reading(null, sgv = 112, at = now - 600_000), byteArrayOf(1)))
        assertEquals(61, SnapshotStore.load(context)!!.sgvMgdl)
        assertNull("o gráfico é o da leitura velha", SnapshotStore.graphPng(context))
        SnapshotStore.save(context, reading(null, sgv = 70, at = now), byteArrayOf(1))
        assertEquals(70, SnapshotStore.load(context)!!.sgvMgdl)
    }

    @Test fun alertaDoCelular_someQuandoAGlicemiaNormaliza() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        AlertNotifier.show(context, WearAlert(now, "LOW", "Baixa", "62", emptyList()))
        WatchAlarms.onPhoneAlerted(context, "LOW", shown = true)
        val shown = { shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.size }
        val after = System.currentTimeMillis() + 60_000
        WatchAlarms.onPhoneReading(context, reading(null, sgv = 64, at = after).copy(zone = SnapshotZone.LOW))
        assertEquals("ainda baixa: fica", 1, shown())
        WatchAlarms.onPhoneReading(context, reading(null, sgv = 112, at = after))
        assertEquals(0, shown())
    }
}
