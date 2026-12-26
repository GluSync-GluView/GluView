package com.gluview.app.notification

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.local.entity.InsulinEntity
import com.gluview.app.data.local.entity.ReminderEntity
import com.gluview.app.testing.FakeAndroidKeyStore
import com.gluview.app.testing.ReadingStore
import com.gluview.app.ui.navigation.Screen
import com.gluview.app.ui.screen.diary.newEntry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tocar no lembrete da rápida abre o registro com a rápida, mesmo com uma basal cadastrada. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class InsulinReminderTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val rapid = InsulinEntity(uuid = "3f2b-rapida", name = "Humalog", kind = "rapid")
    private val basal = InsulinEntity(uuid = "9c1d-basal", name = "Basaglar", kind = "basal")

    private fun reminder(kind: String, linked: String) = ReminderEntity(id = 4, title = "Almoço", kind = kind, timesCsv = "720", linkedUuid = linked, dose = 6.0)

    @Test fun `o toque leva a insulina do lembrete`() {
        assertEquals("gluview://diary?type=insulin&insulin=3f2b-rapida", ReminderNotifier.diaryLink(reminder("insulin", rapid.uuid)).toString())
        assertEquals("gluview://diary?type=insulin&insulin=9c1d-basal", ReminderNotifier.diaryLink(reminder("basal_check", basal.uuid)).toString())
        assertEquals("sem insulina ligada, só o tipo", "gluview://diary?type=insulin", ReminderNotifier.diaryLink(reminder("insulin", "")).toString())
        assertEquals("gluview://diary?type=medication", ReminderNotifier.diaryLink(reminder("medication", "remedio")).toString())
    }

    @Test fun `a rota entrega o tipo e a insulina a tela`() {
        lateinit var nav: NavHostController
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = "home") {
                composable("home") { Text("HOME") }
                composable(Screen.Diary.route, arguments = listOf("type", "insulin").map {
                    navArgument(it) { type = NavType.StringType; nullable = true; defaultValue = null }
                }) { Text("tipo=${it.arguments?.getString("type")} insulina=${it.arguments?.getString("insulin")}") }
            }
        }
        fun go(route: String, expected: String) { compose.runOnUiThread { nav.navigate(route) }; compose.onNodeWithText(expected).assertExists() }
        go(Screen.Diary.createRoute("insulin", rapid.uuid), "tipo=insulin insulina=3f2b-rapida")
        go(Screen.Diary.createRoute("meal"), "tipo=meal insulina=null")
        go(Screen.Diary.createRoute(), "tipo=null insulina=null")
    }

    @Test fun `o registro abre com a insulina do lembrete, e a rapida e a primeira da lista`() = runBlocking {
        FakeAndroidKeyStore.install()
        val store = ReadingStore(tmp.root)
        try {
            val dao = store.db.diaryCatalogDao()
            listOf(InsulinEntity(name = "Mix", kind = "mixed"), basal, rapid).forEach { dao.upsertInsulin(it) }
            assertEquals(listOf("Humalog", "Basaglar", "Mix"), dao.observeInsulins().first().map { it.name })
            assertEquals(listOf("Humalog", "Basaglar", "Mix"), dao.getAllInsulins().map { it.name })
            val entry = newEntry(DiaryType.INSULIN, dao.getInsulin(rapid.uuid))
            assertEquals(listOf("rapid", "Humalog", 0.0), listOf(entry.subtype, entry.itemName, entry.value))
        } finally { store.close() }
    }
}
