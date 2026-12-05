package com.gluview.app.util

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Auditoria 28 (AUD-043): o log só fica no armazenamento externo onde ele é privado (Android 11+). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DiagnosticDirsTest {

    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test @Config(sdk = [28]) fun android9GuardaNaMemoriaInterna() {
        val dir = DiagnosticDirs.dir(context, DiagnosticDirs.LOGS)
        assertTrue(dir.path, dir.path.startsWith(context.filesDir.path))
        assertTrue(dir.isDirectory)
    }

    @Test @Config(sdk = [35]) fun androidNovoGuardaNaPastaExternaDoApp() {
        assertEquals(context.getExternalFilesDir(DiagnosticDirs.LOGS), DiagnosticDirs.dir(context, DiagnosticDirs.LOGS))
    }

    @Test @Config(sdk = [28]) fun android9ApagaOQueFicouNoExterno() {
        val root = context.getExternalFilesDir(null)!!
        val log = File(root, "logs/app_usage-2026-12-01.jsonl").apply { parentFile!!.mkdirs(); writeText("{}") }
        val oracle = File(root, "sibionics_oracle/oracle_so-2026-12-01.jsonl").apply { parentFile!!.mkdirs(); writeText("{}") }
        val screen = File(root, "debug_screen.png").apply { writeText("x") }
        DiagnosticDirs.purgeLegacyExternal(context)
        assertFalse(log.exists())
        assertFalse(oracle.exists())
        assertFalse(screen.exists())
    }

    @Test @Config(sdk = [35]) fun androidNovoNaoApagaNada() {
        val root = context.getExternalFilesDir(null)!!
        val log = File(root, "logs/app_usage-2026-12-01.jsonl").apply { parentFile!!.mkdirs(); writeText("{}") }
        DiagnosticDirs.purgeLegacyExternal(context)
        assertTrue(log.exists())
    }
}
