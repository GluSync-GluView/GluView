package com.gluview.wear.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WearOwnerTest {
    private val ana = WearOwner.tag("ana@exemplo.com")

    @Test fun mesmaConta_mesmaMarca_semDiferencaDeMaiusculaOuEspaco() =
        assertEquals(ana, WearOwner.tag(" Ana@Exemplo.com "))

    @Test fun outraConta_ouOutraPessoaAcompanhada_outraMarca() {
        val marcas = listOf(ana, WearOwner.tag("bia@exemplo.com"), WearOwner.tag("ana@exemplo.com", "p1"),
            WearOwner.tag("ana@exemplo.com", "p2"), WearOwner.tag(WearOwner.LOCAL), WearOwner.tag(""))
        assertEquals(marcas.size, marcas.toSet().size)
    }

    @Test fun semConta_ninguem_mesmoComPessoaAcompanhadaGuardada() {
        assertEquals(WearOwner.NOBODY, WearOwner.tag("  "))
        assertEquals(WearOwner.NOBODY, WearOwner.tag("", "p1"))
    }

    @Test fun aMarcaNaoMostraOEmailNemOPaciente() {
        val t = WearOwner.tag("ana@exemplo.com", "paciente-1")
        assertFalse(t.contains("ana") || t.contains("paciente"))
        assertTrue(t.matches(Regex("[0-9a-f]{24}")))
    }

    @Test fun recusaSoQuandoAsDuasMarcasExistemEDiferem() {
        assertTrue(WearOwner.accepts(null, ana))
        assertTrue(WearOwner.accepts(ana, null))
        assertTrue(WearOwner.accepts(ana, ana))
        assertFalse(WearOwner.accepts(ana, WearOwner.NOBODY))
        assertFalse(WearOwner.accepts(WearOwner.NOBODY, ana))
    }

    @Test fun marcaEstragada_valeComoAusente() {
        assertNull(WearOwner.parse(""))
        assertNull(WearOwner.parse(7))
        assertNull(WearOwner.parse("x".repeat(200)))
        assertEquals(ana, WearOwner.parse(ana))
    }

    @Test fun leituraTokenEDia_levamAMarca_eSemElaContinuamValendo() {
        val s = WatchFaceSnapshot(sgvMgdl = 112, deltaMgdl = null, direction = "Flat", measuredAtMs = 1_794_150_000_000L,
            zone = SnapshotZone.NORMAL, urgentLowMgdl = 54, lowMgdl = 70, highMgdl = 180, urgentHighMgdl = 250,
            unit = SnapshotUnit.MG_DL, use24h = true, source = SnapshotSource.PHONE, owner = ana, subject = "Bia")
        assertEquals(s, WatchFaceSnapshot.fromMap(s.toMap()))
        val semMarca = s.copy(owner = null, subject = null)
        assertEquals(semMarca, WatchFaceSnapshot.fromMap(semMarca.toMap()))
        assertNull("nome só com espaços não é nome", WatchFaceSnapshot.fromMap(s.toMap() + ("subject" to "  "))!!.subject)

        val t = WearToken("glsk_x", "https://exemplo.com", 1_794_150_000_000L, ana)
        assertEquals(t, WearToken.decode(WearToken.encode(t)))
        assertEquals(t.copy(owner = null), WearToken.decode(WearToken.encode(t.copy(owner = null))))

        val d = WearDayInfo(45.0, 6.5, 18.0, "Basal", 5000L, emptyList(), emptyList(), emptyList(), 9L, ana)
        assertEquals(d, WearDayInfo.fromMap(d.toMap()))
        assertEquals(d.copy(owner = null), WearDayInfo.fromMap(d.copy(owner = null).toMap()))
    }
}
