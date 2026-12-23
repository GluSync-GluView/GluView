package com.gluview.app.data.followsource

import android.content.Context
import com.gluview.app.data.datastore.SecurePrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Endereço e senha da fonte direta, cifrados neste celular e fora do backup de ajustes. */
@Singleton
class FollowSourceStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val prefs by lazy { SecurePrefs.open(context, "gluview_follow_source") }
    private val _settings by lazy { MutableStateFlow(runCatching { FollowSettings.decode(prefs.getString(KEY, null)) }.getOrNull()) }
    val settings: StateFlow<FollowSettings?> get() = _settings.asStateFlow()

    fun save(value: FollowSettings) {
        prefs.edit().putString(KEY, value.encode()).apply()
        _settings.value = value
    }

    fun clear() {
        prefs.edit().clear().apply()
        _settings.value = null
    }

    private companion object { const val KEY = "source" }
}
