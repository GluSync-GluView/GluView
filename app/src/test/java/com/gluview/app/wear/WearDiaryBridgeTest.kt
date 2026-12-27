package com.gluview.app.wear

import com.gluview.app.util.GlucoseUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** O que o celular escreve no resumo do dia do relógio. */
class WearDiaryBridgeTest {
    private val before = Locale.getDefault()
    @Before fun setUp() = Locale.setDefault(Locale.forLanguageTag("pt-BR"))
    @After fun tearDown() = Locale.setDefault(before)

    @Test fun avisoDoDia_naUnidadeEscolhida_eComLoHi() {
        assertEquals("62", WearDiaryBridge.glucoseText(62.0, null, GlucoseUnit.MG_DL))
        assertEquals("3,4", WearDiaryBridge.glucoseText(62.0, null, GlucoseUnit.MMOL_L))
        assertEquals("LO", WearDiaryBridge.glucoseText(39.0, "LO", GlucoseUnit.MMOL_L))
        assertEquals("texto de outro aviso não é o valor", "250", WearDiaryBridge.glucoseText(250.0, "Confira o sensor", GlucoseUnit.MG_DL))
    }

    @Test fun carboidratoDaFavorita_naoEhArredondado() {
        assertEquals("12.5", WearDiaryBridge.carbsText(12.5))
        assertEquals("40", WearDiaryBridge.carbsText(40.0))
        assertEquals("7.3", WearDiaryBridge.carbsText(7.25))
    }
}
