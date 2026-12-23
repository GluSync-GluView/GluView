package com.gluview.app.bedside

/**
 * Plano 27, Bloco D — ajustes do modo cabeceira, guardados numa preferência só ("k=v;k=v"), como a
 * janela flutuante: cabem inteiros no backup de configurações e chave nova nunca quebra a leitura.
 */
data class BedsideConfig(
    /** Noite = dormir → acordar do perfil (plano 24); falso = [nightStartMin]..[nightEndMin]. */
    val nightFromProfile: Boolean = true,
    val nightStartMin: Int = 23 * 60,
    val nightEndMin: Int = 6 * 60 + 30,
    /** À noite, tudo em tons de vermelho (menos luz azul no quarto). */
    val redAtNight: Boolean = false,
    /** Volume do alarme do modo, de 0,1 a 1 do volume máximo de alarme (não segue o de toque). */
    val alarmVolume: Float = 0.8f,
    /** Glicemia fora da faixa: toca nas faixas que têm algum alerta ligado em Alertas. */
    val alarmGlucose: Boolean = true,
    /** Sem leitura nova há [noDataMin] minutos. */
    val alarmNoData: Boolean = true,
    val noDataMin: Int = 20,
    /** Sem conexão com o celular do paciente (internet ou Wi-Fi de casa). */
    val alarmNoLink: Boolean = true,
    /** Carregador desligado à noite e bateria baixa deste celular. */
    val alarmPower: Boolean = true,
    /** Abrir sozinho ao ligar no carregador dentro do horário da noite (D3 do plano: desligado). */
    val autoOpenOnCharge: Boolean = false,
    /** Voltar sozinha se o celular reiniciar ou o app atualizar com a cabeceira aberta (vem desligado). */
    val returnAfterRestart: Boolean = false,
    /** De onde vem a leitura: [SOURCE_AUTO] ou o par do espelho (pairIdHex). */
    val source: String = SOURCE_AUTO
) {
    fun encode(): String = listOf(
        "nightFromProfile" to nightFromProfile, "nightStartMin" to nightStartMin, "nightEndMin" to nightEndMin,
        "redAtNight" to redAtNight, "alarmVolume" to alarmVolume, "alarmGlucose" to alarmGlucose,
        "alarmNoData" to alarmNoData, "noDataMin" to noDataMin, "alarmNoLink" to alarmNoLink,
        "alarmPower" to alarmPower, "autoOpenOnCharge" to autoOpenOnCharge,
        "returnAfterRestart" to returnAfterRestart, "source" to source
    ).joinToString(";") { (k, v) -> "$k=$v" }

    companion object {
        const val SOURCE_AUTO = "auto"
        /** Nightscout, Juggluco ou xDrip+ lidos direto (`data/followsource`). */
        const val SOURCE_DIRECT = "direct"
        const val MIN_VOLUME = 0.1f
        const val MIN_NO_DATA = 10
        const val MAX_NO_DATA = 60

        /** Lê o texto salvo; chave desconhecida ou valor inválido fica no padrão (nunca quebra). */
        fun decode(raw: String?): BedsideConfig {
            if (raw.isNullOrBlank()) return BedsideConfig()
            val m = raw.split(';').mapNotNull { p ->
                val i = p.indexOf('=')
                if (i <= 0) null else p.substring(0, i) to p.substring(i + 1)
            }.toMap()
            val d = BedsideConfig()
            fun b(k: String, def: Boolean) = m[k]?.toBooleanStrictOrNull() ?: def
            fun f(k: String, def: Float) = m[k]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: def
            fun i(k: String, def: Int) = m[k]?.toIntOrNull() ?: def
            fun minuteOfDay(k: String, def: Int) = i(k, def).takeIf { it in 0 until 24 * 60 } ?: def
            return BedsideConfig(
                nightFromProfile = b("nightFromProfile", d.nightFromProfile),
                nightStartMin = minuteOfDay("nightStartMin", d.nightStartMin),
                nightEndMin = minuteOfDay("nightEndMin", d.nightEndMin),
                redAtNight = b("redAtNight", d.redAtNight),
                alarmVolume = f("alarmVolume", d.alarmVolume).coerceIn(MIN_VOLUME, 1f),
                alarmGlucose = b("alarmGlucose", d.alarmGlucose),
                alarmNoData = b("alarmNoData", d.alarmNoData),
                noDataMin = i("noDataMin", d.noDataMin).coerceIn(MIN_NO_DATA, MAX_NO_DATA),
                alarmNoLink = b("alarmNoLink", d.alarmNoLink),
                alarmPower = b("alarmPower", d.alarmPower),
                autoOpenOnCharge = b("autoOpenOnCharge", d.autoOpenOnCharge),
                returnAfterRestart = b("returnAfterRestart", d.returnAfterRestart),
                source = m["source"]?.takeIf { it == SOURCE_AUTO || it == SOURCE_DIRECT || it.matches(Regex("^[0-9a-f]{2,64}$")) } ?: d.source
            )
        }
    }
}
