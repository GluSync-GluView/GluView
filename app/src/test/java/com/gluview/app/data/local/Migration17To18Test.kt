package com.gluview.app.data.local

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.di.DatabaseModule
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Um banco da versão 17 (GluView até a 1.8.11) abre na 18 sem perder nada; as leituras antigas não
 * ganham marca de "LO"/"HI" e as novas guardam a delas.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Migration17To18Test {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val name = "migration-17-18.db"

    @After fun tearDown() { context.deleteDatabase(name) }

    private fun createV17() {
        val schema = JSONObject(File("schemas/com.gluview.app.data.local.AppDatabase/17.json").readText())
            .getJSONObject("database")
        val file = context.getDatabasePath(name).also { it.parentFile?.mkdirs() }
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        val entities = schema.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i)
            val table = e.getString("tableName")
            db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
            e.optJSONArray("indices")?.let { idx ->
                for (j in 0 until idx.length()) db.execSQL(idx.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
            }
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
        db.execSQL("INSERT INTO glucose_readings (dateMs, sgvMgDl, direction, arrow, status, delta, isStale, minutesAgo, fetchedAt, ownerEmail) " +
            "VALUES (1000, 123.0, 'Flat', '→', 'normal', 2, 0, 0, 1000, '')")
        db.execSQL("INSERT INTO event_log (occurredAt, type, notes, value, sgvAtEvent, uuid, subtype, itemName, unit, kcal, proteinG, fatG, " +
            "itemsJson, source, ownerEmail, updatedAt, deleted, remoteId, dirty) " +
            "VALUES (2000, 'meal', '', 40.0, 0, 'u-1', '', '', '', 0, 0, 0, '', 'manual', '', 2000, 0, NULL, 1)")
        db.version = 17
        db.close()
    }

    @Test fun `17 para 18 preserva leituras e diario e guarda a marca de LO`() = runBlocking {
        createV17()
        val room = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*DatabaseModule.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        val old = room.glucoseDao().getFrom("", 0L).single()
        assertEquals(123.0, old.sgvMgDl, 0.0); assertNull(old.rangeMark)
        assertEquals(40.0, room.eventLogDao().getByUuid("u-1")!!.value, 0.0)
        room.glucoseDao().insertIfNotExists(old.copy(dateMs = 2000, sgvMgDl = 39.0, rangeMark = -1))
        assertEquals(listOf(null, -1), room.glucoseDao().getFrom("", 0L).sortedBy { it.dateMs }.map { it.rangeMark })
        room.close()
    }
}
