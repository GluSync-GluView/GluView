package com.gluview.app.data.local

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.data.local.entity.OwnNsTreatmentEntity
import com.gluview.app.di.DatabaseModule
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Plano 27, E1: um banco da versão 16 (GluView 1.7.x) com leituras e diário abre na 17 sem perder
 * nada; a tabela nova do Nightscout próprio nasce vazia e funciona.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Migration16To17Test {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val name = "migration-16-17.db"

    @After fun tearDown() { context.deleteDatabase(name) }

    private fun createV16() {
        val schema = JSONObject(File("schemas/com.gluview.app.data.local.AppDatabase/16.json").readText())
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
        db.version = 16
        db.close()
    }

    @Test fun `16 para 17 preserva leituras e diario e cria a tabela do Nightscout proprio`() = runBlocking {
        createV16()
        val room = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*DatabaseModule.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        assertEquals(1, room.glucoseDao().getFrom("", 0L).size)
        assertEquals(40.0, room.eventLogDao().getByUuid("u-1")!!.value, 0.0)
        assertEquals(1, room.eventLogDao().getLiveForExport("", 0L).size)
        assertEquals(0, room.ownNsTreatmentDao().getAll().size)
        room.ownNsTreatmentDao().upsert(OwnNsTreatmentEntity("u-1", "ns-1", 2000, 2000))
        room.ownNsTreatmentDao().upsert(OwnNsTreatmentEntity("u-1", null, 3000, 2000))
        assertEquals(listOf(OwnNsTreatmentEntity("u-1", null, 3000, 2000)), room.ownNsTreatmentDao().getAll())
        room.close()
    }
}
