package com.gluview.app.ui.screen.terms

import org.junit.Assert.assertEquals
import org.junit.Test

/** A divisão em seções não pode mudar uma vírgula do texto aceito (senão exigiria novo aceite). */
class TermsSectionsTest {

    private fun check(text: String) {
        val doc = parseTerms(text)
        assertEquals(text.lines().filter { it.isNotBlank() }, doc.allLines())
        assertEquals(10, doc.sections.size)  // versão 3: 10 seções; os subitens 8.x ficam dentro da 8
        assertEquals(1, doc.intro.size)
    }

    @Test fun `pt sem perder linha`() = check(TERMS_TEXT)

    @Test fun `en sem perder linha`() = check(TERMS_TEXT_EN)

    @Test fun `es sem perder linha`() = check(TERMS_TEXT_ES)

    @Test fun `cada idioma com o seu texto`() {
        assertEquals(TERMS_TEXT, termsTextFor("pt"))
        assertEquals(TERMS_TEXT_EN, termsTextFor("en"))
        assertEquals(TERMS_TEXT_ES, termsTextFor("es"))
        assertEquals("es", termsLocaleFor("es"))
        assertEquals("pt-BR", termsLocaleFor("pt"))
        assertEquals("1. NATURALEZA DE LA APLICACIÓN", parseTerms(TERMS_TEXT_ES).sections.first().title)
    }

    @Test fun `titulo e versao saem das duas primeiras linhas`() {
        val doc = parseTerms(TERMS_TEXT)
        assertEquals("Versão $TERMS_VERSION", doc.version)
        assertEquals("1. NATUREZA DO APLICATIVO", doc.sections.first().title)
    }
}
