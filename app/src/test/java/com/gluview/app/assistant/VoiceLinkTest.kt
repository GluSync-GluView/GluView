package com.gluview.app.assistant

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Um link numa página não faz o celular falar a glicemia; o atalho e o assistente fazem. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VoiceLinkTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    private fun opens(uri: String, fromBrowser: Boolean): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_DEFAULT).setPackage(context.packageName)
        // O navegador sempre acrescenta esta categoria.
        if (fromBrowser) intent.addCategory(Intent.CATEGORY_BROWSABLE)
        return context.packageManager.queryIntentActivities(intent, 0).isNotEmpty()
    }

    @Test fun `glicemia falada nao abre pelo navegador`() {
        assertEquals(false, opens("gluview://assistente/glicose", fromBrowser = true))
        assertEquals(true, opens("gluview://assistente/glicose", fromBrowser = false))
        // Os links que só abrem uma tela continuam valendo.
        assertEquals(true, opens("gluview://diary", fromBrowser = true))
    }
}
