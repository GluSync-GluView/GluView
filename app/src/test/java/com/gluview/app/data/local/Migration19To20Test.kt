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

/** Um banco da versão 19 abre na 20: as leituras de antes valem como normais, menos as dos primeiros minutos do Sibionics. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Migration19To20Test {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val name = "migration-19-20.db"

    @After fun tearDown() { context.deleteDatabase(name) }

    private fun createV19() {
        val schema = JSONObject(File("schemas/com.gluview.app.data.local.AppDatabase/19.json").readText())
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
        fun reading(ms: Long, mgdl: Double, age: Int?, confirmed: Int?) = db.execSQL("INSERT INTO glucose_readings (dateMs, sgvMgDl, direction, " +
            "arrow, status, delta, isStale, minutesAgo, fetchedAt, ownerEmail, sensorAgeMin, confirmed) " +
            "VALUES ($ms, $mgdl, 'Flat', '→', 'normal', 2, 0, 0, 1000, '', $age, $confirmed)")
        reading(1000, 123.0, null, null)       // nuvem
        reading(2000, 36.0, 5, 1)              // Sibionics no minuto 5
        reading(3000, 101.0, 15, 0)            // Sibionics estabilizado
        reading(4000, 90.0, 5, null)           // outro sensor no minuto 5
        db.version = 19
        db.close()
    }

    @Test fun `19 para 20 preserva as leituras e marca as de antes de estabilizar`() = runBlocking {
        createV19()
        val room = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*DatabaseModule.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        val rows = room.glucoseDao().getFrom("", 0L).sortedBy { it.dateMs }
        assertEquals(listOf(123.0, 36.0, 101.0, 90.0), rows.map { it.sgvMgDl })
        assertEquals("só a do minuto 5 do Sibionics", listOf(0, 1, 0, 0), rows.map { it.quality })
        assertEquals(listOf<Long?>(null, null, null, null), rows.map { it.sensorSession })
        room.close()
    }
}
