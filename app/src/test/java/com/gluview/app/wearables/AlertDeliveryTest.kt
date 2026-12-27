package com.gluview.app.wearables

import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.ui.screen.wearables.DeliveryNote
import com.gluview.app.util.TimeFormat
import com.gluview.app.wearables.huami.HuamiAlertSender
import com.gluview.app.wearables.huami.HuamiAlertSender.CallResult
import com.gluview.app.wearables.hub.AlertDelivery
import com.gluview.app.wearables.hub.AlertTransport
import com.gluview.app.wearables.hub.DeliveryStatus
import com.gluview.app.wearables.hub.HuamiAlertTransport
import com.gluview.app.wearables.hub.WearablesHub
import com.gluview.wearables.core.AlertPhase
import com.gluview.wearables.core.SendResult
import com.gluview.wearables.core.VibrationStyle
import com.gluview.wearables.core.WearableAlertKind
import com.gluview.wearables.core.WearableCommand
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pacote 8.3: o alerta que não chega ao pulso aparece na tela, e só sai da fila quando deixa de valer. */
class AlertDeliveryTest {
    private val t = 1_800_000_000_000L
    private val min = 60_000L
    private fun d(phase: AlertPhase, at: Long = t) = AlertDelivery(WearableAlertKind.LOW, at, phase)

    @Test fun `a ultima falha continua a vista depois de uma entrega boa`() {
        val gaveUp = DeliveryStatus().next(d(AlertPhase.RETRYING)).next(d(AlertPhase.GAVE_UP))
        assertEquals(AlertPhase.GAVE_UP, gaveUp.lastFailure(t + 31 * min)?.phase)
        val later = gaveUp.next(d(AlertPhase.DELIVERED, t + 60 * min))
        assertNull(later.pending(t + 61 * min))
        assertEquals(t, later.lastFailure(t + 61 * min)?.alertAtMs)
        assertNull("falha antiga some da tela", later.lastFailure(t + 8 * 24 * 60 * min))
    }

    @Test fun `alerta que deixou de valer sem chegar conta como falha, o que nem foi tentado nao`() {
        val dropped = DeliveryStatus().next(d(AlertPhase.RETRYING)).next(d(AlertPhase.DROPPED))
        assertEquals(AlertPhase.DROPPED, dropped.lastFailure(t + min)?.phase)
        assertNull(dropped.pending(t + min))
        assertNull(DeliveryStatus().next(d(AlertPhase.DROPPED)).lastFailure(t + min))
        // A chamada tocou, e a soneca no celular encerrou: a pessoa foi avisada.
        val answered = DeliveryStatus().next(d(AlertPhase.UNANSWERED)).next(d(AlertPhase.DROPPED))
        assertNull(answered.lastFailure(t + min)); assertNull(answered.pending(t + min))
    }

    @Test fun `tentativa interrompida pelo fim do app vira falha`() {
        val s = DeliveryStatus().next(d(AlertPhase.RETRYING))
        assertTrue(s.pending(t + 5 * min) != null); assertNull(s.lastFailure(t + 5 * min))
        assertNull(s.pending(t + 31 * min)); assertEquals(t, s.lastFailure(t + 31 * min)?.alertAtMs)
    }

    @Test fun `alerta que o relogio nao buscou vira falha, e deixa de ser quando ele busca`() {
        val waiting = DeliveryStatus().next(d(AlertPhase.WAITING))
        assertEquals(AlertPhase.WAITING, waiting.pending(t + 5 * min)?.phase); assertNull(waiting.lastFailure(t + 5 * min))
        assertNull(waiting.pending(t + 16 * min)); assertEquals(t, waiting.lastFailure(t + 16 * min)?.alertAtMs)
        val second = waiting.next(d(AlertPhase.WAITING, t + 2 * min))
        assertEquals(t, second.lastFailure(t + 3 * min)?.alertAtMs)
        val read = second.next(d(AlertPhase.DELIVERED)).next(d(AlertPhase.DELIVERED, t + 2 * min))
        assertNull(read.lastFailure(t + 3 * min)); assertNull(read.pending(t + 3 * min))
        assertEquals("buscou antes de a espera ser anotada", AlertPhase.DELIVERED,
            DeliveryStatus().next(d(AlertPhase.DELIVERED)).next(d(AlertPhase.WAITING)).last?.phase)
    }

