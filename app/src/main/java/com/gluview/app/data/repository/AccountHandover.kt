package com.gluview.app.data.repository

import com.gluview.app.data.aaps.clientcontrol.AapsPairingStore
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.datastore.OwnerItem
import com.gluview.app.mirror.MirrorStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Entrada de uma conta neste celular. Se a anterior era de outra pessoa, o que ela deixou ligado para de enviar antes
 * de a conta nova valer, e a tela pergunta o que manter ([settle]).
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
                preferences.changeAccount(email, mirrorShare = m.shareEnabled, mirrorWeb = m.httpEnabled)
            } else preferences.saveUserEmail(email)
            preferences.saveTokens(accessToken, refreshToken, expiresAtMs)
            changed
        }

    /** Resposta da pessoa: religa [keep]; do resto, apaga daqui os dados de acesso. */
    suspend fun settle(keep: Set<OwnerItem>) = withContext(NonCancellable + Dispatchers.IO) {
        val asked = preferences.previousOwner.first() ?: return@withContext
        if (OwnerItem.MIRROR in asked.items) mirror.update {
            when {
                OwnerItem.MIRROR in keep -> it.copy(shareEnabled = it.shareEnabled || asked.mirrorShare, httpEnabled = it.httpEnabled || asked.mirrorWeb)
                it.shareEnabled || it.httpEnabled -> it // já religado na tela dele
                else -> it.copy(shared = emptyList(), httpSecret = "")
            }
        }
        if (OwnerItem.AAPS in asked.items && OwnerItem.AAPS !in keep && !preferences.aapsIntegration.first()) aapsPairing.clear()
        preferences.settlePreviousOwner(asked.items, keep)
    }
}
