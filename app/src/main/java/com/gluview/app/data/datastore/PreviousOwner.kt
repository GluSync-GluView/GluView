package com.gluview.app.data.datastore

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/** O que uma pessoa deixa ligado no celular e que, com outra na conta, mandaria dados ou faria contas em nome dela. */
enum class OwnerItem { DEXCOM_SHARE, NIGHTSCOUT, IFTTT, BROADCAST, AAPS, HEALTH_CONNECT, MIRROR, CALCULATOR, PROFILE }

/**
 * Troca de conta no mesmo celular. O que era da pessoa anterior ([OwnerItem]) sai do lugar na mesma gravação que
 * troca o e-mail e espera aqui, com o nome começando por [ASIDE], até a tela perguntar o que manter ([settle]).
 * Alarmes e limites não entram: são deste celular.
 */
internal object PreviousOwner {
    private const val ASIDE = "prev_owner_"
    val EMAIL = stringPreferencesKey(ASIDE + "email")
    /** O espelho mora em outro arquivo: aqui fica só o que estava ligado. */
    val MIRROR_SHARE = booleanPreferencesKey(ASIDE + "mirror_share")
    val MIRROR_WEB = booleanPreferencesKey(ASIDE + "mirror_web")

    /** [asks]: se um destes tem valor, há o que perguntar. [along]: só acompanha. */
    private class Keys(val asks: List<Preferences.Key<*>>, val along: List<Preferences.Key<*>> = emptyList()) {
        val all get() = asks + along
    }

    private val KEYS: Map<OwnerItem, Keys> = with(AppPreferences) {
        mapOf(
            OwnerItem.DEXCOM_SHARE to Keys(listOf(KEY_DEXCOM_UP_ENABLED)),
            OwnerItem.NIGHTSCOUT to Keys(listOf(KEY_OWN_NS_ENABLED)),
            OwnerItem.IFTTT to Keys(listOf(KEY_IFTTT_ENABLED)),
            OwnerItem.BROADCAST to Keys(listOf(KEY_LOCAL_BROADCAST_ENABLED)),
            OwnerItem.AAPS to Keys(listOf(KEY_AAPS_INTEGRATION)),
            OwnerItem.HEALTH_CONNECT to Keys(listOf(KEY_HC_WRITE_GLUCOSE, KEY_HC_READ_GLUCOSE, KEY_HC_READ_EXERCISE,
                KEY_HC_READ_SLEEP, KEY_HC_READ_CYCLE, KEY_HC_WRITE_NUTRITION, KEY_HC_READ_NUTRITION, KEY_HC_READ_ACTIVITY)),
            OwnerItem.CALCULATOR to Keys(listOf(KEY_DOSE_FEATURES, KEY_THERAPY_PROFILE), listOf(KEY_DOSE_INTRO_ACCEPTED_AT)),
            OwnerItem.PROFILE to Keys(
                listOf(KEY_PROFILE_DISPLAY_NAME, KEY_PROFILE_DIABETES_TYPE, KEY_PROFILE_DIAGNOSIS_YEAR, KEY_REPORT_PATIENT_NAME),
                listOf(KEY_TARGET_LOW, KEY_TARGET_HIGH, KEY_PROFILE_WAKE_MIN, KEY_PROFILE_BREAKFAST_MIN, KEY_PROFILE_LUNCH_MIN,
                    KEY_PROFILE_DINNER_MIN, KEY_PROFILE_BED_MIN, KEY_PROFILE_POST_MEAL_HOURS, KEY_PROFILE_OPENED, KEY_PROFILE_WIZARD_DONE))
        )
    }

    private fun Any?.means() = this != null && this != false && this != ""

    private fun MutablePreferences.put(name: String, value: Any) {
        when (value) {
            is Boolean -> this[booleanPreferencesKey(name)] = value
            is Int -> this[intPreferencesKey(name)] = value
            is Long -> this[longPreferencesKey(name)] = value
            is Float -> this[floatPreferencesKey(name)] = value
            is String -> this[stringPreferencesKey(name)] = value
        }
    }

    /** Desliga e guarda à parte. O que já esperava resposta de uma troca anterior fica como está. */
    fun putAside(p: MutablePreferences, email: String, mirrorShare: Boolean, mirrorWeb: Boolean) {
        val before = p.asMap()
        val waiting = pending(p)
        for ((item, keys) in KEYS) {
            val keep = item !in waiting && keys.asks.any { before[it].means() }
            for (key in keys.all) {
                val value = before[key] ?: continue
                if (keep && value.means()) p.put(ASIDE + key.name, value)
                p.remove(key)
            }
        }
        if (mirrorShare) p[MIRROR_SHARE] = true
        if (mirrorWeb) p[MIRROR_WEB] = true
        if (waiting.isEmpty() && pending(p).isNotEmpty()) p[EMAIL] = email
    }

    /** O que ainda espera a resposta da pessoa. */
    fun pending(p: Preferences): Set<OwnerItem> {
        val names = p.asMap().keys.mapTo(HashSet()) { it.name }
        return buildSet {
            for ((item, keys) in KEYS) if (keys.asks.any { ASIDE + it.name in names }) add(item)
            if (MIRROR_SHARE.name in names || MIRROR_WEB.name in names) add(OwnerItem.MIRROR)
        }
    }

    /** Devolve ao lugar os itens de [keep] e esquece os outros. */
    fun settle(p: MutablePreferences, keep: Set<OwnerItem>) {
        for ((item, keys) in KEYS) for (key in keys.all) {
            val aside = p.asMap().entries.firstOrNull { it.key.name == ASIDE + key.name } ?: continue
            if (item in keep) p.put(key.name, aside.value)
            p.remove(aside.key)
        }
        p.remove(MIRROR_SHARE); p.remove(MIRROR_WEB); p.remove(EMAIL)
    }
}
