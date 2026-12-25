package com.gluview.app.data.sibionics

import com.gluview.app.data.sibionics.EcoBoxCode.Model
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Etiquetas publicadas pelos projetos de referência; nenhuma é de um usuário do GluView. */
class EcoBoxCodeTest {
    private val gs = "\u001D"
    private fun label(product: String, serial: String, lot: String = "LT46260201C") = "${gs}01${product}112602081727080710$lot${gs}21$serial"

    @Test fun `cada etiqueta vai para o modelo certo`() {
        assertEquals(EcoBoxCode.OtherModel(Model.GS1), EcoBoxCode.parse(label("06972831641803", "241247YEZ1450HAJ02")))
        assertEquals(EcoBoxCode.OtherModel(Model.GS1), EcoBoxCode.parse(label("06972831640165", "231108GEPD802JPP76")))
        assertEquals(EcoBoxCode.OtherModel(Model.SIBIONICS_2), EcoBoxCode.parse(label("06972831641476", "EU2VCZUQPSHD5Q")))
        assertEquals(EcoBoxCode.OtherModel(Model.SIBIONICS_2), EcoBoxCode.parse(label("06972831641476", "P2250316015APD66")))
        assertEquals(EcoBoxCode.Sensor("2FNN4KKV1DG74N", 1.46), EcoBoxCode.parse(label("06972831641414", "2FNN4KKV1DG74N")))
        assertEquals(EcoBoxCode.Transmitter("P22411J6EP"), EcoBoxCode.parse(label("06972831641483", "P22411J6EP")))
    }

    @Test fun `GS1 de mercado desconhecido tambem nao vira Eco`() =
        assertEquals(EcoBoxCode.OtherModel(Model.GS1), EcoBoxCode.parse(label("06972831649999", "2509461A2B3C4DEF12")))

    @Test fun `etiqueta antiga do Eco e aceita sem sensibilidade`() =
        assertEquals(EcoBoxCode.Sensor("231001ABCDAA01", null), EcoBoxCode.parse(label("06972831640226", "P2231001ABCDAA01")))

    @Test fun `aceita os formatos que os leitores devolvem`() {
        val sensor = EcoBoxCode.Sensor("2FNN4KKV1DG74N", 1.46)
        val full = label("06972831641414", "2FNN4KKV1DG74N")
        listOf(full, "]d2" + full.drop(1), full.replace(gs, "^]"), full.replace(gs, ""), full.lowercase(),
            "(01)06972831641414(10)LT46260201C(21)2FNN4KKV1DG74N", "2FNN4KKV1DG74N", " 2fnn 4kkv 1dg7 4n\n"
        ).forEach { assertEquals(it, sensor, EcoBoxCode.parse(it)) }
        listOf("P42607MZR1", "p42607mzr1", "P22411J6EP", "P225086TTW").forEach {
            assertEquals(EcoBoxCode.Transmitter(it.uppercase()), EcoBoxCode.parse(it))
        }
        assertEquals(EcoBoxCode.Transmitter("P22411J6EP"), EcoBoxCode.parse(label("06972831641483", "P22411J6EP").replace(gs, "")))
    }

    @Test fun `o que nao se confirma e recusado`() = listOf("", "21", "1A2B3C4D", "https://example.com/abc", "2FNN4KKV1DG74M",
        label("06972831641414", "ABC"), label("06972831649999", "ABCDEFGHJKLMNP")).forEach {
        assertEquals(it, EcoBoxCode.Unreadable, EcoBoxCode.parse(it))
    }

    @Test fun `sensibilidade confere com os valores publicados`() {
        mapOf("EU2VCZUQPSHD5Q" to 1.73, "145TUMXYK4S46V" to 1.75, "XPT1EEX2NRU16U" to 1.26, "WD9QAXGA52WS4V" to 1.70, "2FNN4KKV1DG74N" to 1.46)
            .forEach { (code, value) -> assertEquals(code, value, EcoSensorCode.sensitivity(code)!!, 1e-9) }
    }

    @Test fun `uma letra trocada e sempre percebida`() {
        val alphabet = "123456789ACDEFGHJKLMNPQRSTUVWXYZ"
        for (code in listOf("2FNN4KKV1DG74N", "EU2VCZUQPSHD5Q", "145TUMXYK4S46V")) {
            assertNotNull(EcoSensorCode.sensitivity(code))
            for (i in code.indices) for (c in alphabet) if (c != code[i]) {
                val wrong = code.replaceRange(i, i + 1, c.toString())
                assertNull(wrong, EcoSensorCode.sensitivity(wrong))
            }
        }
    }

    @Test fun `so o nome exato do transmissor vale na busca`() {
        assertTrue(EcoBoxCode.isTransmitterName("P42607MZR1"))
        listOf(null, "", "LT2509461A2B3C4D", "P42607MZR", "P42607MZR12", "XP42607MZR1").forEach { assertFalse("$it", EcoBoxCode.isTransmitterName(it)) }
    }
}
