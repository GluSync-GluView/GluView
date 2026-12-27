package com.gluview.app.alert

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.telecom.TelecomManager
import android.telephony.SmsManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.AppDatabase
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.data.remote.IftttWebhookClient
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.therapy.CalibrationManager
import com.gluview.app.util.AppLogger
import com.gluview.wearables.core.WearableAlertKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.Executor

/**
 * O que o celular faz de verdade em cada situação: qual aviso aparece, em qual canal, e quando nada
 * pode tocar. Preferências, banco e notificações reais; só o relógio é simulado.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR")
class AlertManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)
    private val scope = CoroutineScope(dispatcher + SupervisorJob())
    private val start = System.currentTimeMillis()
    /** Tempo que passou com o celular dormindo: o relógio anda e os temporizadores não. */
    private var asleepMs = 0L
    private val now get() = start + scheduler.currentTime + asleepMs
    private val min = 60_000L

    private lateinit var db: AppDatabase
    private lateinit var prefs: AppPreferences
    private lateinit var repo: GlucoseRepository
    private lateinit var helper: NotificationHelper
    private lateinit var alerts: AlertManager
    private val wrist = FakeWearables()
    private val wakeUp = FakeWakeUp()

    private class FakeWakeUp : AlertWakeUp {
        var nextMs: Long? = null
        override fun at(atMs: Long, slot: WakeUpSlot) { nextMs = atMs }
        override fun cancel(slot: WakeUpSlot) { nextMs = null }
    }

    private class FakeWearables : AlertWearables {
        override val snoozeRequests = MutableSharedFlow<Int>(extraBufferCapacity = 4)
        val sent = mutableListOf<Triple<WearableAlertKind, String, WearableAlertKind?>>()
        override fun alert(kind: WearableAlertKind, title: String, body: String, alsoAs: WearableAlertKind?) { sent += Triple(kind, title, alsoAs) }
        override fun silenceUntil(untilMs: Long) {}
        override fun clearSilence() {}
    }

    @Before fun setUp() {
        val direct = Executor { it.run() }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries()
            .setQueryExecutor(direct).setTransactionExecutor(direct).build()
        prefs = AppPreferences(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "teste.preferences_pb") }, context)
        val api = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GluSyncApi::class.java)) { _, m, _ ->
            error("chamada à nuvem: ${m.name}")
        } as GluSyncApi
        repo = GlucoseRepository(api, db.glucoseDao(), prefs, db.eventLogDao(),
            CalibrationManager(prefs, db.glucoseDao(), db.sensorHistoryDao()))
        helper = NotificationHelper(context).also { it.createChannels() }
        alerts = newManager()
        shadowOf(context).grantPermissions(Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS)
    }

    @After fun tearDown() { scope.cancel(); db.close() }

    private fun newManager() = AlertManager(helper, prefs, repo, db.alertLogDao(), IftttWebhookClient(context, prefs), wrist,
        AppLogger(context, db.appLogDao()), SignalLossReader(context, prefs, SibionicsStatusHolder()), wakeUp, context, scope) { now }
        .also { it.smsParts = { _, text -> text.chunked(70) }; scheduler.runCurrent() }

    // ── Ferramentas ──────────────────────────────────────────────────────────

    private fun <T> run(block: suspend () -> T): T {
        val job = scope.async { block() }
        scheduler.runCurrent()
        return job.getCompleted()
    }

    private fun pass(minutes: Int) { scheduler.advanceTimeBy(minutes * min); scheduler.runCurrent() }

    private fun reading(mgDl: Double, arrow: String = "→", atMs: Long = now, mark: SensorRangeMark? = null,
                        who: Pair<String, String>? = null) = GlucoseReading(
        patientId = who?.first, patientName = who?.second,
        sgvMgDl = mgDl, direction = arrow, arrow = arrow, timestamp = "",
        zone = GlucoseThresholds.DEFAULT.classify(mgDl, arrow), delta = 0, isStale = false, epochMs = atMs, rangeMark = mark)

    private fun arrive(mgDl: Double, arrow: String = "→", mark: SensorRangeMark? = null, who: Pair<String, String>? = null) {
        val r = reading(mgDl, arrow, mark = mark, who = who)
        repo.updateReading(r)
        alerts.evaluate(r)
        scheduler.runCurrent()
    }

    /** O serviço confere uma vez por minuto se a leitura envelheceu. */
    private fun tick() { alerts.evaluateStaleness(repo.currentReading.value, warmingUp = false); scheduler.runCurrent() }
    private fun passWithoutSignal(minutes: Int) = repeat(minutes) { pass(1); tick() }

    /** O celular dorme até a hora marcada no despertador do Android: os temporizadores não andam. */
    private fun sleepUntilWakeUp(): Long {
        val at = checkNotNull(wakeUp.nextMs) { "nada marcado para acordar" }
        val slept = at - now
        asleepMs += slept
        run { alerts.checkNow(repo.currentReading.value, warmingUp = false) }
        return slept / min
    }

    private val calls get() = shadowOf(context.getSystemService(TelecomManager::class.java)).allOutgoingCalls.map { it.address.schemeSpecificPart }

    private val posted get() = shadowOf(context.getSystemService(NotificationManager::class.java))
    private fun shown(id: Int): Notification? = posted.getNotification(id)
    private fun title(id: Int) = shown(id)?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private fun text(id: Int) = shown(id)?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private fun str(id: Int, vararg a: Any) = context.getString(id, *a)
    private fun dismissAll() = context.getSystemService(NotificationManager::class.java).cancelAll()
    private fun assertSilent(why: String) {
        assertEquals("$why: ${posted.allNotifications.map { it.extras.getCharSequence(Notification.EXTRA_TITLE) }}", 0, posted.size())
        assertEquals(why, emptyList<Any>(), wrist.sent)
    }
    private fun turnOff(vararg zones: GlucoseZone) = run {
        zones.forEach { z -> AlertType.entries.forEach { prefs.setAlertEnabled(z, it, false) } }
    }

    private fun useSibionics(mac: String) = run {
        prefs.saveDataSource(DataSourceType.SIBIONICS_NACIONAL.id); prefs.saveSibionicsSensor(mac, "S-$mac")
    }
    /** O que as telas de sensor fazem em "Esquecer este sensor" (o serviço para junto). */
    private fun forgetSensor() { run { prefs.clearSibionicsSensor() }; alerts.onReadingStopped(); scheduler.runCurrent() }

    private val alarm = NotificationHelper.NOTIF_ID_ALERT_ALARM
    private val notice = NotificationHelper.NOTIF_ID_ALERT_NOTIFICATION
    private val staleBeside = NotificationHelper.NOTIF_ID_STALE_BESIDE_NOTIFICATION

    @Test fun `a leitura seguinte na mesma baixa atualiza o aviso e nao cala o alarme que esta tocando`() {
        run { prefs.setAlertEnabled(GlucoseZone.URGENT_LOW, AlertType.NOTIFICATION, true); prefs.setAlertEnabled(GlucoseZone.URGENT_LOW, AlertType.ALARM, true) }
        arrive(120.0); arrive(50.0)
        val ringing = checkNotNull(shown(alarm))
        assertTrue("toca em laço", ringing.flags and Notification.FLAG_INSISTENT != 0)
        repeat(3) { pass(1); arrive(48.0 - it) }
        assertSame("republicado em silêncio, o Android pararia o som", ringing, shown(alarm))
        assertTrue(text(notice)!!, text(notice)!!.startsWith("46 mg/dL"))
    }

    @Test fun `o prazo do despertador que acaba no meio da conferencia nao cala a baixa`() {
        val r = reading(50.0); repo.updateReading(r)
        // Quem espera desiste logo depois de começar; cortada no meio, a baixa constaria como avisada.
        val receiver = scope.launch(start = CoroutineStart.UNDISPATCHED) { alerts.checkNow(r, warmingUp = false) }
        receiver.cancel(); scheduler.runCurrent()
        assertNotNull(shown(alarm))
    }

    // ── 1. Soneca ────────────────────────────────────────────────────────────

    @Test fun `baixa que comeca na soneca toca quando a soneca acaba`() {
        arrive(120.0)
        alerts.silenceForMinutes(30)
        pass(10); arrive(50.0)
        assertSilent("durante a soneca")
        pass(19); arrive(49.0)
        assertSilent("a um minuto do fim")
        pass(1)
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
        assertTrue(text(alarm)!!, text(alarm)!!.startsWith("49 mg/dL"))
        assertEquals(WearableAlertKind.URGENT_LOW, wrist.sent.single().first)
    }

    @Test fun `com a opcao desligada o fim da soneca nao toca`() {
        run { prefs.saveAlertAfterSnooze(false) }
        arrive(120.0)
        alerts.silenceForMinutes(30)
        pass(10); arrive(50.0)
        pass(25); arrive(50.0); tick()
        assertSilent("opção desligada")
        // A próxima baixa, depois de normalizar, continua avisando como sempre.
        arrive(120.0); arrive(50.0)
        assertNotNull(shown(alarm))
    }

    @Test fun `soneca que acaba com a glicemia normal nao toca`() {
        arrive(120.0)
        alerts.silenceForMinutes(30)
        pass(5); arrive(50.0)
        pass(10); arrive(110.0)
        pass(20); arrive(112.0); tick()
        assertSilent("já normalizou")
    }

    @Test fun `cancelar a soneca durante a baixa toca na hora e uma vez so`() {
        alerts.silenceForMinutes(120)
        arrive(50.0)
        assertSilent("em soneca")
        alerts.clearSilence(); scheduler.runCurrent()
        assertNotNull(shown(alarm))
        dismissAll()
        repeat(5) { pass(25); arrive(50.0) }
        assertNull("o fim antigo da soneca não toca de novo", shown(alarm))
    }

    @Test fun `cancelar sem soneca nao inventa alarme`() {
        arrive(50.0); dismissAll(); wrist.sent.clear()
        alerts.clearSilence(); scheduler.runCurrent()
        assertSilent("não havia soneca")
    }

    @Test fun `a soneca sobrevive ao reinicio do app e avisa no fim`() {
        alerts.silenceForMinutes(30); scheduler.runCurrent()
        pass(5)
        alerts = newManager() // processo novo: só a soneca foi salva
        arrive(50.0)
        assertSilent("a soneca salva vale para a primeira leitura")
        pass(24); arrive(50.0)
        assertSilent("ainda em soneca")
        pass(1)
        assertNotNull(shown(alarm))
    }

    @Test fun `celular dormindo nao perde o fim da soneca`() {
        alerts.silenceForMinutes(30)
        arrive(50.0)
        asleepMs += 31 * min // o relógio andou, o temporizador não
        assertSilent("ninguém acordou o app ainda")
        arrive(48.0)
        assertNotNull("a leitura seguinte confere a soneca", shown(alarm))
    }

    // ── Silêncio noturno ─────────────────────────────────────────────────────

    private val history get() = run { db.alertLogDao().observeRecent().first() }.sortedBy { it.id }.map { it.zone to it.alertType }

    /** Silêncio de agora até a próxima hora cheia que der pelo menos uma hora. Devolve quantos minutos faltam para o fim. */
    private fun quietFromNow(): Int {
        val hour = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).hour
        val hours = QuietHours(hour, (hour + 2) % 24)
        run { prefs.saveQuietPeriod(true, hours.startHour, hours.endHour) }
        return ((hours.endAfter(now) - now + min - 1) / min).toInt()
    }

    @Test fun `alta calada pelo silencio noturno avisa quando ele acaba`() {
        val left = quietFromNow()
        arrive(200.0)
        assertSilent("so notificacao leve, dentro do periodo")
        assertEquals("o historico diz que foi calado", listOf("HIGH" to "silencio_noturno"), history)
        pass(left - 2); arrive(205.0)
        assertSilent("ainda no periodo")
        assertEquals("uma linha so por episodio", 1, history.size)
        pass(3)
        assertEquals(str(R.string.alert_title_high), title(notice))
        assertTrue(text(notice)!!, text(notice)!!.startsWith("205 mg/dL"))
        assertEquals(listOf("silencio_noturno", "notification"), history.map { it.second })
        dismissAll(); pass(30); arrive(206.0)
        assertNull("uma vez so", shown(notice))
    }

    @Test fun `com a opcao desligada o fim do silencio noturno nao toca nem acorda o celular`() {
        run { prefs.saveAlertAfterSnooze(false) }
        turnOff(GlucoseZone.STALE)
        val left = quietFromNow()
        arrive(200.0)
        assertNull("nada marcado", wakeUp.nextMs)
        pass(left - 1); arrive(205.0); pass(2); arrive(206.0); tick()
        assertSilent("opcao desligada")
    }

    @Test fun `silencio noturno que acaba com a glicemia normal, ou com a faixa desligada, nao toca`() {
        val left = quietFromNow()
        turnOff(GlucoseZone.HIGH)
        arrive(200.0); arrive(120.0)
        assertEquals("faixa desligada nao e aviso calado", 0, history.size)
        run { prefs.setAlertEnabled(GlucoseZone.HIGH, AlertType.NOTIFICATION, true) }
        arrive(200.0); pass(left - 2); arrive(120.0); pass(4); arrive(121.0)
        assertSilent("ja normalizou")
        assertEquals(1, history.size)
    }

    @Test fun `celular dormindo acorda no fim do silencio noturno`() {
        turnOff(GlucoseZone.STALE)
        val left = quietFromNow()
        arrive(200.0)
        assertEquals(left.toLong(), (wakeUp.nextMs!! - now + min - 1) / min)
    }

    @Test fun `baixa urgente toca dentro do silencio noturno, e o fim dele nao repete`() {
        val left = quietFromNow()
        arrive(50.0)
        assertNotNull("alarme nao e notificacao leve", shown(alarm))
        dismissAll()
        pass(left - 1); arrive(49.0); pass(2); arrive(48.0)
        assertNull(shown(alarm)); assertNull(shown(notice))
    }

    // ── O que o histórico e a tela dizem ─────────────────────────────────────

    @Test fun `alerta que o Android nao deixa aparecer fica no historico como bloqueado`() {
        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        arrive(200.0)
        assertEquals(listOf("HIGH" to "bloqueado"), history)
    }

    @Test fun `o aviso na tela acompanha a glicemia sem tocar de novo, e o dispensado nao volta`() {
        arrive(200.0)
        assertTrue(text(notice)!!.startsWith("200 mg/dL"))
        pass(5); arrive(212.0)
        assertTrue(text(notice)!!, text(notice)!!.startsWith("212 mg/dL"))
        assertTrue("so troca o texto", shown(notice)!!.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals("nada novo no historico nem no pulso", 1 to 1, history.size to wrist.sent.size)
        dismissAll(); pass(5); arrive(215.0)
        assertNull(shown(notice))
    }

    @Test fun `o bloco rapido no processo novo cancela a soneca guardada em vez de renovar`() {
        alerts.silenceForMinutes(60); scheduler.runCurrent()
        val fresh = AlertManager(helper, prefs, repo, db.alertLogDao(), IftttWebhookClient(context, prefs), wrist,
            AppLogger(context, db.appLogDao()), SignalLossReader(context, prefs, SibionicsStatusHolder()), wakeUp, context, scope) { now }
        assertEquals("a soneca guardada ainda nao foi lida", false, fresh.isSilenced())
        fresh.toggleSilence(2); scheduler.runCurrent()
        assertEquals("cancelada", false, fresh.isSilenced())
        fresh.toggleSilence(2); scheduler.runCurrent()
        assertEquals("ligada", true, fresh.isSilenced())
    }

    @Test fun `alta tambem avisa no fim da soneca mas so com os tipos ligados na faixa`() {
        alerts.silenceForMinutes(30)
        arrive(200.0)
        pass(29); arrive(205.0)
        pass(1)
        assertEquals(str(R.string.alert_title_high), title(notice))
        assertNull("alta vem só com notificação", shown(alarm))
    }

    @Test fun `queda prevista durante a soneca avisa depois dela`() {
        fun falling(from: Double) = run {
            // 2 mg/dL por minuto nos últimos 12 min.
            for (i in 12 downTo 0 step 3) repo.storeExternalReading(now - i * min, from + 2 * i, "→", 0, makeCurrent = false)
        }
        alerts.silenceForMinutes(5)
        falling(84.0); arrive(84.0)
        assertSilent("em soneca")
        pass(5)
        falling(74.0); arrive(74.0)
        assertNotNull(shown(NotificationHelper.NOTIF_ID_PREDICTIVE))
    }

    // ── 4. Sinal perdido durante a baixa ─────────────────────────────────────

    @Test fun `perder o sinal na baixa urgente mantem o alarme e soma o aviso de sem sinal`() {
        arrive(50.0)
        assertNotNull(shown(alarm))
        passWithoutSignal(30)
        assertEquals("o alarme da baixa continua", str(R.string.alert_title_urgent_low), title(alarm))
        assertEquals(str(R.string.alert_title_stale), title(staleBeside))
    }

    @Test fun `a repeticao da baixa continua sem sinal e diz a idade da leitura`() {
        run { prefs.saveReAlarm(true, 5) }
        arrive(50.0)
        passWithoutSignal(30)
        dismissAll()
        passWithoutSignal(5)
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
        assertTrue(text(alarm)!!, text(alarm)!!.contains(str(R.string.alert_held_low_age, 35)))
    }

    @Test fun `depois de duas horas a baixa sem sinal para de repetir`() {
        run { prefs.saveReAlarm(true, 5) }
        arrive(50.0)
        passWithoutSignal(121)
        dismissAll()
        passWithoutSignal(15)
        assertNull(shown(alarm))
    }

    @Test fun `com a opcao desligada o sem sinal toma o lugar da baixa`() {
        run { prefs.saveKeepLowAlarmWithoutSignal(false); prefs.saveReAlarm(true, 5) }
        arrive(50.0)
        passWithoutSignal(30)
        assertNull(shown(alarm))
        assertEquals(str(R.string.alert_title_stale), title(notice))
        assertNull(shown(staleBeside))
    }

    @Test fun `sinal que volta na mesma baixa nao recomeca o alarme`() {
        arrive(50.0)
        passWithoutSignal(30)
        dismissAll() // a pessoa atendeu
        arrive(51.0)
        assertEquals("nada toca de novo", 0, posted.size())
        arrive(110.0); arrive(50.0)
        assertNotNull("baixa nova depois de normalizar toca", shown(alarm))
    }

    @Test fun `baixa que volta depois de duas horas sem sinal toca repete e liga de novo`() {
        run { prefs.saveReAlarm(true, 5); prefs.saveCallAlert(true, "5511999990000", 15) }
        arrive(50.0)
        passWithoutSignal(130)
        assertEquals("a ligação da primeira vez", 1, calls.size)
        dismissAll()
        arrive(51.0)
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
        assertNull("o sem sinal sai", shown(staleBeside))
        dismissAll()
        pass(5)
        assertNotNull("repete", shown(alarm))
        pass(10)
        assertEquals("liga de novo", 2, calls.size)
    }

    @Test fun `baixa que volta depois de duas horas nao toca para quem desligou tudo`() {
        turnOff(*ALERT_ZONES.toTypedArray())
        run { prefs.saveReAlarm(true, 5); prefs.saveCallAlert(false, "5511999990000", 5) }
        arrive(50.0)
        passWithoutSignal(130)
        arrive(51.0); pass(20)
        assertSilent("tudo desligado")
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `celular que dormiu duas horas sem sinal toca se a baixa segue`() {
        turnOff(GlucoseZone.STALE) // sem este aviso nada acorda o celular, e "Sem sinal" nem é marcado
        arrive(50.0)
        dismissAll()
        asleepMs += 150 * min
        arrive(51.0)
        assertNotNull(shown(alarm))
    }

    @Test fun `baixa longa com sinal nao toca em dobro`() {
        arrive(50.0)
        dismissAll()
        repeat(30) { pass(5); arrive(50.0); tick() }
        assertEquals(0, posted.size())
    }

    @Test fun `sinal que volta normal apaga tudo`() {
        arrive(50.0)
        passWithoutSignal(30)
        arrive(110.0)
        assertEquals(0, posted.size())
    }

    @Test fun `a ligacao programada na baixa acontece mesmo sem sinal`() {
        run { prefs.saveCallAlert(true, "5511999990000", 15); prefs.saveSensorWarn(true, 14, 10) }
        arrive(50.0)
        passWithoutSignal(14)
        assertEquals(str(R.string.alert_title_stale), title(staleBeside))
        assertEquals(emptyList<String>(), calls)
        passWithoutSignal(1)
        assertEquals(listOf("5511999990000"), calls)
    }

    @Test fun `sem sinal fora da baixa segue como antes`() {
        arrive(200.0)
        passWithoutSignal(30)
        assertEquals(str(R.string.alert_title_stale), title(notice))
        assertNull(shown(staleBeside))
    }

    // ── Celular dormindo: o despertador do Android acorda na hora certa ───────

    @Test fun `a repeticao toca na hora com o celular dormindo`() {
        run { prefs.saveReAlarm(true, 10); prefs.saveSensorWarn(true, 14, 60) }
        arrive(50.0)
        repeat(3) { n ->
            dismissAll()
            assertEquals("repetição ${n + 1}", 10L, sleepUntilWakeUp())
            assertNotNull("repetição ${n + 1}", shown(alarm))
        }
    }

    @Test fun `a ligacao sai na hora e uma vez so com o celular dormindo`() {
        run { prefs.saveCallAlert(true, " 5511999990000 ", 5); prefs.saveReAlarm(false, 10); prefs.saveSensorWarn(true, 14, 60) }
        arrive(50.0)
        assertEquals(5L, sleepUntilWakeUp())
        assertEquals(listOf("5511999990000"), calls)
        tick(); pass(30)
        assertEquals("não liga de novo", 1, calls.size)
    }

    @Test fun `sem sinal avisa na hora com o celular dormindo`() {
        run { prefs.saveSensorWarn(true, 14, 20) }
        arrive(120.0)
        assertEquals(20L, sleepUntilWakeUp())
        assertEquals(str(R.string.alert_title_stale), title(notice))
        assertNull("depois do aviso não há mais o que esperar", wakeUp.nextMs)
    }

    @Test fun `a soneca termina na hora com o celular dormindo`() {
        run { prefs.saveSensorWarn(true, 14, 60) }
        alerts.silenceForMinutes(30)
        arrive(50.0)
        assertSilent("na soneca")
        while (alerts.isSilenced()) sleepUntilWakeUp()
        assertNotNull(shown(alarm))
        assertEquals(30 * min, now - start)
    }

    @Test fun `ligacao com a normalizacao antes do prazo nao sai`() {
        run { prefs.saveCallAlert(true, "5511999990000", 5) }
        arrive(50.0); pass(3); arrive(110.0); pass(10)
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `sem permissao ou sem numero nao liga e nao quebra o alarme`() {
        run { prefs.saveCallAlert(true, " ", 2) }
        arrive(50.0); pass(2)
        assertNotNull(shown(alarm))
        arrive(110.0)
        shadowOf(context).denyPermissions(Manifest.permission.CALL_PHONE)
        run { prefs.saveCallAlert(true, "5511999990000", 2) }
        arrive(50.0); pass(2)
        assertNotNull(shown(alarm))
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `com tudo desligado o celular nem e acordado`() {
        turnOff(*ALERT_ZONES.toTypedArray())
        run { prefs.saveReAlarm(false, 10); prefs.savePredictive(false, 20) }
        arrive(120.0)
        assertNull("sem nada para avisar", wakeUp.nextMs)
        arrive(50.0)
        assertNull(wakeUp.nextMs)
        assertSilent("tudo desligado")
    }

    @Test fun `leitura com data no futuro nao adia o sem sinal`() {
        run { prefs.saveSensorWarn(true, 14, 20) }
        alerts.evaluate(reading(120.0, atMs = now + 600 * min)); scheduler.runCurrent()
        assertEquals(now + 20 * min, wakeUp.nextMs)
    }

    @Test fun `leitura com data no futuro avisa sem sinal na hora e uma vez so`() {
        run { prefs.saveSensorWarn(true, 14, 20) }
        val future = reading(120.0, atMs = now + 600 * min)
        repo.updateReading(future); alerts.evaluate(future); scheduler.runCurrent()
        passWithoutSignal(19)
        assertSilent("ainda no prazo")
        passWithoutSignal(1)
        assertEquals(str(R.string.alert_title_stale), title(notice))
        // A nuvem devolve a mesma leitura a cada consulta: o aviso não apaga nem recomeça.
        dismissAll()
        repeat(30) { pass(1); alerts.evaluate(future); tick() }
        assertEquals(0, posted.size())
    }

    @Test fun `leitura com data no futuro avisa sem sinal com o celular dormindo`() {
        run { prefs.saveSensorWarn(true, 14, 20) }
        val future = reading(120.0, atMs = now + 600 * min)
        repo.updateReading(future); alerts.evaluate(future); scheduler.runCurrent()
        assertEquals(20L, sleepUntilWakeUp())
        assertEquals(str(R.string.alert_title_stale), title(notice))
    }

    @Test fun `relogio do celular que volta nao cala o sem sinal`() {
        run { prefs.saveSensorWarn(true, 14, 20) }
        arrive(120.0)
        asleepMs -= 120 * min
        tick()
        passWithoutSignal(19)
        assertSilent("ainda no prazo")
        passWithoutSignal(1)
        assertEquals(str(R.string.alert_title_stale), title(notice))
        arrive(110.0)
        assertNull("leitura nova encerra o aviso", shown(notice))
    }

    // ── O que foi desligado depois que a baixa começou ───────────────────────

    @Test fun `ligacao desligada antes da hora nao sai`() {
        run { prefs.saveCallAlert(true, "5511999990000", 5) }
        arrive(50.0); pass(3)
        run { prefs.saveCallAlert(false, "5511999990000", 5) }
        passWithoutSignal(30)
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun `repeticao desligada antes da hora nao toca`() {
        run { prefs.saveReAlarm(true, 5) }
        arrive(50.0); pass(3)
        run { prefs.saveReAlarm(false, 5) }
        dismissAll()
        pass(15)
        assertEquals(0, posted.size())
    }

    @Test fun `faixa desligada antes da hora nao toca, e a ligacao segue o interruptor dela`() {
        run { prefs.saveReAlarm(true, 5); prefs.saveCallAlert(true, "5511999990000", 5) }
        arrive(50.0); pass(3)
        turnOff(GlucoseZone.URGENT_LOW, GlucoseZone.QUICK_DROP)
        dismissAll(); wrist.sent.clear()
        pass(2)
        assertSilent("faixa desligada")
        assertEquals("há quem conte só com a ligação", listOf("5511999990000"), calls)
    }

    // ── Esquecer o sensor ────────────────────────────────────────────────────

    @Test fun `esquecer o sensor cala tudo e nao deixa nada marcado`() {
        useSibionics("AA:01")
        run { prefs.saveReAlarm(true, 5); prefs.saveCallAlert(true, "5511999990000", 5) }
        arrive(50.0)
        assertNotNull(shown(alarm))
        forgetSensor()
        assertNull("o alarme sai da tela", shown(alarm))
        assertNull(wakeUp.nextMs)
        wrist.sent.clear()
        passWithoutSignal(60)
        assertSilent("sensor esquecido")
        assertEquals(emptyList<String>(), calls)
        assertNull(wakeUp.nextMs)
    }

    @Test fun `leitura que chega enquanto o servico para tambem e esquecida`() {
        useSibionics("AA:01")
        run { prefs.saveReAlarm(true, 5) }
        arrive(120.0)
        forgetSensor()
        scheduler.advanceTimeBy(1_000L); arrive(50.0)
        pass(1)
        wrist.sent.clear()
        assertNull(wakeUp.nextMs)
        passWithoutSignal(30)
        assertSilent("sensor esquecido")
    }

    @Test fun `na soneca nem esquecer o sensor nem sair da conta deixam o despertador marcado`() {
        useSibionics("AA:01")
        arrive(50.0)
        alerts.silenceForMinutes(60); scheduler.runCurrent()
        assertNotNull(wakeUp.nextMs)
        forgetSensor()
        assertNull("esqueceu o sensor", wakeUp.nextMs)
        pass(1)
        arrive(50.0)
        assertNotNull(wakeUp.nextMs)
        alerts.onSignedOut(); scheduler.runCurrent()
        assertNull("saiu da conta", wakeUp.nextMs)
    }

    @Test fun `processo recriado depois de esquecer nao toca e o sensor novo volta a avisar`() {
        useSibionics("AA:01")
        arrive(50.0)
        forgetSensor(); pass(1)
        wrist.sent.clear()
        alerts = newManager()
        val old = repo.currentReading.value!!
        alerts.evaluate(old); scheduler.runCurrent() // o app aberto repõe a última leitura do banco
        passWithoutSignal(30)
        assertSilent("sensor esquecido")
        assertNull(wakeUp.nextMs)

        useSibionics("AA:02")
        alerts.evaluate(old); tick()
        passWithoutSignal(19)
        assertSilent("o sensor novo ainda está no prazo")
        passWithoutSignal(1)
        assertEquals("o sensor novo não mandou nada", str(R.string.alert_title_stale), title(notice))
        arrive(52.0)
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
    }

    /** O que a tela inicial faz ao abrir: um processo novo recebe a última leitura do banco, de [ageMin] atrás. */
    private fun reopen(mgDl: Double, ageMin: Int): GlucoseReading {
        dismissAll(); wrist.sent.clear()
        alerts = newManager()
        val old = reading(mgDl, atMs = now - ageMin * min)
        repo.updateReading(old); alerts.evaluate(old); scheduler.runCurrent()
        return old
    }

    @Test fun `ao abrir a leitura de horas atras nao toca como a de agora`() {
        for ((mgDl, ageMin) in listOf(50.0 to 130, 50.0 to 9 * 60, 65.0 to 9 * 60, 300.0 to 21, 300.0 to 9 * 60, 200.0 to 60)) {
            reopen(mgDl, ageMin)
            assertSilent("$mgDl de $ageMin min atrás")
            assertNotNull("o celular pode dormir antes de conferir o sinal", wakeUp.nextMs)
            tick()
            assertEquals("$mgDl de $ageMin min atrás", str(R.string.alert_title_stale), title(notice))
            assertNull(shown(alarm))
            // A primeira leitura de verdade avisa como sempre.
            arrive(52.0)
            assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
        }
    }

    @Test fun `ao abrir a leitura recente toca, e a baixa sem sinal ainda vale por duas horas`() {
        reopen(300.0, 5)
        assertEquals(str(R.string.alert_title_urgent_high), title(alarm))
        for (ageMin in listOf(5, 60, 119)) {
            reopen(50.0, ageMin)
            assertEquals("$ageMin min", str(R.string.alert_title_urgent_low), title(alarm))
        }
        run { prefs.saveKeepLowAlarmWithoutSignal(false) }
        reopen(50.0, 60)
        assertSilent("quem desligou a baixa sem sinal")
    }

    /** O Android encerrou o app e o serviço voltou sozinho: só há a leitura guardada, e ninguém abriu a tela. */
    private fun killed(mgDl: Double, ageMin: Int) {
        dismissAll(); wrist.sent.clear()
        alerts = newManager()
        repo.updateReading(reading(mgDl, atMs = now - ageMin * min))
    }

    @Test fun `app encerrado no meio da baixa volta a tocar, repete e liga`() {
        run { prefs.saveReAlarm(true, 5); prefs.saveCallAlert(true, "5511999990000", 15) }
        killed(50.0, 2); tick()
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
        dismissAll()
        pass(5)
        assertNotNull("repete", shown(alarm))
        passWithoutSignal(15)
        assertEquals("liga", 1, calls.size)
        assertNotNull("o sem sinal entra ao lado", shown(staleBeside))
    }

    @Test fun `app encerrado no meio da baixa nao toca para quem desligou`() {
        run { prefs.saveReAlarm(true, 5); prefs.saveKeepLowAlarmWithoutSignal(false) }
        killed(50.0, 60); tick()
        assertNull("baixa sem sinal desligada", shown(alarm)); assertEquals(str(R.string.alert_title_stale), title(notice))
        turnOff(*GlucoseZone.entries.toTypedArray())
        killed(50.0, 2); tick(); passWithoutSignal(30)
        assertSilent("tudo desligado"); assertEquals(emptyList<String>(), calls)
    }

    @Test fun `app encerrado no aquecimento, na alta ou com o sensor esquecido nao toca pela leitura guardada`() {
        killed(50.0, 2)
        alerts.evaluateStaleness(repo.currentReading.value, warmingUp = true); scheduler.runCurrent()
        assertSilent("aquecendo")
        killed(300.0, 2); tick()
        assertSilent("a alta espera a próxima leitura")
        useSibionics("AA:01"); arrive(50.0); forgetSensor(); pass(1)
        val old = repo.currentReading.value!!
        killed(50.0, 2); repo.updateReading(old)
        useSibionics("AA:02"); tick()
        assertSilent("a baixa era do sensor esquecido")
    }

    @Test fun `ao abrir com tudo desligado nada toca`() {
        turnOff(*GlucoseZone.entries.toTypedArray())
        for (ageMin in listOf(5, 60, 9 * 60)) { reopen(50.0, ageMin); tick(); assertSilent("$ageMin min") }
    }

    @Test fun `leitura velha que chega durante a baixa nao apaga o alarme`() {
        turnOff(GlucoseZone.STALE)
        arrive(50.0)
        pass(30)
        alerts.evaluate(reading(110.0, atMs = now - 25 * min)); scheduler.runCurrent()
        assertNotNull(shown(alarm))
        arrive(110.0)
        assertNull(shown(alarm))
    }

    // ── 4b. Leitura que já chega atrasada ────────────────────────────────────

    /** Nuvem lenta, ou relógio do celular adiantado: a leitura é nova, mas foi medida há [ageMin] minutos. */
    private fun late(mgDl: Double, ageMin: Int = 25) = reading(mgDl, atMs = now - ageMin * min).also { repo.updateReading(it) }
    private fun arriveLate(mgDl: Double, ageMin: Int = 25) { alerts.evaluate(late(mgDl, ageMin)); scheduler.runCurrent() }
    private fun loseSignal() {
        arrive(110.0); passWithoutSignal(30)
        assertEquals(str(R.string.alert_title_stale), title(notice)); assertNull(shown(alarm))
    }

    @Test fun `baixa que chega atrasada no sem sinal toca, repete e liga`() {
        run { prefs.saveReAlarm(true, 5); prefs.saveCallAlert(true, "5511999990000", 15) }
        loseSignal()
        arriveLate(50.0)
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
        assertTrue(text(alarm)!!, text(alarm)!!.contains(str(R.string.alert_held_low_age, 25)))
        dismissAll()
        passWithoutSignal(5)
        assertEquals("repete", str(R.string.alert_title_urgent_low), title(alarm))
        passWithoutSignal(10)
        assertEquals("liga", 1, calls.size)
        passWithoutSignal(81); dismissAll(); passWithoutSignal(15)
        assertNull("duas horas depois da medição, para", shown(alarm))
    }

    @Test fun `com toda leitura atrasada a baixa toca uma vez, e o sem sinal volta quando ela passa`() {
        loseSignal()
        arriveLate(50.0)
        assertNotNull(shown(alarm))
        dismissAll(); wrist.sent.clear()
        repeat(10) { pass(1); arriveLate(51.0); tick() }
        assertSilent("a mesma baixa")
        pass(1); arriveLate(110.0)
        assertNull(shown(alarm)); assertEquals(str(R.string.alert_title_stale), title(notice))
        repeat(5) { pass(1); arriveLate(112.0); tick() }
        assertEquals("o sem sinal avisa uma vez", 1, wrist.sent.size)
        pass(1); arriveLate(50.0)
        assertEquals("baixa nova", str(R.string.alert_title_urgent_low), title(alarm))
        pass(1); arriveLate(65.0)
        assertNull("saiu da urgente", shown(alarm)); assertEquals(str(R.string.alert_title_low), title(notice))
        arrive(110.0)
        assertEquals("o sinal voltou, normal", 0, posted.size())
    }

    @Test fun `baixa que perdeu o sinal para quando uma leitura atrasada mostra que passou`() {
        run { prefs.saveReAlarm(true, 5) }
        arrive(50.0); passWithoutSignal(30)
        assertNotNull(shown(alarm))
        alerts.evaluate(reading(110.0, atMs = now - 40 * min)); scheduler.runCurrent()
        assertNotNull("mais velha que a baixa não diz nada", shown(alarm))
        arriveLate(110.0, 22)
        assertNull(shown(alarm)); assertEquals(str(R.string.alert_title_stale), title(notice))
        dismissAll(); passWithoutSignal(6)
        assertNull("nem repete", shown(alarm))
    }

    @Test fun `baixa atrasada nao toca para quem desligou, nem com mais de duas horas`() {
        run { prefs.saveReAlarm(true, 5) }
        loseSignal()
        arriveLate(50.0, 125)
        assertNull("mais de duas horas", shown(alarm))
        run { prefs.saveKeepLowAlarmWithoutSignal(false) }
        arriveLate(50.0)
        assertNull("baixa sem sinal desligada", shown(alarm))
        run { prefs.saveKeepLowAlarmWithoutSignal(true) }
        turnOff(GlucoseZone.URGENT_LOW)
        pass(1); wrist.sent.clear()
        arriveLate(50.0); pass(1); arriveLate(110.0)
        assertEquals("faixa desligada: o sem sinal fica como está", emptyList<Any>(), wrist.sent)
        dismissAll(); passWithoutSignal(5)
        assertEquals("e segue repetindo", str(R.string.alert_title_stale), title(notice))
        turnOff(*GlucoseZone.entries.toTypedArray())
        dismissAll(); wrist.sent.clear()
        repeat(12) { pass(1); arriveLate(50.0); tick() }
        assertSilent("tudo desligado"); assertEquals(emptyList<String>(), calls)
    }

    @Test fun `sem aviso na faixa da baixa, a atrasada ainda liga para quem deixou a ligacao`() {
        run { prefs.saveCallAlert(true, "5511999990000", 15) }
        turnOff(*GlucoseZone.entries.toTypedArray())
        arrive(110.0); passWithoutSignal(30)
        arriveLate(50.0); passWithoutSignal(16)
        assertEquals(1, calls.size); assertSilent("só a ligação")
    }

    @Test fun `baixa atrasada na soneca toca quando ela acaba`() {
        loseSignal()
        alerts.silenceForMinutes(10); scheduler.runCurrent(); dismissAll(); wrist.sent.clear()
        arriveLate(50.0)
        assertSilent("em soneca")
        pass(10)
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
    }

    @Test fun `a conferencia do minuto que passa na frente da avaliacao nao perde a baixa nem toca em dobro`() {
        loseSignal()
        val atrasada = late(50.0); tick()
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
        dismissAll(); alerts.evaluate(atrasada); scheduler.runCurrent()
        assertNull(shown(alarm))
        arrive(110.0); pass(1)
        val agora = reading(50.0); repo.updateReading(agora); tick()
        assertNotNull(shown(alarm))
        dismissAll(); alerts.evaluate(agora); scheduler.runCurrent()
        assertEquals(0, posted.size())
    }

    @Test fun `no seguidor a baixa atrasada diz de quem e, e a de outra pessoa conta como nova`() {
        val ana = "p1" to "Ana"; val beto = "p2" to "Beto"
        arrive(110.0, who = ana); passWithoutSignal(30)
        alerts.evaluate(reading(50.0, atMs = now - 25 * min, who = ana)); scheduler.runCurrent()
        assertEquals("Ana · ${str(R.string.alert_title_urgent_low)}", title(alarm))
        alerts.evaluate(reading(50.0, atMs = now - 40 * min, who = beto)); scheduler.runCurrent()
        assertEquals("Beto · ${str(R.string.alert_title_urgent_low)}", title(alarm))
    }

    // ── 4c. Leitura que a nuvem já entrega como velha ────────────────────────

    /** Como a consulta entrega a leitura de mais de 15 minutos: sem a faixa, e com a idade arredondada ao minuto. */
    private fun cloudOld(mgDl: Double, measuredMs: Long): GlucoseReading {
        val ageMin = Math.round((now - measuredMs) / 60_000.0)
        return reading(mgDl, atMs = now - ageMin * min).copy(zone = GlucoseZone.STALE, isStale = true).also { repo.updateReading(it) }
    }
    private fun poll(mgDl: Double, measuredMs: Long) { alerts.evaluate(cloudOld(mgDl, measuredMs)); scheduler.runCurrent() }
    /** Sem leitura nova, a consulta devolve a mesma a cada 3 min (e uns segundos), com o serviço conferindo a cada minuto. */
    private fun pollSame(times: Int, mgDl: Double, measuredMs: Long, extraMs: Long = 13_000) = repeat(times) {
        repeat(3) { pass(1); tick() }
        scheduler.advanceTimeBy(extraMs); poll(mgDl, measuredMs)
    }
    private fun freshProcess() { dismissAll(); wrist.sent.clear(); repo.clearCurrentReading(); alerts = newManager() }
    private fun noSignalLimit(minutes: Int) = run { prefs.saveSensorWarn(true, 14, minutes) }

    @Test fun `pela nuvem, app encerrado no meio da baixa volta a tocar, e uma vez so`() {
        for (limit in listOf(20, 60)) for (serviceFirst in listOf(false, true)) {
            val case = "limite $limit, serviço primeiro: $serviceFirst"
            noSignalLimit(limit); freshProcess()
            val measured = now - 40 * min
            if (serviceFirst) { alerts.evaluateStaleness(reading(50.0, atMs = measured), warmingUp = false); scheduler.runCurrent() }
            poll(50.0, measured)
            assertEquals(case, str(R.string.alert_title_urgent_low), title(alarm))
            assertEquals(case, str(R.string.alert_title_stale), title(staleBeside))
            assertEquals(case, 1, wrist.sent.count { it.first == WearableAlertKind.URGENT_LOW })
            dismissAll(); wrist.sent.clear()
            pollSame(20, 50.0, measured)
            assertSilent(case)
        }
    }

    @Test fun `pela nuvem, a idade arredondada nao faz nada tocar quando a baixa completa duas horas`() {
        for (startSec in 0L..50L step 10) for (extraMs in listOf(3_000L, 13_000L)) {
            freshProcess()
            val measured = now - 100 * min - startSec * 1_000
            poll(50.0, measured)
            assertNotNull(shown(alarm))
            dismissAll(); wrist.sent.clear()
            pollSame(12, 50.0, measured, extraMs)
            assertSilent("começa em 100 min e $startSec s, consulta a cada 3 min e ${extraMs / 1_000} s")
        }
    }

    @Test fun `pela nuvem, a baixa que so chega velha toca, repete e liga`() {
        run { prefs.saveReAlarm(true, 5); prefs.saveCallAlert(true, "5511999990000", 15) }
        val first = now
        arrive(110.0)
        pass(16); poll(110.0, first)
        assertEquals(str(R.string.alert_title_stale), title(notice)); assertNull(shown(alarm))
        pass(5); poll(50.0, now - 17 * min)
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
        dismissAll(); pass(5)
        assertEquals("repete", str(R.string.alert_title_urgent_low), title(alarm))
        pass(10)
        assertEquals("liga", 1, calls.size)
    }

    @Test fun `pela nuvem, a baixa para quando a leitura velha mostra que passou`() {
        fun assertOnlyNoSignal(case: String) {
            assertNull(case, shown(alarm)); assertNull(case, shown(staleBeside))
            assertEquals(case, str(R.string.alert_title_stale), title(notice))
        }
        var low = now
        arrive(50.0); pass(16); poll(50.0, low)
        assertNotNull(shown(alarm)); assertNotNull(shown(staleBeside))
        pass(5); poll(110.0, low + 3 * min)
        assertOnlyNoSignal("já estava sem sinal")

        freshProcess(); low = now
        arrive(50.0); pass(17); poll(110.0, low + min)
        assertOnlyNoSignal("a mesma consulta traz o sem sinal")

        freshProcess(); low = now
        arrive(50.0); pass(22); cloudOld(110.0, low + min); tick()
        assertOnlyNoSignal("a tela inicial buscou, e o serviço conferiu antes")
    }

    @Test fun `pela nuvem, a baixa velha nao toca para quem desligou, nem com mais de duas horas`() {
        fun check(case: String, ageMin: Int, expectNoSignal: Boolean = true) {
            for (limit in listOf(20, 60)) {
                noSignalLimit(limit); freshProcess()
                val measured = now - ageMin * min
                poll(50.0, measured)
                assertNull(case, shown(alarm))
                assertEquals(case, if (expectNoSignal) str(R.string.alert_title_stale) else null, title(notice))
                dismissAll(); wrist.sent.clear()
                pollSame(8, 50.0, measured)
                assertSilent("$case, limite $limit")
            }
        }
        check("mais de duas horas", 130)
        run { prefs.saveKeepLowAlarmWithoutSignal(false) }
        check("baixa sem sinal desligada", 40)
        run { prefs.saveKeepLowAlarmWithoutSignal(true) }
        turnOff(GlucoseZone.URGENT_LOW)
        check("faixa desligada", 40)
        turnOff(*GlucoseZone.entries.toTypedArray())
        check("tudo desligado", 40, expectNoSignal = false)
    }

    @Test fun `pela nuvem, normal ou alta velha so avisa sem sinal, uma vez`() {
        for (mgDl in listOf(110.0, 300.0)) for (limit in listOf(20, 60)) {
            noSignalLimit(limit); freshProcess()
            val measured = now - 16 * min
            poll(mgDl, measured)
            assertNull(shown(alarm)); assertEquals(str(R.string.alert_title_stale), title(notice))
            dismissAll(); wrist.sent.clear()
            pollSame(20, mgDl, measured)
            assertSilent("$mgDl, limite $limit")
        }
    }

    @Test fun `esquecer um sensor que nao e o da fonte em uso nao cala nada`() {
        run { prefs.saveReAlarm(true, 5) }
        arrive(50.0)
        forgetSensor() // a fonte é a nuvem, que segue mandando leitura
        pass(1)
        assertNotNull(shown(alarm))
        assertNotNull(wakeUp.nextMs)
    }

    @Test fun `sair da conta desmarca o despertador`() {
        arrive(50.0)
        assertNotNull(wakeUp.nextMs)
        alerts.onSignedOut(); scheduler.runCurrent()
        assertNull(wakeUp.nextMs)
    }

    // ── 5. Queda rápida já baixo ─────────────────────────────────────────────

    @Test fun `baixa urgente caindo rapido usa o alarme a ligacao e o SMS da baixa urgente`() {
        turnOff(GlucoseZone.QUICK_DROP)
        run { prefs.saveCallAlert(true, "5511999990000", 2); prefs.saveSmsAlert(true, "5511999990001", "") }
        arrive(45.0, "↓↓")
        assertTrue(title(alarm)!!, title(alarm)!!.startsWith(str(R.string.alert_title_urgent_low)))
        val sms = shadowOf(context.getSystemService(SmsManager::class.java)).lastSentTextMessageParams
        assertEquals("5511999990001", sms.destinationAddress)
        assertTrue(sms.text, sms.text.contains("45"))
        pass(2)
        assertEquals(listOf("5511999990000"), calls)
    }

    @Test fun `baixa caindo rapido soma os tipos ligados na baixa e na queda rapida`() {
        // Padrão: baixa só notifica; queda rápida toca alarme.
        arrive(62.0, "↓↓")
        assertEquals("${str(R.string.alert_title_low)} · ${str(R.string.alert_title_quick_drop)}", title(alarm))
        assertNotNull(shown(notice))
        assertEquals(WearableAlertKind.LOW to WearableAlertKind.QUICK_DROP, wrist.sent.single().let { it.first to it.third })
    }

    @Test fun `quem desligou a queda rapida ouve so o que ligou na baixa`() {
        turnOff(GlucoseZone.QUICK_DROP)
        arrive(62.0, "↓↓")
        assertNull(shown(alarm))
        assertNotNull(shown(notice))
    }

    @Test fun `ja baixo e comecou a despencar avisa uma vez`() {
        arrive(66.0)
        assertNull(shown(alarm))
        arrive(62.0, "↓↓")
        assertNotNull(shown(alarm))
        dismissAll()
        arrive(60.0, "↓"); arrive(57.0, "↓↓")
        assertNull("seta oscilando não toca a cada leitura", shown(alarm))
    }

    @Test fun `queda rapida acima da baixa segue sendo queda rapida`() {
        arrive(120.0, "↓↓")
        assertEquals(str(R.string.alert_title_quick_drop), title(alarm))
    }

    // ── Quem não quer alarme nenhum ──────────────────────────────────────────

    @Test fun `com todos os tipos desligados nada toca em nenhuma situacao`() {
        turnOff(*ALERT_ZONES.toTypedArray())
        run { prefs.savePredictive(false, 15); prefs.saveReAlarm(true, 1) }
        for (v in listOf(120.0, 66.0, 62.0, 45.0, 39.0, 200.0, 300.0)) for (a in listOf("→", "↓↓")) { arrive(v, a); pass(1) }
        arrive(45.0, "↓↓"); passWithoutSignal(40)
        arrive(45.0)
        alerts.silenceForMinutes(10); arrive(50.0, "↓↓"); pass(11); arrive(50.0, "↓↓"); tick()
        alerts.silenceForMinutes(10); alerts.clearSilence(); scheduler.runCurrent()
        assertSilent("tudo desligado")
        assertEquals("nem histórico de alerta", 0, run { db.alertLogDao().getFrom(0L) }.size)
    }

    // ── 11. De quem é a glicemia ─────────────────────────────────────────────

    @Test fun `no modo seguidor o alerta diz de quem e`() {
        arrive(50.0, who = "p1" to "Ana")
        assertEquals("Ana · ${str(R.string.alert_title_urgent_low)}", title(alarm))
        assertEquals("Ana", run { db.alertLogDao().getFrom(0L) }.single().title)
    }

    @Test fun `trocar de pessoa durante a baixa nao cala a baixa da outra`() {
        arrive(50.0, who = "p1" to "Ana")
        alerts.onSubjectChanged("p2"); scheduler.runCurrent()
        assertNull("o alarme da Ana sai da tela", shown(alarm))
        arrive(52.0, who = "p2" to "Beto")
        assertEquals("Beto · ${str(R.string.alert_title_urgent_low)}", title(alarm))
        // O aviso de troca que chega atrasado não apaga o alarme de quem já é a pessoa atual.
        alerts.onSubjectChanged("p2"); scheduler.runCurrent()
        assertNotNull(shown(alarm))
    }

    @Test fun `leitura de outra pessoa sem aviso de troca tambem comeca do zero`() {
        arrive(50.0, who = "p1" to "Ana")
        arrive(52.0, who = "p2" to "Beto")
        assertEquals("Beto · ${str(R.string.alert_title_urgent_low)}", title(alarm))
        assertEquals(listOf("Beto", "Ana"), run { db.alertLogDao().getFrom(0L) }.sortedByDescending { it.id }.map { it.title })
    }

    @Test fun `sair da conta cala os alarmes dela`() {
        arrive(50.0)
        alerts.onSignedOut(); scheduler.runCurrent()
        assertNull(shown(alarm))
        arrive(52.0)
        assertNotNull("a conta seguinte avisa a própria baixa", shown(alarm))
    }

    // ── 6. LO ────────────────────────────────────────────────────────────────

    @Test fun `LO alarma como baixa urgente e aparece como LO`() {
        arrive(39.0, "↓", SensorRangeMark.LO)
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
        assertEquals("LO ↓", text(alarm))
    }

    // ── Celular sem espaço: o banco recusa a gravação ────────────────────────

    @Test fun `com o banco recusando gravacao a baixa toca, repete, liga e manda SMS`() {
        run { prefs.saveCallAlert(true, "5511999990000", 2); prefs.saveSmsAlert(true, "5511999990001", ""); prefs.saveReAlarm(true, 5) }
        db.openHelper.writableDatabase.execSQL("PRAGMA query_only=ON")
        arrive(45.0)
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
        assertNotNull("SMS", shadowOf(context.getSystemService(SmsManager::class.java)).lastSentTextMessageParams)
        pass(2)
        assertEquals("liga", listOf("5511999990000"), calls)
        dismissAll(); pass(3)
        assertEquals("repete", str(R.string.alert_title_urgent_low), title(alarm))
    }

    // ── Calibração por ponta de dedo ─────────────────────────────────────────

    @Test fun `calibracao que esconderia a baixa nao cala o alarme, e ele diz o valor do sensor`() {
        run { prefs.saveSmsAlert(true, "5511999990001", "baixa {sgv}") }
        val zone = com.gluview.app.domain.model.GlucoseThresholds.DEFAULT.classify(72.0, "→", uncalibratedMgDl = 50.0)
        run { alerts.evaluate(GlucoseReading(72.0, "→", "→", "", zone, 0, false, epochMs = now, uncalibratedMgDl = 50.0)) }
        scheduler.runCurrent()
        assertEquals(str(R.string.alert_title_urgent_low), title(alarm))
        val why = str(R.string.alert_low_without_calibration, "50 mg/dL")
        assertTrue(text(alarm)!!, text(alarm)!!.let { "72" in it && why in it })
        assertTrue(why in texts.lastSentTextMessageParams.text)
    }

    @Test fun `ligar a calibracao com a glicemia parada nao vira queda prevista`() {
        run {
            prefs.savePredictive(true, 30)
            (0..10).forEach { i ->
                val calibrated = i >= 5
                db.glucoseDao().insertIfNotExists(com.gluview.app.data.local.entity.GlucoseEntity(dateMs = now - (10 - i) * min,
                    sgvMgDl = if (calibrated) 80.0 else 105.0, direction = "→", arrow = "→", status = "normal", delta = 0,
                    isStale = false, minutesAgo = 0, rawValue = 105.0 / 18.0182, sensorMac = "S", uncalibratedMgDl = 105.0.takeIf { calibrated }))
            }
        }
        arrive(80.0)
        assertSilent("degrau da calibração")
    }

    // ── Oscilar na fronteira da baixa urgente ────────────────────────────────

    private val texts get() = shadowOf(context.getSystemService(SmsManager::class.java))
    private fun everyMinute(vararg values: Int) = values.forEach { arrive(it.toDouble()); pass(1) }

    @Test fun `glicemia que oscila em 55 leva a ligacao na hora marcada e uma vez so`() {
        run { prefs.saveCallAlert(true, "5511999990000", 5) }
        everyMinute(54, 56, 55, 56)
        assertEquals(emptyList<String>(), calls)
        everyMinute(56, 54, 56, 54, 56, 54, 56, 54, 56, 54, 56, 54)
        assertEquals("uma ligação, cinco minutos depois da primeira urgente", listOf("5511999990000"), calls)
        everyMinute(*IntArray(24) { if (it % 2 == 0) 56 else 54 })
        assertEquals("segue baixa meia hora depois: liga de novo", 2, calls.size)
    }

    @Test fun `ligacao de baixa que passou nao sai, e a baixa seguinte conta do zero`() {
        run { prefs.saveCallAlert(true, "5511999990000", 5) }
        everyMinute(54, 56, 80, 82, 81, 84, 54)
        assertEquals(emptyList<String>(), calls)
        pass(4)
        assertEquals(1, calls.size)
    }

    @Test fun `SMS nao se repete a cada troca de faixa, a piora passa uma vez e o reinicio nao manda outro`() {
        run { prefs.saveSmsAlert(true, "5511999990001", "") }
        fun sent(): String? = texts.lastSentTextMessageParams?.text.also { texts.clearLastSentTextMessageParams() }
        arrive(66.0); assertNotNull("entrou na baixa", sent())
        pass(1); arrive(54.0); assertNotNull("piorou para urgente", sent())
        for (v in listOf(56.0, 54.0, 71.0, 69.0, 54.0)) { pass(1); arrive(v); assertNull("$v", sent()) }
        alerts = newManager(); pass(1); arrive(53.0)
        assertNull("processo novo na mesma baixa", sent())
        pass(15); arrive(60.0)
        assertNotNull("quinze minutos depois avisa de novo", sent())
    }

    @Test fun `SMS que nao saiu e tentado na proxima entrada na baixa e aparece na Saude dos alarmes`() {
        run { prefs.saveSmsAlert(true, "5511999990001", "") }
        arrive(54.0)
        alerts.onSmsResult(sent = false, code = 2)
        assertTrue(alerts.lastSmsFailed)
        texts.clearLastSentTextMessageParams()
        pass(1); arrive(60.0)
        assertNotNull(texts.lastSentTextMessageParams)
        alerts.onSmsResult(sent = true, code = -1)
        assertTrue(!alerts.lastSmsFailed)
    }

    @Test fun `SMS diz a hora da medicao`() {
        run { prefs.saveSmsAlert(true, "5511999990001", "baixa {sgv}") }
        arrive(54.0)
        val hour = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(now))
        assertEquals("baixa 54 " + str(R.string.alert_sms_measured_at, hour), texts.lastSentTextMessageParams.text)
    }

    @Test fun `mensagem longa vai em partes`() {
        run { prefs.saveSmsAlert(true, "5511999990001", "Atenção: a glicemia está baixa, em {sgv} {arrow}. Ligue para mim agora e, se eu não atender, venha até aqui.") }
        arrive(54.0)
        assertNull(texts.lastSentTextMessageParams)
        assertTrue(texts.lastSentMultipartTextMessageParams.parts.size > 1)
    }

    @Test fun `sem sinal ao lado da baixa tambem se repete, e fica sozinho quando ela deixa de valer`() {
        run { prefs.saveReAlarm(true, 5) }
        arrive(50.0)
        passWithoutSignal(30)
        assertNotNull(shown(staleBeside))
        dismissAll(); passWithoutSignal(6)
        assertNotNull("a baixa repete", shown(alarm))
        assertNotNull("o sem sinal também", shown(staleBeside))
        passWithoutSignal(95); dismissAll(); passWithoutSignal(6)
        assertNull("a baixa de duas horas atrás não", shown(alarm))
        assertEquals(str(R.string.alert_title_stale), title(notice))
        assertNull(shown(staleBeside))
    }

    @Test fun `com a repeticao desligada o sem sinal ao lado da baixa toca uma vez`() {
        run { prefs.saveReAlarm(false, 5) }
        arrive(50.0); passWithoutSignal(30); dismissAll(); passWithoutSignal(30)
        assertEquals(0, posted.size())
    }

    /** SIB-P8, L3D#9 e BRG-P8: o sensor só diz "caindo", e a queda de 3 por minuto passava calada. */
    @Test fun `queda rapida medida nas leituras toca, e o buraco de 2 horas nao`() {
        fun sensor(mgDl: Double) {
            val r = run { repo.storeExternalReading(now, mgDl, "↓", 0, makeCurrent = true, sensorMac = "AA:BB") }
            alerts.evaluate(r); scheduler.runCurrent()
        }
        turnOff(GlucoseZone.STALE)
        sensor(175.0); pass(120); sensor(90.0)
        assertSilent("de 175 para 90 em 2 horas")
        pass(120)
        for (v in listOf(170.0, 155.0, 140.0)) { sensor(v); pass(5) }
        assertEquals(str(R.string.alert_title_quick_drop), title(alarm))
    }
}
