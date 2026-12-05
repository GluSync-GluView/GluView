package com.gluview.app.service

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class ReminderRescheduleActionsTest {

    /** Auditoria 28: o receiver só aceita as ações do manifesto; as duas listas precisam andar juntas. */
    @Test fun acoesDoReceiverSaoAsDoManifesto() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .first { it.exists() }.readText()
        val block = Regex("""android:name="\.service\.ReminderRescheduleReceiver"[\s\S]*?</receiver>""")
            .find(manifest)!!.value
        val declared = Regex("""<action android:name="([^"]+)"""").findAll(block).map { it.groupValues[1] }.toSet()
        assertEquals(declared, ReminderRescheduleReceiver.ACTIONS)
    }
}
