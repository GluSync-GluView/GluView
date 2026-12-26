package com.gluview.app.testing

import com.gluview.app.alert.AlertManager
import com.gluview.app.alert.AlertWakeUp
import com.gluview.app.alert.AlertWearables
import com.gluview.app.alert.SignalLossReader
import com.gluview.app.alert.WakeUpSlot
import com.gluview.app.data.remote.IftttWebhookClient
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.notification.NotificationHelper
import com.gluview.wearables.core.WearableAlertKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow

/** Os alarmes de verdade, sem relógio nem despertador, para telas que só precisam dele no construtor. */
internal fun ReadingStore.silentAlerts(status: SibionicsStatusHolder, scope: CoroutineScope): AlertManager {
    val noAlarm = object : AlertWakeUp {
        override fun at(atMs: Long, slot: WakeUpSlot) = Unit
        override fun cancel(slot: WakeUpSlot) = Unit
    }
    val noWrist = object : AlertWearables {
        override val snoozeRequests = MutableSharedFlow<Int>()
        override fun alert(kind: WearableAlertKind, title: String, body: String, alsoAs: WearableAlertKind?) = Unit
        override fun silenceUntil(untilMs: Long) = Unit
        override fun clearSilence() = Unit
    }
    return AlertManager(NotificationHelper(context), prefs, repo, db.alertLogDao(), IftttWebhookClient(context, prefs), noWrist, logger,
        SignalLossReader(context, prefs, status), noAlarm, context, scope) { System.currentTimeMillis() }
}
