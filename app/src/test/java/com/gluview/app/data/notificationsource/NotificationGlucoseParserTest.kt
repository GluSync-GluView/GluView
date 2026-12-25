package com.gluview.app.data.notificationsource

import com.gluview.app.domain.model.SensorRangeMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Plano 27, A2. Casos dos testes do Strimma (`GlucoseParserTest`, `AttemptingNotificationTest`) e
 * dos formatos que o GDH registra nos comentários do `NotificationReceiver` (Signos, Dexcom G7).
 * Ainda não há captura real (A1 depende do aparelho): quando houver, entram como fixtures aqui.
 */
class NotificationGlucoseParserTest {

    private fun mg(vararg texts: String?, hint: GlucoseTextUnit? = null) =
        NotificationGlucoseParser.parse(texts.toList(), hint)?.mgDl

    private fun mmol(v: Double) = Math.round(v * NotificationGlucoseParser.MGDL_PER_MMOL).toDouble()

    // ── Strimma: tryParseGlucose ──
    @Test fun dot_and_comma_decimal_are_mmol() {
        assertEquals(mmol(13.5), mg("13.5"))
        assertEquals(mmol(13.5), mg("13,5"))
        assertEquals(mmol(7.8), mg("7.8"))
    }

    @Test fun unit_suffix_is_stripped() {
        assertEquals(mmol(5.6), mg("5.6 mmol/L"))
        assertEquals(mmol(5.6), mg("5,6 mmol/l"))
        assertEquals(120.0, mg("120 mg/dL"))
        assertEquals(120.0, mg("120mg/dl"))
    }

    @Test fun invisible_characters_are_stripped() {
        assertEquals(mmol(8.3), mg("8,3 mmol/L"))
        assertEquals(mmol(6.1), mg("⁠6,1"))
        assertEquals(112.0, mg("112 mg/dL"))
    }

    @Test fun arrows_are_stripped_and_read_as_trend() {
        val r = NotificationGlucoseParser.parse(listOf("↗ 9,2"))!!
        assertEquals(mmol(9.2), r.mgDl, 0.0)
        assertEquals("↗", r.trend)
        assertEquals(mmol(5.5), mg("5,5 ↓"))
        assertEquals(mmol(7.0), mg("→7,0"))
    }

    @Test fun clamp_signs_keep_the_boundary_value() {
        assertEquals(mmol(3.9), mg("≤3,9"))
        assertEquals(mmol(3.9), mg("≥3.9"))
        assertEquals(39.0, mg("<40"))   // piso do sensor: "LO", não uma medida de 40
    }

    @Test fun empty_blank_arrow_only_and_words_give_nothing() {
        assertNull(mg(""))
        assertNull(mg("   "))
        assertNull(mg("↗"))
        assertNull(mg("Strimma"))
        assertNull(mg("CamAPS FX"))
        assertNull(mg("---"))
    }

    private fun mark(vararg t: String?, hint: GlucoseTextUnit? = null) = NotificationGlucoseParser.parse(t.toList(), hint)?.mark

    @Test fun lo_and_hi_are_never_dropped() {
        for (t in listOf("LO", "LOW", "BAIXO", "BAJO", "LO ↓", "LO mg/dL", "<40", "< 40 mg/dL", "≤40", "35 mg/dL", "1,9 mmol/L", "<2.2 mmol/L"))
            assertEquals("$t", SensorRangeMark.LO to 39.0, NotificationGlucoseParser.parse(listOf(t))?.let { it.mark to it.mgDl })
        for (t in listOf("HI", "HIGH", "ALTO", "HI ↑", ">400", "≥ 400 mg/dL", "520 mg/dL", "29,1 mmol/L"))
            assertEquals("$t", SensorRangeMark.HI to 401.0, NotificationGlucoseParser.parse(listOf(t))?.let { it.mark to it.mgDl })
        assertEquals("a seta que o app mostrou vale", "↓", NotificationGlucoseParser.parse(listOf("LO ↓"))!!.trend)
    }

