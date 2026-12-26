package com.gluview.app.data.dexcom

/**
 * Com qual G7 pareado falar. O celular continua pareado com os antigos, e nada na lista diz qual está em uso: tenta um
 * de cada vez, por [trialMs], até um deles aceitar o código (só então o endereço é salvo). Os que já saíram de uso
 * ficam por último.
 */
internal class DexcomG7Picker(private val trialMs: Long) {
    private var order: List<String> = emptyList()
    private val tried = mutableSetOf<String>()
    private var current: String? = null
    private var sinceMs = 0L

    @Synchronized fun reset() { order = emptyList(); tried.clear(); current = null }

    /** [nowMs] no relógio que anda com o celular dormindo. Null = nenhum pareado. */
    @Synchronized fun pick(bonded: List<String>, saved: String, retired: Set<String>, nowMs: Long): String? {
        val (old, fresh) = bonded.partition { it in retired }
        order = if (saved in bonded) listOf(saved) else fresh + old
        val now = current
        val keep = now in order && now !in tried && nowMs - sinceMs < trialMs && !(now in old && fresh.any { it !in tried })
        if (!keep) {
            now?.let { tried += it }
            if (order.all { it in tried }) tried.clear()
            current = order.firstOrNull { it !in tried && it != now } ?: order.firstOrNull()
            sinceMs = nowMs
        }
        return current
    }

    /** O atual recusou o código. True = há outro para tentar agora. */
    @Synchronized fun refused(): Boolean {
        current?.let { tried += it }
        return order.any { it !in tried }
    }
}
