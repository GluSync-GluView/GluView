package com.gluview.app.service

import android.content.Context
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.AlertLogDao
import com.gluview.app.data.local.entity.AlertLogEntity
import com.gluview.app.data.repository.CaregiverRepository
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.util.AppLogger
import com.gluview.app.util.withAppLanguage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Convites de acompanhamento (F6): olha de tempos em tempos e avisa neste celular. O alerta e a decisão ficam no
 * GluView, não no GluSync, por isso é uma consulta do próprio app, sem depender de push do servidor.
 */
@Singleton
class CaregiverInviteWatch @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val caregivers: CaregiverRepository,
    private val alertLog: AlertLogDao,
    private val notifications: NotificationHelper,
    private val logger: AppLogger
) {
    /** Não termina: roda enquanto a corrotina de quem chamou estiver viva. */
    suspend fun run() {
        while (true) {
            if (preferences.hasAccount.first() && !preferences.localOnlyMode.first()) {
                try { check() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    logger.error("CAREGIVER", "Falha ao checar convites", mapOf("erro" to (e.message ?: "?")))
                }
            }
            delay(TimeUnit.MINUTES.toMillis(5))
        }
    }

    private suspend fun check() {
        val myId = caregivers.me().id
        val links = caregivers.links()
        val notifiedReceived = preferences.notifiedInvitesReceived.first()
        val notifiedAccepted = preferences.notifiedInvitesAccepted.first()
        val res = context.withAppLanguage(preferences.appLanguage.first())

        for (link in links) {
            val iAmFollower = link.iAmFollower(myId)
            val otherName = link.otherPartyName(myId)

            // Convite recebido: alguém me convidou e eu ainda não respondi nem fui avisado.
            if (link.status == "pending" && link.initiatedBy != myId && link.id !in notifiedReceived) {
                // Quem convida para eu SEGUIR é o paciente (quer compartilhar); senão, pede para me seguir.
                val message = res.getString(
                    if (iAmFollower) R.string.notif_caregiver_invite_share
                    else R.string.notif_caregiver_invite_follow,
                    otherName
                )
                val title = res.getString(R.string.notif_caregiver_invite_title)
                alertLog.insert(AlertLogEntity(kind = "caregiver_invite", title = title, message = message))
                notifications.showCaregiverNotification(title, message, NotificationHelper.NOTIF_ID_CAREGIVER_INVITE)
                preferences.markInviteReceivedNotified(link.id)
                logger.usage("CAREGIVER", "Convite recebido notificado", mapOf("linkId" to link.id))
            }

            // Convite aceito: SÓ quando aceito (não em recusa/revogação) — e só quem convidou é avisado.
            if (link.status == "accepted" && link.initiatedBy == myId && link.id !in notifiedAccepted) {
                val message = res.getString(R.string.notif_caregiver_accepted_text, otherName)
                val title = res.getString(R.string.notif_caregiver_accepted_title)
                alertLog.insert(AlertLogEntity(kind = "caregiver_accepted", title = title, message = message))
                notifications.showCaregiverNotification(title, message, NotificationHelper.NOTIF_ID_CAREGIVER_ACCEPTED)
                preferences.markInviteAcceptedNotified(link.id)
                logger.usage("CAREGIVER", "Convite aceito notificado", mapOf("linkId" to link.id))
            }
        }
    }
}