    @Test fun a_number_in_any_text_wins_over_lo_and_hi() {
        for (texts in listOf(listOf("LOW", "82"), listOf("HIGH", "Glicose 240 mg/dL"), listOf("BAIXO", "65 mg/dL ↓"))) {
            assertNull("$texts", NotificationGlucoseParser.parse(texts)!!.mark)
        }
        assertEquals(82.0, mg("LOW", "82"))
        assertNull("um número medido não vira marca", mark("40")); assertNull(mark("400")); assertNull(mark("<120"))
    }

    @Test fun words_and_small_numbers_that_are_not_glucose_stay_ignored() {
        for (t in listOf("Low", "Baixo", "Hi", "Bateria BAIXO", "LOW battery", "Nivel ALTO de alerta", "15 mg/dL", "3 mg/dL", "-25 mg/dL", "35", "1,9", "35 min"))
            assertNull(t, NotificationGlucoseParser.parse(listOf(t)))
    }

    @Test fun mgdl_range_is_39_to_500() {
        assertEquals(40.0, mg("40"))
        assertEquals(39.0, mg("39"))
        assertEquals(500.0, mg("500"))
        assertNull(mg("501"))
        assertNull(mg("38"))
        assertNull(mg("10"))
        // 2,1 mmol/L = 37,8 mg/dL: fora da faixa.
        assertNull(mg("2,1"))
    }

    @Test fun signed_numbers_are_deltas_never_glucose() {
        assertNull(mg("-3.5"))
        assertNull(mg("+2,5"))
        assertNull(mg("−0,3"))
        assertNull(mg("+12"))
    }

    @Test fun three_digit_decimal_is_rejected() {
        assertNull(mg("120.5"))
    }

    // ── Strimma: AttemptingNotificationTest (CamAPS, contentView) ──
    @Test fun camaps_value_with_mode_word_is_read() {
        // contentView: valor, seta, estado — o número vale mesmo com "Attempting".
        val r = NotificationGlucoseParser.parse(listOf("14,3", "→", "Attempting", "CamAPS FX"), GlucoseTextUnit.MMOL)!!
        assertEquals(mmol(14.3), r.mgDl, 0.0)
        assertEquals("→", r.trend)
        assertNull(mg("---", "→", "Attempting", hint = GlucoseTextUnit.MMOL))
    }

    @Test fun camaps_delta_in_its_own_text_view_is_not_the_value() {
        assertEquals(mmol(5.7), mg("5,7", "+0,4", hint = GlucoseTextUnit.MMOL))
        assertEquals(mmol(5.7), mg("+2,5", "5,7", hint = GlucoseTextUnit.MMOL))
    }

    // ── Ordem dos textos: contentView → título → texto → ticker ──
    @Test fun first_text_with_a_value_wins() {
        assertEquals(98.0, mg("98", "Glicose 105 mg/dL"))
        // Eversense: valor só no ticker.
        assertEquals(134.0, mg(null, "Eversense", "Transmissor conectado", "134"))
    }

    // ── GDH: frases com o número dentro ──
    @Test fun signos_text_with_unit() {
        // Log do GDH: title `Signos`, text `114 mg/dL`; a de "Reconnecting ..." não tem número.
        assertEquals(114.0, mg("Signos", "114 mg/dL"))
        assertNull(mg("Signos", "Reconnecting ..."))
    }

    @Test fun number_next_to_unit_inside_a_sentence() {
        assertEquals(112.0, mg("Sensor glucose 112 mg/dL · 2 min ago"))
        assertEquals(mmol(6.2), mg("Glicose: 6,2 mmol/L ↗"))
        assertEquals(98.0, mg("Delta +5 mg/dL, now 98 mg/dL"))
    }

    @Test fun sentence_without_unit_needs_exactly_one_valid_number() {
        assertEquals(105.0, mg("Glicose 105 há 5 min"))
        assertNull(mg("Sensor dia 12 de 15"))
        assertNull(mg("Bateria 85%"))
        assertNull(mg("Atualizado 12:45"))
        assertNull(mg("Valores 105 e 110"))
    }

    // ── 19: números que não são a glicemia de agora ──
    @Test fun times_and_sensor_life_are_not_glucose() {
        for (t in listOf("Sensor expira em 72 horas", "Aquecimento: 60 minutos", "Sensor warm-up: 45 min left", "Atualizado há 45 min",
            "El sensor vence en 48 horas", "Faltam 90 dias", "Day 120", "Dia 90 de 180", "Bateria 85 %", "Battery 85", "Bateria do transmissor 60",
            "Calibração pedida: 105", "60 min", "Sem sinal há 40 minutos", "Expires in 72 h"))
            assertNull(t, mg(t))
    }

