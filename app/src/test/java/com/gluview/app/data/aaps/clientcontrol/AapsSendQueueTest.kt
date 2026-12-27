package com.gluview.app.data.aaps.clientcontrol

import android.app.Application
import android.app.NotificationManager
import com.gluview.app.data.aaps.AapsIntegration
import com.gluview.app.data.aaps.clientcontrol.AapsClientService.SendResult
import com.gluview.app.data.aaps.clientcontrol.AapsSendCoordinator.State
import com.gluview.app.data.broadcast.XdripBroadcaster
import com.gluview.app.data.diary.DiaryRepository
import com.gluview.app.data.diary.DiarySyncScheduler
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.health.HealthConnectGateway
import com.gluview.app.data.health.HealthConnectScheduler
import com.gluview.app.data.health.HealthConnectSync
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.sensor.SensorWarmupState
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import com.gluview.app.therapy.DoseGate
import com.gluview.app.wear.WearDaySync
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections

/** A fila de registros por enviar ao AndroidAPS: diário, banco e preferências de verdade; o AAPS é de mentira. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR")
class AapsSendQueueTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var diary: DiaryRepository
    private lateinit var queue: AapsSendCoordinator
    private lateinit var aaps: AapsIntegration
    private val now = System.currentTimeMillis() / 1000 * 1000

    private val prepared = Collections.synchronizedList(mutableListOf<Pair<Double, Int>>())
    private val committed = Collections.synchronizedList(mutableListOf<Long>())
    private val sent = Collections.synchronizedSet(mutableSetOf<String>())
    @Volatile private var onPrepare: () -> SendResult = { SendResult.Prepared(committed.size + 1L, listOf("linha do AAPS")) }
    @Volatile private var onCommit: suspend () -> SendResult = { SendResult.Done }
    private val channel = object : AapsRecordChannel {
        override fun pairing() = AapsPairingStore.Pairing("cliente", ByteArray(32), null, null, 0L, true)
        override fun wasSent(uuid: String) = uuid in sent
        override fun markSent(uuid: String) { sent += uuid }
        override suspend fun prepareRecord(insulin: Double, carbs: Int, atMs: Long, notes: String): SendResult { prepared += insulin to carbs; return onPrepare() }
        override suspend fun commit(bolusId: Long): SendResult { committed += bolusId; return onCommit() }
    }

    @Before fun setUp() = runBlocking<Unit> {
        store = ReadingStore(tmp.root)
        NotificationHelper(store.context).createChannels()
        store.prefs.saveAapsIntegration(true)
        restart()
        diary = DiaryRepository(store.db.eventLogDao(), store.db.diaryCatalogDao(), store.db.fingerstickLogDao(), store.repo, store.prefs,
            DiarySyncScheduler(store.context), HealthConnectScheduler(store.context),
            HealthConnectSync(store.context, HealthConnectGateway(store.context), store.prefs, store.repo, store.db.eventLogDao(),
                store.db.healthRecordDao(), store.logger), WearDaySync(store.context), { queue })
        val gate = DoseGate(store.prefs, SensorWarmupState(store.prefs, SibionicsStatusHolder(), store.db.sensorHistoryDao()))
        aaps = AapsIntegration(store.prefs, store.db.eventLogDao(), XdripBroadcaster(store.context, store.prefs, gate, store.logger),
            store.repo, store.logger, { queue })
    }
    @After fun tearDown() = store.close()

    /** O app morreu (ou o celular reiniciou): só sobra o que está em disco. */
    private fun restart() { queue = AapsSendCoordinator(channel, store.prefs, store.db.eventLogDao(), NotificationHelper(store.context), store.logger) }

    private fun save(type: DiaryType, value: Double, agoMin: Int = 0, from: EventLogEntity? = null, source: String = "watch") = runBlocking {
        diary.save((from ?: EventLogEntity(occurredAt = now - agoMin * 60_000L, type = type.key,
            subtype = if (type == DiaryType.INSULIN) "rapid" else "", source = source)).copy(value = value))
    }
    private val state get() = queue.state.value
    private val box get() = runBlocking { store.prefs.aapsOutbox.first() }
    private fun asks(e: EventLogEntity) = waitUntil("pergunta por ${e.value}") { (state as? State.Ask)?.entry?.id == e.id }
    private fun idle() = waitUntil("fechar") { state == State.Idle }
    private fun sendAndConfirm() { queue.send(); waitUntil("preparar") { state is State.Confirm }; queue.confirm(); waitUntil("resposta") { state is State.Finished } }
    private val notice get() = shadowOf(store.context.getSystemService(NotificationManager::class.java)).getNotification(NotificationHelper.NOTIF_ID_AAPS_QUEUE)

    @Test fun `refeicao e insulina do relogio sao as duas perguntadas, mesmo depois de reiniciar`() {
        val meal = save(DiaryType.MEAL, 45.0, agoMin = 2); val insulin = save(DiaryType.INSULIN, 1.25, agoMin = 1)
        assertEquals("com o app fechado, só avisa", State.Idle, state)
        assertEquals("2 registros do diário ainda não foram para o AndroidAPS. Abra o GluView para decidir.", shadowOf(notice).contentText.toString())
        restart()
        queue.onScreen(true); asks(meal)
        assertEquals(1, (state as State.Ask).more); assertEquals("a pergunta toma o lugar do aviso", null, notice)
        sendAndConfirm(); assertEquals(SendResult.Done, (state as State.Finished).result)
        queue.dismiss(); asks(insulin); sendAndConfirm(); queue.dismiss(); idle()
        assertEquals(listOf(0.0 to 45, 1.25 to 0), prepared.toList()); assertEquals(setOf(meal.uuid, insulin.uuid), sent.toSet())
        assertEquals(AapsOutbox(), box)
        restart(); queue.onScreen(true); Thread.sleep(200)
        assertEquals("nada é perguntado duas vezes", State.Idle, state)
    }

    @Test fun `com o app aberto, o segundo registro espera a vez do primeiro`() {
        queue.onScreen(true)
        val a = save(DiaryType.MEAL, 30.0); asks(a)
        val b = save(DiaryType.INSULIN, 3.0); assertEquals(a.id, state.entry!!.id)
        assertEquals("com o app na tela não há notificação", null, notice)
        queue.discard(); asks(b); queue.discard(); idle()
        assertTrue(prepared.isEmpty()); assertEquals(AapsOutbox(), box)
    }

    @Test fun `depois fica na fila e volta quando o app abre, e o toque duplo envia uma vez so`() {
        queue.onScreen(true)
        val e = save(DiaryType.INSULIN, 2.0); asks(e)
        queue.dismiss(); idle(); assertEquals(listOf(e.id), box.pending)
        assertEquals("o diário marca", listOf(e.id), runBlocking { queue.outbox.first() }.pending)
        queue.onScreen(false); queue.onScreen(true); asks(e)
        queue.send(); queue.send(); waitUntil("preparar") { state is State.Confirm }
        queue.confirm(); queue.confirm(); waitUntil("resposta") { state is State.Finished }
        assertEquals(1, prepared.size); assertEquals(1, committed.size)
    }

    @Test fun `sem resposta antes de confirmar, ou recusado, nada foi gravado e o registro fica na fila`() {
        queue.onScreen(true)
        val e = save(DiaryType.MEAL, 20.0); asks(e)
        onPrepare = { SendResult.NoAnswer }; queue.send(); waitUntil("falha") { state is State.Finished }
        assertFalse((state as State.Finished).maybeThere); assertEquals(listOf(e.id), box.pending)
        queue.dismiss(); idle()
        onPrepare = { SendResult.Prepared(7, emptyList()) }; onCommit = { SendResult.Refused("vencido") }
        queue.askAgain(); asks(e); sendAndConfirm()
        assertFalse((state as State.Finished).maybeThere); assertEquals(AapsOutbox(pending = listOf(e.id)), box)
    }

    @Test fun `confirmado sem resposta - pede para conferir, avisa ao mudar e nunca reenvia sozinho`() {
        queue.onScreen(true); onCommit = { SendResult.NoAnswer }
        val e = save(DiaryType.INSULIN, 4.0); asks(e); sendAndConfirm()
        assertTrue((state as State.Finished).maybeThere); assertEquals(AapsOutbox(unsure = listOf(e.id)), box)
        queue.dismiss(); idle()
        save(DiaryType.INSULIN, 5.0, from = e); waitUntil("aviso da mudança") { state == State.ChangedAfterSent }
        queue.dismiss(); idle()
        restart(); queue.onScreen(true); waitUntil("conferir") { state is State.Check }
        queue.checked(there = false); waitUntil("volta a oferecer") { state is State.Ask }
        onCommit = { SendResult.NoAnswer }; sendAndConfirm(); queue.dismiss(); idle()
        queue.askAgain(); waitUntil("conferir de novo") { state is State.Check }
        queue.checked(there = true); idle()
        assertEquals(AapsOutbox(), box); assertTrue(e.uuid in sent)
        runBlocking { diary.delete(store.db.eventLogDao().getById(e.id)!!) }
        waitUntil("aviso da exclusão") { state == State.ChangedAfterSent }
    }

    @Test fun `app morto durante a confirmacao volta como confira, nao como enviar`() {
        queue.onScreen(true); onCommit = { CompletableDeferred<SendResult>().await() }
        val e = save(DiaryType.MEAL, 60.0); asks(e)
        queue.send(); waitUntil("preparar") { state is State.Confirm }; queue.confirm(); waitUntil("envio") { committed.size == 1 }
        restart(); queue.onScreen(true); waitUntil("conferir") { state is State.Check }
        assertEquals(e.id, state.entry!!.id)
    }

    @Test fun `mudou ou apagou antes de enviar - vale o que esta no diario`() {
        queue.onScreen(true)
        val e = save(DiaryType.MEAL, 40.0); asks(e)
        save(DiaryType.MEAL, 25.0, from = e); waitUntil("pergunta refeita") { (state as? State.Ask)?.entry?.value == 25.0 }
        queue.send(); waitUntil("preparar") { state is State.Confirm }; assertEquals(listOf(0.0 to 25), prepared.toList())
        // Mudou com as linhas do AAPS já na tela: confirmar gravaria o valor velho.
        runBlocking { store.db.eventLogDao().update(store.db.eventLogDao().getById(e.id)!!.copy(value = 10.0)) }
        queue.confirm(); waitUntil("pergunta refeita") { (state as? State.Ask)?.entry?.value == 10.0 }
        assertTrue(committed.isEmpty())
        runBlocking { diary.delete(store.db.eventLogDao().getById(e.id)!!) }; idle(); assertEquals(AapsOutbox(), box)
    }

    @Test fun `refeicao que ganha carboidrato depois tambem e perguntada, basal e registro do AAPS nunca`() {
        queue.onScreen(true)
        val meal = save(DiaryType.MEAL, 0.0)
        runBlocking { diary.save(EventLogEntity(type = DiaryType.INSULIN.key, subtype = "basal", value = 12.0)) }
        save(DiaryType.MEAL, 30.0, source = EventLogEntity.SOURCE_AAPS)
        assertEquals(AapsOutbox(), box); assertEquals(State.Idle, state)
        save(DiaryType.MEAL, 35.0, from = meal); asks(meal)
    }

    @Test fun `o que o AndroidAPS ja tem sai da fila e nao vira outra refeicao`() {
        val e = save(DiaryType.MEAL, 12.5)
        runBlocking { aaps.onTreatments("""[{"carbs":13,"isValid":true,"date":${e.occurredAt}}]""", now) }
        assertEquals(AapsOutbox(), box); assertTrue(e.uuid in sent); assertEquals(null, notice)
        assertEquals("12,5 g não volta como 13 g", listOf(12.5), runBlocking { store.db.eventLogDao().getBetween("", 0L, Long.MAX_VALUE) }.map { it.value })
    }

    @Test fun `aviso desligado nao notifica, vai no backup, e a fila de outra conta nao aparece`() = runBlocking {
        store.prefs.saveAapsQueueNotify(false)
        val e = save(DiaryType.MEAL, 15.0); assertEquals(null, notice); assertEquals(listOf(e.id), box.pending)
        val backup = store.prefs.toJsonString(); assertFalse("a fila é deste celular", "aaps_outbox" in backup)
        store.prefs.saveAapsQueueNotify(true); store.prefs.fromJsonString(backup); assertFalse(store.prefs.aapsQueueNotify.first())
        store.db.eventLogDao().update(e.copy(ownerEmail = "outra@example.invalid"))
        queue.onScreen(true); Thread.sleep(200); assertEquals(State.Idle, state); assertEquals(0, queue.outbox.first().size)
        assertEquals("continua guardada para ela", listOf(e.id), box.pending)
    }

    @Test fun `desligar a integracao esvazia a fila e avisa que a glicemia continua indo`() = runBlocking {
        save(DiaryType.MEAL, 15.0)
        store.prefs.saveLocalBroadcastEnabled(true); store.prefs.saveLocalBroadcastPackages(setOf("info.nightscout.androidaps", "outro.app"))
        assertFalse(aaps.stillFeeding.first())
        aaps.setEnabled(false)
        assertEquals(AapsOutbox(), box); assertTrue(aaps.stillFeeding.first())
        aaps.stopFeeding()
        assertFalse(aaps.stillFeeding.first()); assertEquals(setOf("outro.app"), store.prefs.localBroadcastPackages.first())
        assertTrue("os outros continuam", store.prefs.localBroadcastEnabled.first())
    }

    @Test fun `a fila gravada le o que escreveu e aguenta lixo`() {
        for (b in listOf(AapsOutbox(), AapsOutbox(listOf(3, 1)), AapsOutbox(unsure = listOf(9)), AapsOutbox(listOf(1, 2), listOf(3)))) {
            assertEquals(b, AapsOutbox.decode(b.encode()))
        }
        assertEquals(AapsOutbox(), AapsOutbox.decode(null)); assertEquals(AapsOutbox(listOf(4)), AapsOutbox.decode("x,4"))
    }
}
