package com.gluview.app.util

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ExportFilesTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val now = 1_800_000_000_000L

    private fun file(name: String, ageMs: Long) = File(ExportFiles.dir(context, now), name).also { it.writeText("x"); it.setLastModified(now - ageMs) }
    private fun names() = File(context.cacheDir, "exports").list()!!.sorted()

    @Test fun `copias velhas saem, a que esta sendo compartilhada fica`() {
        file("backup.json", 25 * 3_600_000L); file("agp.pdf", 60_000L)
        assertTrue(ExportFiles.dir(context, now).isDirectory)
        assertEquals(listOf("agp.pdf"), names())
        // Só a pasta de cópias: o resto do cache não é dela.
        val other = File(context.cacheDir, "update").also { it.mkdirs() }
        ExportFiles.clear(context)
        assertTrue(names().isEmpty()); assertTrue(other.exists())
        ExportFiles.prune(context, now)
    }
}
