package com.gluview.wear.data

import android.app.Application
import android.content.Context
import com.gluview.wear.contract.WearDiaryEntry
import com.gluview.wear.contract.WearOwner
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Registro do diário feito no relógio: nada se perde calado, e a tela só diz "gravado" quando o celular gravou. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DiaryStoreTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val entry = WearDiaryEntry("u1", "insulin", 4.5, 1_794_150_000_000L, "rapid", "Humalog")

    /** O Data Layer de mentira: [items] = o que está na fila do Google Play Services. */
    private class FakeQueue : DiaryQueue {
        val items = mutableMapOf<String, WearDiaryEntry>()
        val dropped = mutableListOf<String>()
        var down = false
        override suspend fun put(context: Context, entry: WearDiaryEntry): Boolean {
            if (down) throw java.io.IOException("Play Services fora do ar")
            items[entry.uuid] = entry
            return true
        }
        override suspend fun waiting(context: Context): Set<String>? = if (down) null else items.keys.toSet()
        override suspend fun dropRefusal(context: Context, uuid: String) { dropped += uuid }
    }

    private val queue = FakeQueue()
    private lateinit var real: DiaryQueue
    private val prefs get() = context.getSharedPreferences("gluview_diary_pending", Context.MODE_PRIVATE)
    private fun pending() = DiaryStore.pending(context).value

    @Before fun setUp() {
        real = DiaryStore.queue
        DiaryStore.queue = queue
        TokenStore.open = { it.getSharedPreferences("token_teste", Context.MODE_PRIVATE) }
        prefs.edit().clear().commit()
        context.getSharedPreferences("gluview_owner", Context.MODE_PRIVATE).edit().clear().commit()
        DiaryStore.clearDayUnless(context, "vazio")
    }

    @After fun tearDown() { DiaryStore.queue = real }

    @Test fun naFila_ateOCelularConfirmar() = runBlocking {
        assertTrue(DiaryStore.send(context, entry))
        assertEquals(listOf(PendingLog("u1", entry, queued = true)), pending())
        DiaryStore.acked(context, "u1")
        assertEquals(emptyList<PendingLog>(), pending())
    }

    @Test fun envioQueFalhou_ficaGuardado_eVaiDepoisSozinho() = runBlocking {
        queue.down = true
        assertFalse(DiaryStore.send(context, entry))
        assertEquals(listOf(PendingLog("u1", entry, queued = false)), pending())
        DiaryStore.reconcile(context)
        assertEquals("ainda fora do ar: nada some", 1, pending().size)
        queue.down = false
        DiaryStore.reconcile(context)
        assertEquals(entry, queue.items["u1"])
        assertTrue(pending().single().queued)
    }

    @Test fun confirmacaoPerdida_oRegistroQueSaiuDaFilaFoiGravado() = runBlocking {
        DiaryStore.send(context, entry)
        DiaryStore.reconcile(context)
        assertEquals("ainda na fila", 1, pending().size)
        queue.items.clear() // o celular gravou e apagou, mas a mensagem não chegou
        DiaryStore.reconcile(context)
        assertEquals(0, pending().size)
    }

    @Test fun pendenteDaVersaoAnterior_semORegistro_tambemSeResolve() = runBlocking {
        prefs.edit().putLong("velho", 1_794_150_000_000L).commit()
        DiaryStore.clearDayUnless(context, "vazio") // relê
        assertEquals(PendingLog("velho", null, queued = true), pending().single())
        DiaryStore.reconcile(context)
        assertEquals(0, pending().size)
    }

    @Test fun recusado_ficaNaTelaAteAPessoaVer() = runBlocking {
        DiaryStore.send(context, entry)
        DiaryStore.refused(context, "u1", null)
        DiaryStore.acked(context, "u1") // o item também saiu da fila
        DiaryStore.reconcile(context)
        assertEquals(PendingLog("u1", entry, queued = true, refused = true), pending().single())
        DiaryStore.dismissRefused(context, "u1")
        assertEquals(0, pending().size)
        assertEquals(listOf("u1"), queue.dropped)
    }

    @Test fun registroLevaAConta_eNaoApareceParaQuemEntrouDepois() = runBlocking {
        val ana = WearOwner.tag("ana@exemplo.com")
        WatchOwner.set(context, ana)
        DiaryStore.send(context, entry)
        assertEquals(ana, queue.items.getValue("u1").owner)
        WatchOwner.set(context, WearOwner.tag("bia@exemplo.com"))
        assertEquals(0, pending().size)
        WatchOwner.set(context, ana)
        assertEquals("a conta voltou: segue esperando", 1, pending().size)
        WatchOwner.set(context, WearOwner.NOBODY)
        assertFalse("sem ninguém na conta não há diário", DiaryStore.canLog(context))
    }
}
