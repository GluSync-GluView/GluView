package com.gluview.app.util

import com.gluview.app.R
import org.junit.Assert.assertEquals
import org.junit.Test

/** Auditoria 28 (A3): idioma inicial pelo idioma do aparelho e nome de cada idioma no seletor. */
class AppLanguageTest {

    @Test fun languagesWithTranslationKeepTheirOwn() {
        assertEquals("pt", appLanguageFor("pt"))
        assertEquals("en", appLanguageFor("en"))
        assertEquals("es", appLanguageFor("es"))
    }

    @Test fun otherLanguagesStartInEnglish() {
        assertEquals("en", appLanguageFor("fr"))
        assertEquals("en", appLanguageFor("de"))
        assertEquals("en", appLanguageFor("it"))
    }

    @Test fun unknownLanguageKeepsTheDefault() {
        assertEquals("pt", appLanguageFor(null))
        assertEquals("pt", appLanguageFor(""))
    }

    @Test fun everyLanguageOfTheSelectorHasItsOwnName() {
        assertEquals(listOf("pt", "en", "es"), APP_LANGUAGES)
        val names = APP_LANGUAGES.map { languageNameRes(it) }
        assertEquals(listOf(R.string.settings_language_portuguese, R.string.settings_language_english,
            R.string.settings_language_spanish), names)
    }
}
