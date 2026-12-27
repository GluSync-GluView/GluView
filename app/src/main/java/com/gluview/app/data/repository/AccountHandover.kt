package com.gluview.app.data.repository

import com.gluview.app.data.aaps.clientcontrol.AapsPairingStore
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.datastore.OwnerItem
import com.gluview.app.data.datastore.OwnerMove
import com.gluview.app.mirror.MirrorAside
import com.gluview.app.mirror.MirrorSettings
import com.gluview.app.mirror.MirrorStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Entrada de uma conta neste celular. Se a anterior era de outra pessoa, o que ela deixou ligado para de enviar antes
 * de a conta nova valer, e a tela pergunta o que manter ([settle]). Quando ela volta, tudo volta com ela.
 */
@Singleton
class AccountHandover @Inject constructor(
    private val preferences: AppPreferences,
    private val mirror: MirrorStore,
    private val aapsPairing: AapsPairingStore
) {
    /** Guarda a conta e o acesso dela. true = era outra pessoa. Não pode parar no meio: o acesso ficaria com o e-mail errado. */
    suspend fun enter(email: String, accessToken: String, refreshToken: String, expiresAtMs: Long): Boolean =
        withContext(NonCancellable + Dispatchers.IO) {
            val before = preferences.userEmail.first()
            val changed = before.isNotEmpty() && !before.equals(email, ignoreCase = true)
            if (changed) {
                // O acesso da anterior sai primeiro: por um instante ele valeria com o e-mail de agora.
                preferences.clearSession()
                val m = mirror.load()
                if (m.shareEnabled || m.httpEnabled) mirror.update { it.copy(shareEnabled = false, httpEnabled = false) }
                preferences.updateAapsOutbox { it.copy(pending = emptyList()) }
                preferences.changeAccount(email, mirrorShare = m.shareEnabled, mirrorWeb = m.httpEnabled)?.let { move ->
                    mirror.update { it.swapped(move) }
                    aapsPairing.move(move)
                }
            } else preferences.saveUserEmail(email)
            preferences.saveTokens(accessToken, refreshToken, expiresAtMs)
            changed
        }

    /** Resposta da pessoa: religa [keep]; do resto, apaga daqui os dados de acesso. */
    suspend fun settle(keep: Set<OwnerItem>) = withContext(NonCancellable + Dispatchers.IO) {
        if (preferences.previousOwner.first() == null) return@withContext
        val move = preferences.settlePreviousOwner(keep)
        mirror.update { it.settled(move) }
        aapsPairing.move(move)
    }

    private fun MirrorSettings.swapped(move: OwnerMove): MirrorSettings {
        val (use, waiting) = move.of(OwnerItem.MIRROR, MirrorAside(shared, httpSecret, patientName), aside)
        return copy(shared = use?.shared.orEmpty(), httpSecret = use?.httpSecret.orEmpty(), patientName = use?.patientName.orEmpty(), aside = waiting,
            shareEnabled = OwnerItem.MIRROR in move.back && move.mirrorShare, httpEnabled = OwnerItem.MIRROR in move.back && move.mirrorWeb)
    }

    /** Quem entrou pode já ter ligado o espelho e chamado gente: as duas listas ficam. */
    private fun MirrorSettings.settled(move: OwnerMove): MirrorSettings {
        val old = aside?.takeIf { OwnerItem.MIRROR in move.back } ?: return copy(aside = null)
        return copy(shareEnabled = shareEnabled || move.mirrorShare, httpEnabled = httpEnabled || move.mirrorWeb, aside = null,
            shared = (shared + old.shared).distinctBy { it.pairIdHex }, httpSecret = httpSecret.ifEmpty { old.httpSecret },
            patientName = patientName.ifEmpty { old.patientName })
    }
}
