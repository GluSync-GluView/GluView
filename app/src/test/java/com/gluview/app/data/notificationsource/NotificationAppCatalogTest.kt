package com.gluview.app.data.notificationsource

import com.gluview.app.data.notificationsource.NotificationAppCatalog.Origin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Plano 27, A1 (D1) — a lista fixa: união xDrip+ ∪ GDH ∪ Strimma, sem nada inventado. */
class NotificationAppCatalogTest {

    @Test fun known_apps_from_each_project() {
        // xDrip+ (inclui a versão brasileira do AiDEX)
        assertTrue(NotificationAppCatalog.isKnown("com.microtech.aidexx.smart.mmoll"))
        assertTrue(NotificationAppCatalog.isKnown("com.sisensing.eco"))
        // Strimma
        assertTrue(NotificationAppCatalog.isKnown("com.freestylelibre3.app"))
        assertTrue(NotificationAppCatalog.isKnown("com.outshineiot.diabox"))
        // GDH (por prefixo): LibreLink brasileiro, CareSens Air, Medtrum, Signos
        assertTrue(NotificationAppCatalog.isKnown("com.freestylelibre.app.br"))
        assertTrue(NotificationAppCatalog.isKnown("com.isens.csair"))
        assertTrue(NotificationAppCatalog.isKnown("com.medtrum.easysense"))
        assertTrue(NotificationAppCatalog.isKnown("com.signos.core"))
        assertEquals(setOf(Origin.XDRIP, Origin.STRIMMA, Origin.GDH), NotificationAppCatalog.originsOf("com.dexcom.g7"))
    }

    @Test fun unknown_and_excluded_apps_are_ignored() {
        assertFalse(NotificationAppCatalog.isKnown("com.whatsapp"))
        assertFalse(NotificationAppCatalog.isKnown("com.example.cgm"))
        // Seguidor (glicemia de outra pessoa) e AAPS (o GluView já manda para ele): fora.
        assertFalse(NotificationAppCatalog.isKnown("org.nativescript.librelinkup"))
        assertFalse(NotificationAppCatalog.isKnown("info.nightscout.androidaps"))
        // Sem conferência no aparelho, nada de pacote brasileiro inventado.
        assertFalse(NotificationAppCatalog.isKnown("com.roche.smartguide"))
    }

    @Test fun shell_only_in_debug() {
        assertFalse(NotificationAppCatalog.isKnown(NotificationAppCatalog.SHELL_PACKAGE))
        assertTrue(NotificationAppCatalog.isKnown(NotificationAppCatalog.SHELL_PACKAGE, allowShell = true))
    }

    @Test fun every_exact_package_has_an_origin_and_no_duplicates() {
        val pkgs = NotificationAppCatalog.exact.map { it.pkg }
        assertEquals(pkgs.size, pkgs.toSet().size)
        NotificationAppCatalog.exact.forEach { assertTrue(it.pkg, it.origins.isNotEmpty()) }
        // Dexcom G6 regionais do xDrip+: 1,4,5,7,8,11 em mmol; os demais em mg/dL.
        assertTrue("com.dexcom.g6.region4.mmol" in pkgs)
        assertTrue("com.dexcom.g6.region9.mgdl" in pkgs)
    }

    @Test fun rules_per_app() {
        assertEquals(0, NotificationAppCatalog.intervalMinutes("com.camdiab.fx_alert.mgdl"))
        assertEquals(1, NotificationAppCatalog.intervalMinutes("com.microtech.aidexx.diaexport.mmoll"))
        assertEquals(3, NotificationAppCatalog.intervalMinutes("com.sinocare.ican.health.ce"))
        assertEquals(5, NotificationAppCatalog.intervalMinutes("com.dexcom.g7"))
        assertEquals(5, NotificationAppCatalog.intervalMinutes("com.freestylelibre3.app"))
        assertEquals(9, NotificationAppCatalog.jamThreshold("com.medtronic.diabetes.guardian"))
        assertEquals(6, NotificationAppCatalog.jamThreshold("com.dexcom.g7"))
        assertTrue(NotificationAppCatalog.allowsNonOngoing("com.senseonics.eversense365.us"))
        assertTrue(NotificationAppCatalog.allowsNonOngoing("com.dexcom.g7"))
        assertFalse(NotificationAppCatalog.allowsNonOngoing("com.camdiab.fx_alert.mmoll"))
        assertEquals(GlucoseTextUnit.MMOL, NotificationAppCatalog.unitHint("com.camdiab.fx_alert.mmoll"))
        assertEquals(GlucoseTextUnit.MGDL, NotificationAppCatalog.unitHint("com.dexcom.g6.region2.mgdl"))
        assertNull(NotificationAppCatalog.unitHint("com.dexcom.g7"))
    }

    /** O `<queries>` do manifesto precisa ter todos os pacotes exatos, senão o assistente não os vê. */
    @Test fun manifest_queries_match_the_catalog() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.exists() }
        val declared = Regex("""<package android:name="([^"]+)"""").findAll(manifest.readText()).map { it.groupValues[1] }.toSet()
        val missing = NotificationAppCatalog.exactPackages.filter { it !in declared }
        assertTrue("faltam no <queries>: $missing", missing.isEmpty())
    }
}
