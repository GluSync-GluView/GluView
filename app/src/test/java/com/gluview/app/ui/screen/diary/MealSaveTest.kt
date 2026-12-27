package com.gluview.app.ui.screen.diary

import android.app.Application
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import com.gluview.app.data.diary.DiaryRepository
import com.gluview.app.data.diary.DiarySyncScheduler
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.diary.FoodRepository
import com.gluview.app.data.diary.MealItem
import com.gluview.app.data.health.HealthConnectGateway
import com.gluview.app.data.health.HealthConnectScheduler
import com.gluview.app.data.health.HealthConnectSync
import com.gluview.app.data.local.dao.DiaryCatalogDao
import com.gluview.app.data.local.dao.EventLogDao
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.local.entity.MealFavoriteEntity
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import com.gluview.app.wear.WearDaySync
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Salvar refeição: toque duplo não vira duas, e carboidrato que não é número não vira zero. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MealSaveTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var diary: DiaryRepository
    private lateinit var foods: FoodRepository
    private var diskFull = false
    private var favoriteFails = false

    @Before fun setUp() {
        store = ReadingStore(tmp.root)
        val real = store.db.eventLogDao()
        val dao = object : EventLogDao by real {
            override suspend fun insert(event: EventLogEntity) = if (diskFull) throw SQLiteFullException("disco cheio") else real.insert(event)
        }
        diary = DiaryRepository(dao, store.db.diaryCatalogDao(), store.db.fingerstickLogDao(), store.repo, store.prefs,
            DiarySyncScheduler(store.context), HealthConnectScheduler(store.context),
            HealthConnectSync(store.context, HealthConnectGateway(store.context), store.prefs, store.repo, store.db.eventLogDao(),
                store.db.healthRecordDao(), store.logger), WearDaySync(store.context), { error("AndroidAPS não entra aqui") })
        val catalog = store.db.diaryCatalogDao()
        val foodDao = object : DiaryCatalogDao by catalog {
            override suspend fun upsertFavorite(favorite: MealFavoriteEntity) = if (favoriteFails) throw SQLiteFullException("disco cheio") else catalog.upsertFavorite(favorite)
        }
        foods = FoodRepository(store.context, foodDao, store.prefs, WearDaySync(store.context))
    }
    @After fun tearDown() = store.close()

    private fun meals() = runBlocking { store.db.eventLogDao().getAll("") }
    private fun until(what: String, condition: () -> Boolean) = waitUntil(what) { shadowOf(Looper.getMainLooper()).idle(); condition() }

    @Test fun `toque duplo em Salvar grava uma refeicao so`() {
        val vm = MealEditorViewModel(SavedStateHandle(), diary, foods, store.logger)
        vm.setExtraCarbs("45")
        vm.save(""); vm.save("")
        assertFalse("o botão desliga na hora", vm.draft.value.canSave)
        until("salvar") { vm.saved.value }
        assertEquals(listOf(45.0), meals().map { it.value })
    }

    @Test fun `se a gravacao falhar, o botao volta, a tela avisa e tentar de novo grava uma so`() {
        val vm = MealEditorViewModel(SavedStateHandle(), diary, foods, store.logger)
        vm.setExtraCarbs("45"); diskFull = true; vm.save("")
        until("a falha") { vm.draft.value.saveFailed }
        assertTrue(vm.draft.value.canSave); assertEquals("45", vm.draft.value.extraCarbsText)
        assertFalse("a tela não fecha", vm.saved.value); assertEquals(0, meals().size)
        diskFull = false; vm.save("")
        assertFalse(vm.draft.value.saveFailed)
        until("salvar") { vm.saved.value }
        assertEquals(listOf(45.0), meals().map { it.value })
    }

    @Test fun `se so o favorito falhar, a refeicao conta como salva e a tela fecha`() {
        val vm = MealEditorViewModel(SavedStateHandle(), diary, foods, store.logger)
        vm.setExtraCarbs("45"); favoriteFails = true; vm.save("Almoço")
        until("salvar") { vm.saved.value }
        assertFalse(vm.draft.value.saveFailed); assertEquals(listOf(45.0), meals().map { it.value })
    }

    @Test fun `no registro rapido tambem`() {
        val vm = QuickAddViewModel(diary, foods, store.prefs)
        var closed = 0
        repeat(2) { vm.save(EventLogEntity(type = DiaryType.MEAL.key, value = 30.0)) { closed++ } }
        until("salvar") { closed > 0 }; repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertEquals(1, closed); assertEquals(1, meals().size)
        vm.save(EventLogEntity(type = DiaryType.MEAL.key, value = 10.0)) { closed++ }
        until("o seguinte salva normal") { closed == 2 }; assertEquals(2, meals().size)
    }

    @Test fun `carboidrato avulso que nao e numero nao salva`() {
        val food = MealItem("base:arroz", "Arroz", 100.0, 28.0)
        for (wrong in listOf("1,5,0", "1.000", "700", "5,")) {
            assertFalse(wrong, MealDraft(extraCarbsText = wrong).canSave)
            assertFalse("$wrong com alimento: some do total sem avisar", MealDraft(items = listOf(food), extraCarbsText = wrong).canSave)
        }
        assertTrue(MealDraft(items = listOf(food)).canSave); assertTrue(MealDraft(extraCarbsText = "12,5").canSave)
        assertFalse(MealDraft().canSave); assertFalse(MealDraft(extraCarbsText = "0").canSave)
    }
}
