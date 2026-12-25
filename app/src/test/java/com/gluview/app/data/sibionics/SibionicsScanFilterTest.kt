package com.gluview.app.data.sibionics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Proteção dos GS1 chinês e brasileiro: a busca deles só vê nomes "LT…". O Eco entra por outro caminho. */
class SibionicsScanFilterTest {

    @Test fun `aceita a familia LT em maiusculas ou minusculas`() {
        for (name in listOf("LT2588UUU1", "lt2588uuu1", "LT")) assertTrue(name, SibionicsBleManager.acceptsScanName(name))
    }

    @Test fun `recusa o resto, inclusive o nome do transmissor do Eco`() {
        for (name in listOf(null, "", " LT2588UUU1", "P42607MZR1", "AC-12345", "Fone LT"))
            assertFalse(name.toString(), SibionicsBleManager.acceptsScanName(name))
    }
}
