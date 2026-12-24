package com.gluview.app.wear

import com.gluview.wear.contract.WearOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WearSourceTest {
    private fun source(email: String = "ana@exemplo.com", signedIn: Boolean = true, localOnly: Boolean = false,
                       followerOnly: Boolean = false, followedId: String? = null) =
        WearSource.of(email, signedIn, localOnly, followerOnly, followedId)

    @Test fun contaPropria_buscaNaNuvem() {
        val s = source()
        assertEquals(WearOwner.tag("ana@exemplo.com"), s.owner)
        assertNull(s.followedId)
        assertTrue(s.cloud)
    }

    @Test fun saiuDaConta_ninguem_mesmoComOEmailAindaGuardado() {
        val s = source(signedIn = false)
        assertEquals(WearOwner.NOBODY, s.owner)
        assertFalse(s.cloud)
    }

    @Test fun seguidor_marcaPorPessoa_eSemNuvem() {
        val a = source(followerOnly = true, followedId = "p1")
        val b = source(followerOnly = true, followedId = "p2")
        assertNotEquals(a.owner, b.owner)
        assertEquals("p1", a.followedId)
        // A credencial do relógio busca a glicemia da própria conta, não a da pessoa acompanhada.
        assertFalse(a.cloud)
        assertFalse(source(followerOnly = true, followedId = null).cloud)
    }

    @Test fun quemTemSensorEtambemAcompanhaAlguem_mostraAPropria() {
        val s = source(followerOnly = false, followedId = "p1")
        assertEquals(source().owner, s.owner)
        assertNull(s.followedId)
        assertTrue(s.cloud)
    }

    @Test fun soLocal_temMarcaPropria_eSemNuvem() {
        val s = source(signedIn = false, localOnly = true)
        assertEquals(WearOwner.tag(WearOwner.LOCAL), s.owner)
        assertNotEquals(WearOwner.NOBODY, s.owner)
        assertFalse(s.cloud)
    }
}
