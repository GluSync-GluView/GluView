package com.gluview.app.bedside

import com.gluview.app.domain.model.GlucoseZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plano 27, Bloco D — noite, qual alarme toca, silêncio e brilho do modo cabeceira. */
class BedsideRulesTest {

    private val t0 = 1_800_000_000_000L
    private val min = 60_000L
    private val all = setOf(GlucoseZone.URGENT_LOW, GlucoseZone.LOW, GlucoseZone.QUICK_DROP, GlucoseZone.HIGH, GlucoseZone.URGENT_HIGH)
    private val cfg = BedsideConfig()

    private fun input(
        zone: GlucoseZone? = GlucoseZone.NORMAL,
        ageMin: Long? = 2,
        link: LinkHealth = LinkHealth.OK,
        charging: Boolean? = true,
        battery: Int? = 80,
        night: Boolean = true,
        allowed: Set<GlucoseZone> = all,
        openedMinAgo: Long = 60,
        fastDrop: Boolean = false
    ) = BedsideInput(
        nowMs = t0, readingAtMs = ageMin?.let { t0 - it * min } ?: 0L, zone = zone, zonesAllowed = allowed,
        link = link, openedAtMs = t0 - openedMinAgo * min, charging = charging, batteryPct = battery, night = night,
        fastDrop = fastDrop
    )

    // ── Noite ──
    @Test fun night_crosses_midnight() {
        assertTrue(BedsideRules.isNight(23 * 60, 23 * 60, 6 * 60 + 30))
        assertTrue(BedsideRules.isNight(2 * 60, 23 * 60, 6 * 60 + 30))
        assertFalse(BedsideRules.isNight(6 * 60 + 30, 23 * 60, 6 * 60 + 30))
        assertFalse(BedsideRules.isNight(15 * 60, 23 * 60, 6 * 60 + 30))
    }

    @Test fun night_inside_the_same_day_and_empty_window() {
        // Quem dorme depois da meia-noite: 01:00 → 09:00.
        assertTrue(BedsideRules.isNight(3 * 60, 60, 9 * 60))
        assertFalse(BedsideRules.isNight(23 * 60, 60, 9 * 60))
        assertFalse(BedsideRules.isNight(3 * 60, 600, 600))
    }

    @Test fun night_window_from_profile_or_own_times() {
        assertEquals(23 * 60 to 390, BedsideRules.nightWindow(cfg, 23 * 60, 390))
        val own = cfg.copy(nightFromProfile = false, nightStartMin = 22 * 60, nightEndMin = 7 * 60)
        assertEquals(22 * 60 to 7 * 60, BedsideRules.nightWindow(own, 23 * 60, 390))
    }

    // ── Qual alarme ──
    @Test fun normal_reading_plugged_in_is_quiet() {
        assertNull(BedsideRules.evaluate(input(), cfg))
    }

    @Test fun glucose_zone_only_if_some_alert_is_on_for_it() {
        assertEquals(BedsideAlarm.LOW, BedsideRules.evaluate(input(zone = GlucoseZone.LOW), cfg))
        // Quem desligou todos os alertas de "alta" não é acordado por alta.
        assertNull(BedsideRules.evaluate(input(zone = GlucoseZone.HIGH, allowed = all - GlucoseZone.HIGH), cfg))
        assertNull(BedsideRules.evaluate(input(zone = GlucoseZone.LOW), cfg.copy(alarmGlucose = false)))
    }

    @Test fun old_low_reading_is_no_data_not_low() {
        // Hipo de 25 min atrás não é a glicemia de agora: o alarme é "sem leitura".
        assertEquals(BedsideAlarm.NO_DATA, BedsideRules.evaluate(input(zone = GlucoseZone.LOW, ageMin = 25), cfg))
        assertEquals(BedsideAlarm.LOW, BedsideRules.evaluate(input(zone = GlucoseZone.LOW, ageMin = 19), cfg))
    }

    @Test fun no_reading_at_all_counts_from_when_the_screen_opened() {
        assertNull(BedsideRules.evaluate(input(zone = null, ageMin = null, openedMinAgo = 5), cfg))
        assertEquals(BedsideAlarm.NO_DATA, BedsideRules.evaluate(input(zone = null, ageMin = null, openedMinAgo = 21), cfg))
        assertNull(BedsideRules.evaluate(input(zone = null, ageMin = null, openedMinAgo = 21), cfg.copy(alarmNoData = false)))
    }

