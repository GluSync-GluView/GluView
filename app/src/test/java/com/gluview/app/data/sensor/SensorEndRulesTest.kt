package com.gluview.app.data.sensor

import com.gluview.app.R
import com.gluview.app.data.sibionics.SibionicsSensorStatus
import com.gluview.app.data.source.DataSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Cada aviso sai uma vez por sensor, na hora certa; nunca atrasado nem com dado desconhecido. */
class SensorEndRulesTest {

    private val start = 1_800_000_000_000L
    private val life = 15 * 24 * 60
    private val h = 3_600_000L
    private val end = start + life * 60_000L

    /** Passa o relógio de [from] a [to] minuto a minuto e devolve (minuto antes do fim, etapa) de cada aviso. */
    private fun run(from: Long, to: Long, saved0: SensorEndRecord? = null, key: String = "LIBRE2_PLUS:A",
                    startAt: (Long) -> Long = { start }): Pair<List<Pair<Long, SensorEndStage>>, SensorEndRecord?> {
        var saved = saved0
        val shown = mutableListOf<Pair<Long, SensorEndStage>>()
        var now = from
        while (now <= to) {
            // Ida e volta pelo texto salvo, como no app (sobrevive a reinício).
            val r = SensorEndRules.check(key, startAt(now), life, SensorEndRecord.decode(saved?.encode()), now)
            r?.show?.let { shown += (end - now) / 60_000L to it }
            saved = r?.record ?: saved
            now += 60_000L
        }
        return shown to saved
    }

    @Test fun `avisa 24 h, 2 h e no fim, uma vez cada`() {
        val (shown, _) = run(start + 60_000L, end + 30 * h)
        assertEquals(listOf(1440L to SensorEndStage.DAY, 120L to SensorEndStage.HOURS, 0L to SensorEndStage.END), shown)
    }

    @Test fun `inicio que balanca alguns minutos nao repete aviso`() {
        val (shown, _) = run(end - 30 * h, end + 2 * h, startAt = { now -> start + (now / 60_000L % 7 - 3) * 60_000L })
        assertEquals(listOf(SensorEndStage.DAY, SensorEndStage.HOURS, SensorEndStage.END), shown.map { it.second })
    }

    @Test fun `na primeira execucao nao solta aviso atrasado`() {
        val (soon, saved) = run(end - 5 * h, end - 4 * h)
        assertEquals("o de 24 h já tinha passado", emptyList<Any>(), soon)
        val (later, _) = run(end - 4 * h, end + h, saved)
        assertEquals(listOf(SensorEndStage.HOURS, SensorEndStage.END), later.map { it.second })
        assertEquals("sensor já além do prazo ao instalar", emptyList<Any>(), run(end + 48 * h, end + 50 * h).first)
    }

    @Test fun `celular desligado mostra so o mais recente, e nada se faz dias que acabou`() {
        val saved = run(end - 40 * h, end - 39 * h).second
        assertEquals(listOf(SensorEndStage.HOURS), run(end - h, end - h, saved).first.map { it.second })
        assertEquals(listOf(SensorEndStage.END), run(end + 3 * h, end + 4 * h, saved).first.map { it.second })
        assertEquals(emptyList<Any>(), run(end + 72 * h, end + 73 * h, saved).first)
    }

    @Test fun `sensor novo recomeca, mesmo com o mesmo serial de transmissor`() {
        val old = run(end - 30 * h, end + h).second
        val r = SensorEndRules.check("DEXCOM_G6:TX", end + 2 * h, life, old?.copy(sensorKey = "DEXCOM_G6:TX"), end + 3 * h)
        assertNotNull(r)
        assertEquals(emptySet<SensorEndStage>(), r!!.record.shown)
        assertNull(r.show)
    }

    @Test fun `hora do celular mudando nao dispara duas vezes`() {
        val saved = run(end - 25 * h, end - 23 * h).second
        // Relógio volta 3 h (viagem ou ajuste) e anda de novo.
        assertEquals(emptyList<Any>(), run(end - 26 * h, end - 23 * h, saved).first)
    }

    @Test fun `sem inicio ou sem prazo nao afirma nada`() {
        assertNull(SensorEndRules.check("x", 0L, life, null, start))
        assertNull(SensorEndRules.check("x", start, 0, null, start))
    }

    @Test fun `prazo por sensor`() {
        val st = SibionicsSensorStatus()
        fun days(t: DataSourceType, model: Int = 0, status: SibionicsSensorStatus = st, wear: Int = 0) =
            SensorEndNotifier.lifeMinutes(t, model, status, 14, wear) / 1440.0
        assertEquals(15.0, days(DataSourceType.LIBRE2_PLUS, R.string.sensor_model_libre2_plus), 0.0)
        assertEquals(14.0, days(DataSourceType.LIBRE2_PLUS, R.string.sensor_model_libre2), 0.0)
        assertEquals(14.0, days(DataSourceType.LIBRE3, wear = 20_160), 0.0)
        assertEquals("Libre 3 sem NFC lido", 0.0, days(DataSourceType.LIBRE3), 0.0)
        assertEquals(14.0, days(DataSourceType.SIBIONICS_CHINES), 0.0)
        assertEquals(14.0, days(DataSourceType.ACCU_CHEK_SMARTGUIDE), 0.0)
        assertEquals(13.0, days(DataSourceType.ACCU_CHEK_SMARTGUIDE, status = st.copy(expiryMinutes = 13 * 1440)), 0.0)
        assertEquals(10.0, days(DataSourceType.DEXCOM_G7), 0.0)
        for (t in listOf(DataSourceType.GLUSYNC, DataSourceType.NOTIFICATION_APP, DataSourceType.XDRIP_BROADCAST_IN, DataSourceType.MEDLEVENSOHN_SMART2))
            assertEquals(t.id, 0.0, days(t), 0.0)
    }

    @Test fun `registro estragado e ignorado`() {
        for (s in listOf(null, "", "x", "a|b|c", "a|1")) assertNull(SensorEndRecord.decode(s))
        val r = SensorEndRecord("K:1", 5L, setOf(SensorEndStage.DAY))
        assertEquals(r, SensorEndRecord.decode(r.encode()))
    }
}