    @Test fun `registro vai e volta do arquivo`() {
        assertEquals(d(AlertPhase.NO_ANSWER), AlertDelivery.decode(d(AlertPhase.NO_ANSWER).encode()))
        assertNull(AlertDelivery.decode(null)); assertNull(AlertDelivery.decode("LOW;x;FOO"))
    }

    @Test fun `a tela diz a hora, e o dia quando nao e hoje`() {
        val s = DeliveryStatus().next(d(AlertPhase.NO_ANSWER))
        val today = DeliveryNote.of(s, t + min, TimeFormat.H24)!!
        assertFalse(today.pending); assertEquals(5, today.time.length)
        assertTrue(DeliveryNote.of(s, t + 3 * 24 * 60 * min, TimeFormat.H24)!!.time.length > 5)
        assertNull(DeliveryNote.of(DeliveryStatus(), t, TimeFormat.H24))
    }

    @Test fun `chamada sem resposta nao e entrega`() = runBlocking {
        assertEquals(SendResult.NO_ANSWER, HuamiAlertTransport.result(HuamiAlertSender.Outcome(true, CallResult.TIMEOUT)))
        assertEquals(SendResult.DELIVERED, HuamiAlertTransport.result(HuamiAlertSender.Outcome(true, CallResult.REJECTED)))
        assertEquals(SendResult.DELIVERED, HuamiAlertTransport.result(HuamiAlertSender.Outcome(true)))
        assertEquals(SendResult.FAILED, HuamiAlertTransport.result(HuamiAlertSender.Outcome(false)))

        val events = Channel<ByteArray>(Channel.UNLIMITED)
        events.send(byteArrayOf(0x01)) // outro evento da pulseira não responde a chamada
        events.send(byteArrayOf(HuamiAlertSender.EVENT_CALL_REJECT))
        assertEquals(CallResult.REJECTED, HuamiAlertSender.awaitAnswer(events, CompletableDeferred()))
        assertEquals("conexão caiu tocando", CallResult.NONE, HuamiAlertSender.awaitAnswer(events, CompletableDeferred(Unit)))
    }

    @Test fun `alerta atrasado leva a hora em que aconteceu`() = runBlocking {
        val a = WearableCommand.Alert(WearableAlertKind.LOW, "Glicose baixa", "62 mg/dL", VibrationStyle.TRIPLE, atMs = t)
        val time: suspend (Long) -> String = { if (it == t) "14:05" else "?" }
        assertEquals("62 mg/dL", AlertTransport.withTime(a, t + min, time).body)
        assertEquals("14:05 · 62 mg/dL", AlertTransport.withTime(a, t + 5 * min, time).body)
        assertEquals("teste, sem hora do alerta", "62 mg/dL", AlertTransport.withTime(a.copy(atMs = 0L), t, time).body)
    }

    @Test fun `so a glicemia que desmente o alerta o tira da fila`() {
        fun over(k: WearableAlertKind) = GlucoseZone.entries.filter { WearablesHub.isOver(k, it) }.toSet()
        assertEquals(setOf(GlucoseZone.NORMAL, GlucoseZone.HIGH, GlucoseZone.URGENT_HIGH), over(WearableAlertKind.LOW))
        assertEquals(over(WearableAlertKind.LOW), over(WearableAlertKind.URGENT_LOW))
        assertEquals(setOf(GlucoseZone.NORMAL, GlucoseZone.LOW, GlucoseZone.URGENT_LOW), over(WearableAlertKind.HIGH))
        assertFalse("sem sinal continua valendo", GlucoseZone.STALE in over(WearableAlertKind.STALE))
        assertFalse("a baixa prevista parte da glicemia normal", GlucoseZone.NORMAL in over(WearableAlertKind.PREDICTIVE))
    }
}