    @Test fun priority_low_beats_link_beats_no_data_beats_high_beats_power() {
        assertEquals(BedsideAlarm.URGENT_LOW, BedsideRules.evaluate(
            input(zone = GlucoseZone.URGENT_LOW, link = LinkHealth.DOWN, charging = false, battery = 5), cfg))
        assertEquals(BedsideAlarm.NO_LINK, BedsideRules.evaluate(
            input(zone = GlucoseZone.HIGH, ageMin = 30, link = LinkHealth.DOWN, charging = false), cfg))
        assertEquals(BedsideAlarm.NO_DATA, BedsideRules.evaluate(input(ageMin = 30, charging = false), cfg))
        assertEquals(BedsideAlarm.HIGH, BedsideRules.evaluate(input(zone = GlucoseZone.HIGH, charging = false), cfg))
        assertEquals(BedsideAlarm.QUICK_DROP, BedsideRules.evaluate(input(zone = GlucoseZone.QUICK_DROP, link = LinkHealth.DOWN), cfg))
    }

    @Test fun low_falling_fast_rings_as_low_and_respects_what_is_off() {
        assertEquals(BedsideAlarm.URGENT_LOW, BedsideRules.evaluate(input(zone = GlucoseZone.URGENT_LOW, fastDrop = true), cfg))
        // Baixa desligada e queda rápida ligada: toca pela que está ligada.
        assertEquals(BedsideAlarm.QUICK_DROP,
            BedsideRules.evaluate(input(zone = GlucoseZone.LOW, fastDrop = true, allowed = all - GlucoseZone.LOW), cfg))
        assertNull(BedsideRules.evaluate(input(zone = GlucoseZone.LOW, allowed = all - GlucoseZone.LOW), cfg))
        assertNull(BedsideRules.evaluate(input(zone = GlucoseZone.LOW, fastDrop = true, allowed = emptySet()), cfg))
    }

    @Test fun charger_only_at_night_battery_always() {
        assertEquals(BedsideAlarm.CHARGER_OFF, BedsideRules.evaluate(input(charging = false, night = true), cfg))
        assertNull(BedsideRules.evaluate(input(charging = false, night = false), cfg))
        assertEquals(BedsideAlarm.BATTERY_LOW, BedsideRules.evaluate(input(charging = false, battery = 15, night = false), cfg))
        assertNull(BedsideRules.evaluate(input(charging = true, battery = 5), cfg))
        // Sem saber da bateria (aparelho não informa), não inventa alarme.
        assertNull(BedsideRules.evaluate(input(charging = null, battery = null), cfg))
        assertNull(BedsideRules.evaluate(input(charging = false, night = true), cfg.copy(alarmPower = false)))
    }

    @Test fun link_down_only_when_enabled_and_never_for_local_sensor() {
        assertEquals(BedsideAlarm.NO_LINK, BedsideRules.evaluate(input(link = LinkHealth.DOWN), cfg))
        assertNull(BedsideRules.evaluate(input(link = LinkHealth.DOWN), cfg.copy(alarmNoLink = false)))
        assertNull(BedsideRules.evaluate(input(link = LinkHealth.NA), cfg))
    }

    // ── Tocar ou não ──
    @Test fun silence_and_tap_acknowledge() {
        assertTrue(BedsideRules.shouldRing(BedsideAlarm.LOW, t0, 0L, null))
        assertFalse(BedsideRules.shouldRing(null, t0, 0L, null))
        assertFalse(BedsideRules.shouldRing(BedsideAlarm.LOW, t0, t0 + 15 * min, null))
        assertTrue(BedsideRules.shouldRing(BedsideAlarm.LOW, t0 + 16 * min, t0 + 15 * min, null))
        val ack = BedsideRules.Ack(BedsideAlarm.NO_DATA, t0 + 5 * min)
        assertFalse(BedsideRules.shouldRing(BedsideAlarm.NO_DATA, t0, 0L, ack))
        // Outro alarme (mais grave) toca mesmo com o anterior reconhecido.
        assertTrue(BedsideRules.shouldRing(BedsideAlarm.URGENT_LOW, t0, 0L, ack))
        // Passou o tempo do toque: volta a tocar.
        assertTrue(BedsideRules.shouldRing(BedsideAlarm.NO_DATA, t0 + 5 * min, 0L, ack))
    }