    @Test fun alarm_limits_are_not_glucose() {
        for (t in listOf("Glicose abaixo de 70 mg/dL", "Glucose below 70 mg/dL", "Glucosa por debajo de 70 mg/dL", "Acima de 180 mg/dL",
            "Glucose above 250", "Glicose < 70 mg/dL", "Alerta: maior que 10,0 mmol/L", "Limite: 70 mg/dL", "Alvo 110 mg/dL",
            "Faixa 70 a 180 mg/dL", "Target 70-180 mg/dL", "Entre 70 e 180 mg/dL", "Glicose abaixo de 3,9 mmol/L"))
            assertNull(t, mg(t))
    }

    @Test fun forecasts_are_not_glucose() {
        for (t in listOf("55 mg/dL em 20 minutos", "Urgent low soon: 55 mg/dL in 20 min", "55 mg/dL en 20 minutos", "Em 20 minutos: 55 mg/dL",
            "Previsão de 55 mg/dL", "Predicted 55 mg/dL", "Within 15 minutes 70 mg/dL"))
            assertNull(t, mg(t))
    }

    @Test fun the_measured_value_survives_next_to_the_others() {
        assertEquals(65.0, mg("Glicose baixa: 65 mg/dL (limite 70 mg/dL)"))
        assertEquals(65.0, mg("65 mg/dL, abaixo de 70 mg/dL"))
        assertEquals(65.0, mg("Glucose 65 mg/dL is below 70 mg/dL"))
        assertEquals("alerta de verdade não some", 65.0, mg("Abaixo do limite: 65 mg/dL"))
        assertEquals(62.0, mg("Alerta de queda: 62 mg/dL"))
        assertEquals(98.0, mg("98 mg/dL - há 5 min"))
        assertEquals(98.0, mg("Delta 5 mg/dL, now 98 mg/dL"))
        assertEquals(112.0, mg("112 mg/dL · sensor expira em 3 dias"))
        assertEquals("a variação ao lado não vira faixa", mmol(5.7), mg("Glicose 5,7 -0,3"))
        assertEquals(105.0, mg("Glicose 105 há 5 min · bat. 80%"))
    }

    @Test fun a_clock_a_dose_or_a_deadline_beside_the_value_does_not_erase_it() {
        for ((t, v) in listOf("65 mg/dL - 03:12" to 65.0, "14:35 - 112 mg/dL" to 112.0, "03:12 – 65 mg/dL" to 65.0, "25/12 - 65 mg/dL" to 65.0,
            "112 mg/dL - 1,2 U" to 112.0, "112 mg/dL - 30 g" to 112.0, "112 mg/dL - 98" to 112.0, "62 mg/dL. Próxima leitura em 5 min" to 62.0,
            "Próxima leitura em 5 min: 62 mg/dL" to 62.0, "Sensor expira em 12 horas, 112 mg/dL" to 112.0, "Sensor expires in 3 days · 58 mg/dL" to 58.0,
            "112 · sensor expira em 3 dias" to 112.0, "112 mg/dL (+3 in 5 min)" to 112.0, "+3 mg/dL in 5 min, 112 mg/dL" to 112.0,
            "No alvo 112 mg/dL" to 112.0, "In target 112 mg/dL" to 112.0, "Dentro do alvo 112 mg/dL" to 112.0,
            "Glicose caiu: 62 mg/dL" to 62.0, "Glucose dropped: 62 mg/dL" to 62.0, "Glicose caiu 10 mg/dL, agora 62 mg/dL" to 62.0))
            assertEquals(t, v, mg(t))
        for (t in listOf("6,2 mmol/L – 14:35", "14:35 - 6,2 mmol/L", "6,2 mmol/L - 1,2 U")) assertEquals(t, mmol(6.2), mg(t))
    }

