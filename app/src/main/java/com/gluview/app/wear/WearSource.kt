package com.gluview.app.wear

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.wear.contract.WearOwner
import kotlinx.coroutines.flow.first

/**
 * De quem é a glicemia que o relógio Wear OS mostra agora.
 *
 * @property owner marca enviada junto de cada dado ([WearOwner]).
 * @property followedId a pessoa acompanhada, no modo seguidor; null = a própria pessoa.
 * @property cloud o relógio pode buscar na nuvem com o celular longe.
 */
data class WearSource(val owner: String, val followedId: String?, val cloud: Boolean) {
    companion object {
        fun of(email: String, signedIn: Boolean, localOnly: Boolean, followerOnly: Boolean, followedId: String?): WearSource {
            val followed = followedId?.takeIf { followerOnly && it.isNotBlank() }
            val account = when {
                localOnly -> WearOwner.LOCAL
                signedIn -> email.ifBlank { WearOwner.LOCAL }
                else -> ""
            }
            return WearSource(WearOwner.tag(account, followed), followed, cloud = signedIn && !localOnly && !followerOnly)
        }
    }
}

suspend fun AppPreferences.wearSource(): WearSource = WearSource.of(
    email = userEmail.first(), signedIn = accessToken.first().isNotBlank(), localOnly = localOnlyMode.first(),
    followerOnly = isFollowerOnly.first(), followedId = activeFollowedPatient.first()?.id,
)