    @Test fun brightness_follows_alarm_then_night() {
        assertEquals(1f, BedsideRules.brightness(night = true, ringing = true))
        assertEquals(BedsideRules.MIN_BRIGHTNESS, BedsideRules.brightness(night = true, ringing = false))
        assertNull(BedsideRules.brightness(night = false, ringing = false))
    }

    @Test fun auto_open_needs_option_permission_and_night() {
        val on = cfg.copy(autoOpenOnCharge = true)
        assertTrue(BedsideRules.shouldAutoOpen(on, 23 * 60, 390, 23 * 60 + 30, canDrawOverlays = true))
        assertFalse(BedsideRules.shouldAutoOpen(cfg, 23 * 60, 390, 23 * 60 + 30, canDrawOverlays = true))
        assertFalse(BedsideRules.shouldAutoOpen(on, 23 * 60, 390, 23 * 60 + 30, canDrawOverlays = false))
        assertFalse(BedsideRules.shouldAutoOpen(on, 23 * 60, 390, 14 * 60, canDrawOverlays = true))
    }

    // ── Voltar depois de reiniciar ──
    private val back = BedsideConfig(returnAfterRestart = true)
    private fun reopen(cfg: BedsideConfig = back, wasOpen: Boolean = true, seenAgoMs: Long = 10 * min,
                       draw: Boolean = true, plugged: Boolean = true) =
        BedsideRules.shouldReopen(cfg, wasOpen, t0 - seenAgoMs, t0, draw, plugged)

    @Test fun reopens_only_when_it_was_open_and_the_person_asked() {
        assertEquals(BedsideRules.Reopen.OPEN, reopen())
        assertEquals("vem desligado", BedsideRules.Reopen.NO, reopen(cfg = BedsideConfig()))
        assertEquals("a pessoa saiu", BedsideRules.Reopen.NO, reopen(wasOpen = false))
        assertEquals("já é outra noite", BedsideRules.Reopen.NO, reopen(seenAgoMs = BedsideRules.REOPEN_MAX_AGE_MS + 1))
    }

    @Test fun without_permission_or_charger_it_warns_instead_of_opening() {
        assertEquals(BedsideRules.Reopen.NOTIFY, reopen(draw = false))
        assertEquals(BedsideRules.Reopen.NOTIFY, reopen(plugged = false))
        assertEquals(BedsideRules.Reopen.NO, reopen(cfg = BedsideConfig(), draw = false, plugged = false))
    }

    @Test fun waits_longer_between_tries() {
        val d = BedsideRules.REOPEN_DELAYS_SEC
        assertEquals(3, d.size)
        assertEquals(d.sorted().distinct(), d)
    }

    // ── Ajustes ──
    @Test fun config_round_trip_and_defaults() {
        val c = BedsideConfig(nightFromProfile = false, nightStartMin = 1320, nightEndMin = 420, redAtNight = true,
            alarmVolume = 0.5f, alarmGlucose = false, alarmNoData = true, noDataMin = 30, alarmNoLink = false,
            alarmPower = false, autoOpenOnCharge = true, returnAfterRestart = true, source = "a1b2c3d4")
        assertEquals(c, BedsideConfig.decode(c.encode()))
        assertEquals(BedsideConfig(), BedsideConfig.decode(null))
        assertEquals(BedsideConfig(), BedsideConfig.decode("lixo;x=1;=;"))
        // "Abrir sozinho" vem desligado (decisão D3 do plano).
        assertFalse(BedsideConfig().autoOpenOnCharge)
        assertFalse(BedsideConfig().returnAfterRestart)
    }

    @Test fun config_clamps_invalid_values() {
        val c = BedsideConfig.decode("alarmVolume=0;noDataMin=500;nightStartMin=9999;source=../../etc")
        assertEquals(BedsideConfig.MIN_VOLUME, c.alarmVolume)
        assertEquals(BedsideConfig.MAX_NO_DATA, c.noDataMin)
        assertEquals(BedsideConfig().nightStartMin, c.nightStartMin)
        assertEquals(BedsideConfig.SOURCE_AUTO, c.source)
    }
}
