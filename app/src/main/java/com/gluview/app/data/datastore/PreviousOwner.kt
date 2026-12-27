package com.gluview.app.data.datastore

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey

/** O que uma pessoa deixa ligado no celular e que, com outra na conta, mandaria dados ou faria contas em nome dela. */
enum class OwnerItem { DEXCOM_SHARE, NIGHTSCOUT, IFTTT, BROADCAST, AAPS, HEALTH_CONNECT, MIRROR, CALCULATOR, PROFILE }

/**
 * O que muda de lugar numa troca de conta ou na resposta da pessoa. Cada arquivo que guarda um pedaço (ajustes, cofre,
 * espelho, pareamento do AndroidAPS) segue o mesmo plano: [put] vai do uso para a gaveta, [back] volta dela.
 */
class OwnerMove(val put: Set<OwnerItem>, val back: Set<OwnerItem>, private val emptied: Boolean, val mirrorShare: Boolean, val mirrorWeb: Boolean) {
    /** O que fica em uso e o que fica na gaveta; null = nada. Gaveta vazia não apaga o que está em uso. */
    fun <T : Any> of(item: OwnerItem, inUse: T?, aside: T?): Pair<T?, T?> =
        (if (item in back) aside ?: inUse else if (item in put) null else inUse) to
            (if (item in put) inUse else if (emptied) null else aside)
}

/**
 * Troca de conta no mesmo celular. O que era da pessoa anterior ([OwnerItem]) sai do lugar na mesma gravação que
 * troca o e-mail e espera aqui, com o nome começando por [ASIDE], até a tela perguntar o que manter ([settle]) ou até
 * ela mesma voltar. Há uma gaveta só: a de quem saiu por último com algo ligado. Endereço e conta de cada serviço vão
 * junto: se ficassem, religar o da primeira pessoa mandaria a glicemia dela para o serviço da segunda.
 * Alarmes e limites não entram: são deste celular.
 */
internal object PreviousOwner {
    private const val ASIDE = "prev_owner_"
    val EMAIL = stringPreferencesKey(ASIDE + "email")
    /** O espelho mora em outro arquivo: aqui fica só o que estava ligado. */
    val MIRROR_SHARE = booleanPreferencesKey(ASIDE + "mirror_share")
    val MIRROR_WEB = booleanPreferencesKey(ASIDE + "mirror_web")

    /** [asks]: se um destes tem valor, há o que perguntar. [along]: só acompanha. [access]: a que serviço, e com que conta. */
    private class Keys(val asks: List<Preferences.Key<*>>, val along: List<Preferences.Key<*>> = emptyList(),
                       val access: List<Preferences.Key<*>> = emptyList()) {
        val all get() = asks + along + access
    }
    /** Um serviço, um endereço: não há como manter o da pessoa anterior com o da nova já ligado. */
    private val ONE_ADDRESS = setOf(OwnerItem.DEXCOM_SHARE, OwnerItem.NIGHTSCOUT, OwnerItem.IFTTT, OwnerItem.BROADCAST, OwnerItem.AAPS)

    private val KEYS: Map<OwnerItem, Keys> = with(AppPreferences) {
        mapOf(
            OwnerItem.DEXCOM_SHARE to Keys(listOf(KEY_DEXCOM_UP_ENABLED), access = listOf(KEY_DEXCOM_UP_USER, KEY_DEXCOM_UP_SERIAL, KEY_DEXCOM_UP_US)),
            OwnerItem.NIGHTSCOUT to Keys(listOf(KEY_OWN_NS_ENABLED),
                access = listOf(KEY_OWN_NS_URL, KEY_OWN_NS_AUTH, KEY_OWN_NS_SEND_GLUCOSE, KEY_OWN_NS_SEND_DIARY)),
            OwnerItem.IFTTT to Keys(listOf(KEY_IFTTT_ENABLED), access = listOf(KEY_IFTTT_API_KEY)),
            OwnerItem.BROADCAST to Keys(listOf(KEY_LOCAL_BROADCAST_ENABLED), access = listOf(KEY_LOCAL_BROADCAST_PACKAGES)),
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
            is Set<*> -> this[stringSetPreferencesKey(name)] = value.filterIsInstance<String>().toSet()
        }
    }

    /**
     * Sai [leaving], entra [entering]: o que estava ligado vai para a gaveta. Se quem entra é a pessoa da gaveta, o que era
     * dela volta como estava, sem perguntar.
     */
    fun swap(p: MutablePreferences, leaving: String, entering: String, mirrorShare: Boolean, mirrorWeb: Boolean): OwnerMove {
        val before = p.asMap().toMap()
        val aside = before.entries.filter { it.key.name.startsWith(ASIDE) }.associate { it.key.name.removePrefix(ASIDE) to it.value }
        val returned = p[EMAIL].equals(entering, ignoreCase = true)
        val back = if (returned) pending(p) else emptySet()
        val put = buildSet {
            for ((item, keys) in KEYS) if (keys.asks.any { before[it].means() }) add(item)
            if (mirrorShare || mirrorWeb) add(OwnerItem.MIRROR)
        }
        val move = OwnerMove(put, back, emptied = returned || put.isNotEmpty(), p[MIRROR_SHARE] == true, p[MIRROR_WEB] == true)
        if (returned || put.isNotEmpty()) before.keys.filter { it.name.startsWith(ASIDE) }.forEach { p.remove(it) }
        for ((item, keys) in KEYS) {
            for (key in keys.all) {
                val value = before[key] ?: continue
                if (item in put && (value.means() || key in keys.access)) p.put(ASIDE + key.name, value)
                if (key !in keys.access || item in put || item in back) p.remove(key)
            }
            if (item in back) for (key in keys.all) aside[key.name]?.let { p.put(key.name, it) }
        }
        if (mirrorShare) p[MIRROR_SHARE] = true
        if (mirrorWeb) p[MIRROR_WEB] = true
        if (put.isNotEmpty()) p[EMAIL] = leaving
        return move
    }

    /** O que ainda espera a resposta da pessoa. */
    fun pending(p: Preferences): Set<OwnerItem> {
        val names = p.asMap().keys.mapTo(HashSet()) { it.name }
        return buildSet {
            for ((item, keys) in KEYS) if (keys.asks.any { ASIDE + it.name in names }) add(item)
            if (MIRROR_SHARE.name in names || MIRROR_WEB.name in names) add(OwnerItem.MIRROR)
        }
    }

    /**
     * Devolve ao lugar os itens de [keep] e esquece os outros. O serviço que a pessoa nova já configurou e ligou antes de
     * responder fica como ela deixou.
     */
    fun settle(p: MutablePreferences, keep: Set<OwnerItem>): OwnerMove {
        val before = p.asMap().toMap()
        val back = pending(p).filterTo(HashSet()) { item ->
            item in keep && !(item in ONE_ADDRESS && KEYS.getValue(item).asks.any { before[it].means() })
        }
        val move = OwnerMove(emptySet(), back, emptied = true, p[MIRROR_SHARE] == true, p[MIRROR_WEB] == true)
        for ((item, keys) in KEYS) for (key in keys.all) {
            val aside = before.entries.firstOrNull { it.key.name == ASIDE + key.name } ?: continue
            if (item in back) p.put(key.name, aside.value)
        }
        before.keys.filter { it.name.startsWith(ASIDE) }.forEach { p.remove(it) }
        return move
    }
}