    @Test fun the_value_of_now_survives_next_to_the_forecast() {
        for (t in listOf("65 mg/dL · Previsão: 55 mg/dL", "Previsão: 55 mg/dL · 65 mg/dL", "65 mg/dL, 55 mg/dL em 20 minutos", "65 mg/dL, 55 em 20 min",
            "Em 20 minutos: 55 mg/dL. Agora 65 mg/dL", "Baixa prevista, agora 65 mg/dL", "Low predicted within 20 min - Glucose 65 mg/dL",
            "Previsão de baixa em 20 min · 65 mg/dL", "65 mg/dL (55 mg/dL previsto)"))
            assertEquals(t, 65.0, mg(t))
        for (t in listOf("Previsão de baixa em 20 min: 55 mg/dL", "55 mg/dL previsto", "Chegará a 55 mg/dL em breve", "Próximos 20 min: 55 mg/dL", "Em 20 min, 55 mg/dL"))
            assertNull(t, mg(t))
    }

    @Test fun a_limit_beside_the_value_does_not_make_it_hi_or_lo() {
        val r = NotificationGlucoseParser.parse(listOf("450 mg/dL, acima de 180 mg/dL"))!!
        assertEquals(450.0, r.mgDl, 0.0); assertNull(r.mark)
        val low = NotificationGlucoseParser.parse(listOf("40 mg/dL, abaixo de 70 mg/dL"))!!
        assertEquals(40.0, low.mgDl, 0.0); assertNull(low.mark)
    }

    @Test fun beyond_what_the_sensor_measures_is_still_lo_or_hi() {
        for (t in listOf("Glicose abaixo de 40 mg/dL", "Glucose <40 mg/dL", "Glucose below 2.2 mmol/L"))
            assertEquals(t, SensorRangeMark.LO to 39.0, NotificationGlucoseParser.parse(listOf(t))?.let { it.mark to it.mgDl })
        for (t in listOf("Glicose acima de 400 mg/dL", "Glucose > 400 mg/dL"))
            assertEquals(t, SensorRangeMark.HI to 401.0, NotificationGlucoseParser.parse(listOf(t))?.let { it.mark to it.mgDl })
    }

    // ── IOB/COB: nunca viram glicemia, mas são lidos ──
    @Test fun iob_and_cob_are_not_glucose() {
        assertNull(mg("IOB: 1.5 U"))
        assertNull(mg("IOB 1,2 U · COB 30 g"))
        assertNull(mg("1,234 U"))
        assertNull(mg("45 g"))
        val r = NotificationGlucoseParser.parse(listOf("6,1", "IOB: 1.5 U", "COB 20 g"), GlucoseTextUnit.MMOL)!!
        assertEquals(mmol(6.1), r.mgDl, 0.0)
        assertEquals(1.5, r.iobUnits!!, 1e-9)
        assertEquals(20.0, r.cobGrams!!, 1e-9)
    }

    @Test fun value_with_unit_survives_iob_in_the_same_text() {
        assertEquals(mmol(5.7), mg("5,7 mmol/L · IOB 1,2 U"))
    }

    // ── Unidade pelo nome do pacote: só para recusar o que não combina ──
    @Test fun package_unit_hint_rejects_mismatches() {
        // App em mmol/L mostrando inteiro solto: é minuto/dia, não glicemia.
        assertNull(mg("5", hint = GlucoseTextUnit.MMOL))
        assertNull(mg("120", hint = GlucoseTextUnit.MMOL))
        // Com a unidade escrita, vale.
        assertEquals(120.0, mg("120 mg/dL", hint = GlucoseTextUnit.MMOL))
        // App em mg/dL mostrando decimal: não é glicemia.
        assertNull(mg("5,5", hint = GlucoseTextUnit.MGDL))
        assertEquals(112.0, mg("112", hint = GlucoseTextUnit.MGDL))
    }

    @Test fun double_arrows() {
        assertEquals("↑↑", NotificationGlucoseParser.parse(listOf("250 ⇈"))!!.trend)
        assertEquals("↓↓", NotificationGlucoseParser.parse(listOf("60 ↓↓"))!!.trend)
        assertEquals("↘", NotificationGlucoseParser.parse(listOf("100", "➘"))!!.trend)
        assertNull(NotificationGlucoseParser.parse(listOf("100"))!!.trend)
    }

    @Test fun chinese_prefix_from_xdrip_is_removed() {
        assertEquals(mmol(6.5), mg("当前血糖:6.5"))
    }
}
