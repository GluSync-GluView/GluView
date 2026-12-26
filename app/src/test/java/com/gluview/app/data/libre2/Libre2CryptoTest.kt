package com.gluview.app.data.libre2

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Conversões de bytes usadas na leitura do Libre 2. */
class Libre2CryptoTest {

    @Test
    fun `hex round-trip`() {
        val bytes = byteArrayOf(0x00, 0x0f, 0x7f, 0xff.toByte(), 0xa1.toByte())
        assertArrayEquals(bytes, hexToBytes(bytes.toHex()))
    }

    @Test
    fun `numero da chave com byte de 0x80 para cima`() {
        assertEquals(0x0185, u16(0x85.toByte(), 0x01))
        assertEquals(0xFF01, u16(0x01, 0xFF.toByte()))
        assertEquals(0x0102, u16(0x02, 0x01))
    }

    @Test
    fun `hexToBytes tolera espacos e prefixo 0x`() {
        assertArrayEquals(byteArrayOf(0x0a, 0xbc.toByte()), hexToBytes("0x0A BC"))
    }
}
