package com.gluview.app.data.datastore

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.IOException

/** O arquivo de ajustes estragou: RESTORED = voltou a cópia; LOST = não havia cópia, tudo no padrão de fábrica. */
enum class SettingsRecovery { RESTORED, LOST }

/**
 * Cópia dos ajustes num segundo arquivo. O principal pode estragar (memória do celular com defeito, desligamento no meio de
 * uma gravação); sem ela o app voltava em silêncio aos limites de fábrica, sem sensor, e não gravava mais nada.
 */
class SettingsCopy(private val copy: DataStore<Preferences>) {
    /** O que põe no lugar do arquivo estragado, com a marca que faz o app avisar a pessoa. */
    fun restore(): Preferences {
        val saved = runCatching { runBlocking { copy.data.first() } }.getOrNull() ?: emptyPreferences()
        val found = saved.asMap().isNotEmpty()
        Log.e("PREFS", "Arquivo de ajustes estragado; cópia encontrada: $found")
        return saved.toMutablePreferences().apply {
            this[RECOVERY] = (if (found) SettingsRecovery.RESTORED else SettingsRecovery.LOST).name
        }
    }

    /**
     * Mantém a cópia em dia, no máximo uma vez por minuto. Os números que mudam a cada leitura (cursores, horas) não pedem
     * cópia nova: vão junto na próxima.
     */
    suspend fun follow(main: DataStore<Preferences>, everyMs: Long = 60_000L) {
        // Um arquivo cortado para zero bytes não é visto como estragado: abre vazio, com a cópia ainda cheia.
        if (main.data.first().asMap().isEmpty() && copy.data.first().asMap().isNotEmpty()) {
            main.edit { if (it.asMap().isEmpty()) it += restore() }
        }
        main.data.catch { if (it !is IOException) throw it }
            .distinctUntilChangedBy { p -> p.asMap().filterValues { it !is Long } }
            .conflate()
            .collect { now ->
                if (now.asMap().isEmpty()) return@collect
                runCatching {
                    copy.updateData { now.toMutablePreferences().apply { remove(RECOVERY) } }
                }.onFailure { if (it !is IOException) throw it }
                delay(everyMs)
            }
    }

    companion object {
        /** Ver [SettingsRecovery]; some quando a pessoa confirma que conferiu. Fica fora da cópia. */
        internal val RECOVERY = stringPreferencesKey("settings_recovery")
    }
}
