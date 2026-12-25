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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Um banco da versão 18 abre na 19 sem perder nada: os sensores antigos ficam sem dono até a conta de
 * agora assumi-los.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Migration18To19Test {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val name = "migration-18-19.db"

    @After fun tearDown() { context.deleteDatabase(name) }

    private fun createV18() {
        val schema = JSONObject(File("schemas/com.gluview.app.data.local.AppDatabase/18.json").readText())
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
        db.execSQL("INSERT INTO sensor_history (mac, serial, customerId, source, startedAt, endedAt, syncedToCloud, calibrationFactor) " +
            "VALUES ('AA:BB', 'SN-1', NULL, 'SIBIONICS_CHINES', 500, NULL, 1, 1.05)")
        db.version = 18
        db.close()
    }

    @Test fun `18 para 19 preserva tudo e os sensores passam para a conta de agora`() = runBlocking {
        createV18()
        val room = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*DatabaseModule.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        assertEquals(123.0, room.glucoseDao().getFrom("", 0L).single().sgvMgDl, 0.0)
        assertEquals(40.0, room.eventLogDao().getByUuid("u-1")!!.value, 0.0)
        val dao = room.sensorHistoryDao()
        val old = dao.getActive()!!
        assertEquals("AA:BB", old.mac); assertEquals(1.05, old.calibrationFactor!!, 0.0); assertEquals("", old.ownerEmail)
        dao.claimUnownedRows("a@example.invalid")
        assertEquals(listOf(old.copy(ownerEmail = "a@example.invalid")), dao.getAll("a@example.invalid"))
        room.close()
    }
}
