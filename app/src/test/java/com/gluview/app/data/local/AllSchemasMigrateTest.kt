package com.gluview.app.data.local

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.di.DatabaseModule
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Auditoria 28: todo esquema guardado em `app/schemas` (13 em diante) abre na versão atual pelas migrações,
 * e o Room confere o resultado contra as entidades. Inclui o esquema mais novo: se uma entidade mudar sem
 * subir a versão do banco, o Room acusa (o "hash" do esquema não bate) e este teste falha. Migração nova
 * entra aqui sozinha, só por guardar o esquema.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AllSchemasMigrateTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val name = "all-schemas-test.db"

    private val schemaDir = listOf(
        File("schemas/com.gluview.app.data.local.AppDatabase"),
        File("app/schemas/com.gluview.app.data.local.AppDatabase")
    ).first { it.isDirectory }

    @After fun tearDown() { context.deleteDatabase(name) }

    private fun create(version: Int) {
        val schema = JSONObject(File(schemaDir, "$version.json").readText()).getJSONObject("database")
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
        schema.optJSONArray("views")?.let { views ->
            for (i in 0 until views.length()) {
                val v = views.getJSONObject(i)
                db.execSQL(v.getString("createSql").replace("\${VIEW_NAME}", v.getString("viewName")))
            }
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
        db.version = version
        db.close()
    }

    @Test fun `todo esquema guardado abre na versao atual`() {
        val versions = schemaDir.listFiles()!!.mapNotNull { it.nameWithoutExtension.toIntOrNull() }.sorted()
        assertTrue("esperava os esquemas 13 em diante, achei $versions", versions.size >= 5 && versions.first() == 13)
        assertEquals("falta esquema guardado no meio", (versions.first()..versions.last()).toList(), versions)
        for (v in versions) {
            context.deleteDatabase(name)
            create(v)
            val room = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(*DatabaseModule.ALL_MIGRATIONS)
                .allowMainThreadQueries()
                .build()
            try {
                // Abrir roda as migrações e a validação do Room (lança se o esquema final não bater).
                assertEquals("versão final partindo da $v", versions.last(), room.openHelper.writableDatabase.version)
            } finally {
                room.close()
            }
        }
    }
}
