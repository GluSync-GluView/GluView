package com.gluview.app.data.sibionics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Proteção dos GS1 chinês e brasileiro: congela como a caixa deles é lida. O GS1 Eco tem leitor próprio
 * — se um caso daqui falhar, a mudança quebrou o GS1; não ajuste o teste para passar.
 */
class SibionicsQrParserTest {

    private val gs = "\u001D"

    private fun code(raw: String) = SibionicsQrParser.parse(raw)?.let { it.customerId to it.serial }

    @Test fun `caixa chinesa - codigo de conexao sai das posicoes 7 a 14 do serial`() {
        assertEquals("GEPD802J" to "231108GEPD802JPP76",
            code("${gs}0106972831640165112312091724120810LT41231108C${gs}21231108GEPD802JPP76"))
        assertEquals("YEZ1450H" to "241247YEZ1450HAJ02",
            code("${gs}0106972831641803112412191725121810LT4F241247J${gs}21241247YEZ1450HAJ02"))
    }

    @Test fun `mesmo codigo com o prefixo do leitor ou com parenteses`() {
        assertEquals("GEPD802J" to "231108GEPD802JPP76", code("]d20106972831640165${gs}21231108GEPD802JPP76"))
        assertEquals("1A2B3C4D" to "2509461A2B3C4DEF12", code("(01)06972831640165(21)2509461A2B3C4DEF12"))
    }

    @Test fun `codigo de conexao sozinho, digitado ou lido`() {
        assertEquals("1A2B3C4D" to "", code("1A2B3C4D"))
        assertEquals("1A2B3C4D" to "", code("  1A2B3C4D "))
    }

    @Test fun `sem separador ou vazio nao e reconhecido`() {
        assertNull(code("0106972831640165112312091724120810LT41231108C21231108GEPD802JPP76"))
        assertNull(code("https://example.com/sensor"))
        assertNull(code("   "))
    }

    @Test fun `serial curto vira o proprio codigo`() {
        assertEquals("231108GEPD802", SibionicsQrParser.connectionCodeFrom("231108GEPD802"))
        assertEquals("GEPD802J", SibionicsQrParser.connectionCodeFrom("231108GEPD802J"))
    }
}
