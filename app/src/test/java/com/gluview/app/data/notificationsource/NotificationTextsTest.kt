package com.gluview.app.data.notificationsource

import android.app.Application
import android.app.Notification
import android.widget.RemoteViews
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Plano 27, A3 — o caminho Android de verdade: tirar os textos de uma notificação (TextViews do
 * `contentView` → título → texto → texto grande → ticker) e ler a glicemia deles.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NotificationTextsTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Suppress("DEPRECATION")
    private fun camapsLike(value: String, delta: String): Notification {
        // Layout de notificação do próprio GluView (valor + detalhe), como o Strimma faz no teste dele.
        val rv = RemoteViews(context.packageName, com.gluview.app.R.layout.notification_collapsed)
        rv.setTextViewText(com.gluview.app.R.id.tv_notif_sgv, value)
        rv.setTextViewText(com.gluview.app.R.id.tv_notif_detail, delta)
        return Notification.Builder(context, "t")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("CamAPS FX")
            .setContentText("Auto mode")
            .setTicker("ticker")
            .setCustomContentView(rv)
            .build()
            .also { it.contentView = rv }
    }

    @Test fun content_view_texts_come_first_then_title_text_ticker() {
        val texts = NotificationTexts.extract(context, camapsLike("5,7", "+0,4"))
        assertTrue(texts.toString(), texts.size >= 5)
        assertEquals(texts.toString(), listOf("5,7", "+0,4"), texts.take(2))
        assertTrue(texts.containsAll(listOf("CamAPS FX", "Auto mode", "ticker")))
        assertTrue(texts.indexOf("CamAPS FX") > texts.indexOf("+0,4"))
        val r = NotificationGlucoseParser.parse(texts, GlucoseTextUnit.MMOL)!!
        assertEquals(Math.round(5.7 * NotificationGlucoseParser.MGDL_PER_MMOL).toDouble(), r.mgDl, 0.0)
    }

    @Test fun title_only_notification_like_dexcom_g7() {
        val n = Notification.Builder(context, "t")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("112 mg/dL")
            .build()
        val r = NotificationGlucoseParser.parse(NotificationTexts.extract(context, n))!!
        assertEquals(112.0, r.mgDl, 0.0)
    }

    @Test fun ticker_only_like_eversense() {
        val n = Notification.Builder(context, "t")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Eversense")
            .setContentText("Transmissor conectado")
            .setTicker("134")
            .build()
        val r = NotificationGlucoseParser.parse(NotificationTexts.extract(context, n))!!
        assertEquals(134.0, r.mgDl, 0.0)
    }
}
