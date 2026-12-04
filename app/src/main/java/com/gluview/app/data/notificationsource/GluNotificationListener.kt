package com.gluview.app.data.notificationsource

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import android.widget.TextView
import com.gluview.app.BuildConfig
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Plano 27, A3 — leitor de notificações do Android. Recebe as notificações de todos os apps, mas só
 * olha as dos apps de [NotificationAppCatalog]; o resto nem é aberto. Quem decide se a leitura vale
 * é [NotificationAppSource].
 *
 * Só funciona com o "Acesso a notificações" liberado pela pessoa (ver [NotificationAccess]). Se o
 * sistema desligar o leitor, ele pede para ser religado ([requestRebind]) e o status avisa a Home.
 */
@AndroidEntryPoint
class GluNotificationListener : NotificationListenerService() {

    @Inject lateinit var source: NotificationAppSource
    @Inject lateinit var status: AppBridgeStatusHolder

    override fun onListenerConnected() {
        super.onListenerConnected()
        status.setListenerConnected(true)
        // A leitura que já está na tela quando o acesso é liberado (ou o leitor religa) entra na hora;
        // a porteira descarta o que for repetido.
        runCatching { activeNotifications?.forEach { handle(it) } }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        status.setListenerConnected(false)
        runCatching { requestRebind(ComponentName(this, GluNotificationListener::class.java)) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        runCatching { handle(sbn) }
    }

    private fun handle(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (!NotificationAppCatalog.isKnown(pkg, BuildConfig.NOTIFICATION_SHELL_TEST)) return
        val n = sbn.notification ?: return
        status.onKnownPackageSeen(pkg)
        source.onNotification(
            NotificationAppSource.Event(
                pkg = pkg,
                texts = NotificationTexts.extract(this, n),
                whenMs = n.`when`,
                postTimeMs = sbn.postTime,
                ongoing = sbn.isOngoing
            )
        )
    }
}

/**
 * Textos de uma notificação na ordem do [NotificationGlucoseParser]: TextViews visíveis do
 * `contentView` (Strimma/xDrip+) → título → texto → texto grande → ticker (Eversense) → TextViews do
 * `bigContentView` (GDH). Roda na thread principal (inflar o RemoteViews do outro app).
 */
object NotificationTexts {

    fun extract(context: Context, n: Notification): List<String?> {
        val out = mutableListOf<String?>()
        @Suppress("DEPRECATION")
        out += remoteTexts(context, n.contentView)
        val extras = n.extras
        out += extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        out += extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        out += extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        out += n.tickerText?.toString()
        @Suppress("DEPRECATION")
        out += remoteTexts(context, n.bigContentView)
        return out
    }

    private fun remoteTexts(context: Context, rv: RemoteViews?): List<String> {
        rv ?: return emptyList()
        return runCatching {
            val root = rv.apply(context, null)
            val texts = mutableListOf<String>()
            collect(root, texts)
            texts
        }.getOrDefault(emptyList())
    }

    private fun collect(view: View, out: MutableList<String>) {
        if (view.visibility != View.VISIBLE) return
        when (view) {
            is TextView -> view.text?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
            is ViewGroup -> for (i in 0 until view.childCount) collect(view.getChildAt(i), out)
        }
    }
}
