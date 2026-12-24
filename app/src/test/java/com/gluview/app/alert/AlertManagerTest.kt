package com.gluview.app.alert

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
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
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.therapy.CalibrationManager
import com.gluview.app.util.AppLogger
import com.gluview.wearables.core.WearableAlertKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        AppLogger(context, db.appLogDao()), SignalLossReader(context, prefs, SibionicsStatusHolder()), context, scope) { now }
        .also { scheduler.runCurrent() }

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

    private val alarm = NotificationHelper.NOTIF_ID_ALERT_ALARM
    private val notice = NotificationHelper.NOTIF_ID_ALERT_NOTIFICATION
    private val staleBeside = NotificationHelper.NOTIF_ID_STALE_BESIDE_NOTIFICATION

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
        pass(125); arrive(50.0)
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
        assertNull(shadowOf(context).nextStartedActivity)
        passWithoutSignal(1)
        assertEquals(Intent.ACTION_CALL, shadowOf(context).nextStartedActivity.action)
    }

    @Test fun `sem sinal fora da baixa segue como antes`() {
        arrive(200.0)
        passWithoutSignal(30)
        assertEquals(str(R.string.alert_title_stale), title(notice))
        assertNull(shown(staleBeside))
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
        assertEquals(Intent.ACTION_CALL, shadowOf(context).nextStartedActivity.action)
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
}
