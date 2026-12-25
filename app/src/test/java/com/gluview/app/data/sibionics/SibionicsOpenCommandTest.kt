package com.gluview.app.data.sibionics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Proteção dos GS1 chinês e brasileiro: o que o GluView manda ao abrir a conexão. Bytes calculados à mão. */
class SibionicsOpenCommandTest {

    private fun ByteArray.hex() = joinToString(" ") { "%02X".format(it) }

    @Test fun `china - AA 55 07, minuto pedido, MAC invertido, oito zeros e soma`() {
        assertEquals("AA 55 07 01 00 F6 E5 D4 C3 B2 A1 00 00 00 00 00 00 00 00 34",
            SibionicsV112Protocol.buildOpenCommand("A1:B2:C3:D4:E5:F6", 1).hex())
        // Minuto 7200 (0x1C20), do byte menor para o maior.
        assertEquals("AA 55 07 20 1C F6 E5 D4 C3 B2 A1 00 00 00 00 00 00 00 00 F9",
            SibionicsV112Protocol.buildOpenCommand("A1:B2:C3:D4:E5:F6", 7200).hex())
    }

    @Test fun `china - MAC invalido vai zerado, sem derrubar a conexao`() {
        assertEquals("AA 55 07 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 F9",
            SibionicsV112Protocol.buildOpenCommand("", 1).hex())
    }

    @Test fun `brasil - so escuta, nao manda comando nenhum`() {
        // Construtor privado e biblioteca só de celular: monta sem o decodificador, que onReady não usa.
        val constructor = SibionicsV110Protocol::class.java.declaredConstructors.first { it.parameterCount == 4 }
        constructor.isAccessible = true
        val protocol = constructor.newInstance(null, null, "", null) as SibionicsV110Protocol
        val sent = mutableListOf<ByteArray>()
        protocol.onReady { sent += it }
        assertTrue(sent.isEmpty())
    }
}
