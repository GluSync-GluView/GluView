package com.gluview.app.util

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.StringRes
import com.gluview.app.R
import java.util.Locale

/** Idiomas do app, na ordem do seletor (boas-vindas e Ajustes). O padrão (values/) é o português. */
val APP_LANGUAGES = listOf("pt", "en", "es")

/** Nome de cada idioma escrito nele mesmo: "Português", "English", "Español". */
@StringRes
fun languageNameRes(lang: String): Int = when (lang) {
    "en" -> R.string.settings_language_english
    "es" -> R.string.settings_language_spanish
    else -> R.string.settings_language_portuguese
}

/**
 * Idioma inicial do app para o idioma do aparelho ([systemLanguage], ex.: "es"): português e
 * espanhol têm tradução própria; qualquer outro idioma começa em inglês, que é mais provável de
 * ser entendido do que o português. Sem idioma conhecido, fica o padrão (português).
 */
fun appLanguageFor(systemLanguage: String?): String = when {
    systemLanguage.isNullOrBlank() -> "pt"
    systemLanguage in APP_LANGUAGES -> systemLanguage
    else -> "en"
}

/**
 * Contexto no idioma escolhido em Ajustes ([lang], ex.: "pt", "en", "es"). Para o que sai fora das
 * Activities — notificação, widgets, exportação: no Android < 13 o contexto da aplicação e o do
 * serviço não seguem o AppCompatDelegate, e o texto sairia no idioma do SISTEMA.
 */
fun Context.withAppLanguage(lang: String): Context {
    val config = Configuration(resources.configuration).apply { setLocale(Locale.forLanguageTag(lang)) }
    return createConfigurationContext(config)
}
