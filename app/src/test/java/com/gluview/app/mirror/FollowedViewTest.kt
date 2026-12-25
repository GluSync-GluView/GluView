package com.gluview.app.mirror

import com.gluview.mirror.LinkStatus
import com.gluview.mirror.MirrorThresholds
import org.junit.Assert.assertEquals
import org.junit.Test

/** Quando a cabeceira diz "sem conexão" com quem é acompanhado pelo espelho. */
class FollowedViewTest {
    private val start = 1_800_000_000_000L
    private val min = 60_000L

    private fun down(link: LinkStatus, aliveMin: Int, nowMin: Int, openedMin: Int = 0, startedMin: Int = 0): Boolean =
        FollowedView("aa11", "Ana", null, link, start + aliveMin * min, null, null, MirrorThresholds(), startedMs = start + startedMin * min)
            .isDown(start + nowMin * min, start + openedMin * min, 2 * min)

    @Test fun `religou depois de muito tempo - tem dois minutos para conectar`() {
        assertEquals(listOf(false, false, true, true), (0..3).map { down(LinkStatus.DOWN, aliveMin = -60, nowMin = it) })
        assertEquals("hora guardada no futuro", false, down(LinkStatus.DOWN, aliveMin = 0, nowMin = 1))
    }

    @Test fun `queda de verdade avisa na hora`() {
        assertEquals("conectou depois de ligar e caiu", true, down(LinkStatus.DOWN, aliveMin = 1, nowMin = 11, openedMin = 11))
        assertEquals("tentando há horas, cabeceira aberta agora", true, down(LinkStatus.DOWN, aliveMin = -60, nowMin = 180, openedMin = 180))
        assertEquals("a hora do celular voltou", true, down(LinkStatus.DOWN, aliveMin = -60, nowMin = -30, openedMin = -31))
    }

    @Test fun `conectado nunca avisa, e quem nunca conectou conta da abertura da tela`() {
        assertEquals(false, down(LinkStatus.OK, aliveMin = 9, nowMin = 10))
        assertEquals(listOf(false, true), listOf(11, 12).map { down(LinkStatus.NEVER, aliveMin = 0, nowMin = it, openedMin = 10) })
    }
}
