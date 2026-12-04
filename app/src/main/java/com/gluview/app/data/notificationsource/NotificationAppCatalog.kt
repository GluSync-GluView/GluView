package com.gluview.app.data.notificationsource

/**
 * Plano 27, A1 (decisão D1): lista FIXA dos apps oficiais de sensor cuja notificação o GluView lê.
 *
 * É a união das listas que já funcionam em três projetos abertos, com a origem de cada entrada:
 *  - **xDrip+** (GPLv3) — `UiBasedCollector.coOptedPackages` / `coOptedPackagesAll`;
 *  - **GlucoDataHandler** (MIT) — `PackageUtils.getReceiverFilter()` (por prefixo de pacote) e as
 *    regras do `NotificationReceiver` (intervalo por app, quem não tem notificação fixa);
 *  - **Strimma** (GPLv3) — `GlucoseNotificationListener.CGM_PACKAGES` / `ONGOING_NOT_REQUIRED`.
 *
 * Nenhum pacote entra sem estar num desses projetos. Pacote brasileiro que faltar (SmartGuide,
 * Sibionics/SugarJoy…) só entra depois de conferido num aparelho, com a notificação capturada.
 *
 * Ficaram de fora, de propósito, dois que a lista do GDH tem:
 *  - `org.nativescript.librelinkup` (LibreLinkUp): app de SEGUIDOR — a glicemia é de outra pessoa,
 *    e aqui ela viraria leitura do próprio usuário (e subiria para a nuvem dele);
 *  - `info.nightscout` (AndroidAPS): o GluView já manda a glicemia para o AAPS (plano 25); ler de
 *    volta a notificação dele fecharia um círculo com o mesmo dado.
 *
 * Função pura, sem Android: testável na JVM.
 */
object NotificationAppCatalog {

    enum class Origin(val label: String) { XDRIP("xDrip+"), GDH("GlucoDataHandler"), STRIMMA("Strimma") }

    /** Família do app — o nome mostrado ao usuário no assistente quando o rótulo do sistema não vem. */
    enum class Family(val display: String) {
        DEXCOM("Dexcom"), CAMAPS("CamAPS FX"), MEDTRONIC("Medtronic"), EVERSENSE("Eversense"),
        AIDEX("AiDEX / LinX"), LIBRE("FreeStyle Libre"), JUGGLUCO("Juggluco"), XDRIP("xDrip+"),
        DIABOX("Diabox"), OTTAI("Ottai"), SINOCARE("Sinocare / iCan"), SISENSING("SiSensing"),
        KAKAO("Kakao Healthcare"), SUSWEL("Suswel"), GLUCOTECH("Glucotech"), DIABELOOP("Diabeloop"),
        MEDTRUM("Medtrum"), SIGNOS("Signos"), GLUROO("Gluroo"), CARESENS("CareSens Air"),
        OMNIPOD("Omnipod 5"), SHELL("Teste (adb)")
    }

    /** Pacote exato, com quem o conhece. */
    data class Exact(val pkg: String, val family: Family, val origins: Set<Origin>)

    /** Regra por prefixo (só o GDH usa): cobre variantes regionais sem nome exato conhecido. */
    data class Prefix(val prefix: String, val family: Family)

    private val X = setOf(Origin.XDRIP)
    private val S = setOf(Origin.STRIMMA)
    private val XS = setOf(Origin.XDRIP, Origin.STRIMMA)
    private val SG = setOf(Origin.STRIMMA, Origin.GDH)

    val exact: List<Exact> = listOf(
        // Dexcom
        Exact("com.dexcom.g6", Family.DEXCOM, XS),
        *(1..11).map { r ->
            val unit = if (r in setOf(1, 4, 5, 7, 8, 11)) "mmol" else "mgdl"
            Exact("com.dexcom.g6.region$r.$unit", Family.DEXCOM, XS)
        }.toTypedArray(),
        Exact("com.dexcom.g7", Family.DEXCOM, XS),
        Exact("com.dexcom.dexcomone", Family.DEXCOM, XS),
        Exact("com.dexcom.d1plus", Family.DEXCOM, XS),
        Exact("com.dexcom.stelo", Family.DEXCOM, XS),
        // CamAPS FX
        Exact("com.camdiab.fx_alert.mmoll", Family.CAMAPS, XS),
        Exact("com.camdiab.fx_alert.mgdl", Family.CAMAPS, XS),
        Exact("com.camdiab.fx_alert.hx.mmoll", Family.CAMAPS, XS),
        Exact("com.camdiab.fx_alert.hx.mgdl", Family.CAMAPS, XS),
        Exact("com.camdiab.fx_alert.mmoll.ca", Family.CAMAPS, XS),
        // Medtronic
        Exact("com.medtronic.diabetes.guardian", Family.MEDTRONIC, XS),
        Exact("com.medtronic.diabetes.guardianconnect", Family.MEDTRONIC, XS),
        Exact("com.medtronic.diabetes.guardianconnect.us", Family.MEDTRONIC, XS),
        Exact("com.medtronic.diabetes.minimedmobile.eu", Family.MEDTRONIC, XS),
        Exact("com.medtronic.diabetes.minimedmobile.us", Family.MEDTRONIC, XS),
        Exact("com.medtronic.diabetes.simplera.eu", Family.MEDTRONIC, XS),
        // Eversense
        Exact("com.senseonics.androidapp", Family.EVERSENSE, XS),
        Exact("com.senseonics.gen12androidapp", Family.EVERSENSE, XS),
        Exact("com.senseonics.eversense365.us", Family.EVERSENSE, XS),
        // AiDEX / LinX (Microtech) — "smart.mmoll" é a versão brasileira, segundo o xDrip+
        Exact("com.microtech.aidexx", Family.AIDEX, XS),
        Exact("com.microtech.aidexx.mgdl", Family.AIDEX, XS),
        Exact("com.microtech.aidexx.linxneo.mmoll", Family.AIDEX, XS),
        Exact("com.microtech.aidexx.equil.mmoll", Family.AIDEX, XS),
        Exact("com.microtech.aidexx.diaexport.mmoll", Family.AIDEX, XS),
        Exact("com.microtech.aidexx.smart.mmoll", Family.AIDEX, XS),
        Exact("com.microtech.aidexx.grx1.mmoll", Family.AIDEX, X),
        Exact("com.glucotech.aidex.android", Family.AIDEX, S),
        // FreeStyle Libre (o prefixo do GDH cobre a versão brasileira com.freestylelibre.app.br)
        Exact("com.freestylelibre3.app", Family.LIBRE, S),
        Exact("com.freestylelibre3.app.de", Family.LIBRE, S),
        Exact("com.freestylelibre.app", Family.LIBRE, S),
        Exact("com.freestylelibre.app.de", Family.LIBRE, S),
        // Leitores de sensor de terceiros
        Exact("tk.glucodata", Family.JUGGLUCO, SG),
        Exact("com.eveningoutpost.dexdrip", Family.XDRIP, SG),
        Exact("com.outshineiot.diabox", Family.DIABOX, S),
        // Outros
        Exact("com.ottai.seas", Family.OTTAI, XS),
        Exact("com.ottai.tag", Family.OTTAI, XS),
        Exact("com.sinocare.cgm.ce", Family.SINOCARE, XS),
        Exact("com.sinocare.ican.health.ce", Family.SINOCARE, XS),
        Exact("com.sinocare.ican.health.ru", Family.SINOCARE, XS),
        Exact("com.sino.care", Family.SINOCARE, X),
        Exact("com.sisensing.eco", Family.SISENSING, X),
        Exact("com.kakaohealthcare.pasta", Family.KAKAO, X),
        Exact("com.suswel.ai", Family.SUSWEL, XS),
        Exact("com.glucotech.app.android", Family.GLUCOTECH, XS),
        Exact("com.diabeloop.dblg2", Family.DIABELOOP, X)
    )

    /** Prefixos do `getReceiverFilter()` do GDH (menos LibreLinkUp e AAPS — ver o topo). */
    val prefixes: List<Prefix> = listOf(
        Prefix("com.dexcom.", Family.DEXCOM),
        Prefix("com.camdiab.", Family.CAMAPS),
        Prefix("com.medtronic.", Family.MEDTRONIC),
        Prefix("com.senseonics.", Family.EVERSENSE),
        Prefix("esel.esel.", Family.EVERSENSE),
        Prefix("com.microtech.aidexx.", Family.AIDEX),
        Prefix("com.microtechmd.cgms", Family.AIDEX),
        Prefix("com.freestylelibre", Family.LIBRE),
        Prefix("jamorham.xdrip.plus", Family.XDRIP),
        Prefix("com.medtrum.", Family.MEDTRUM),
        Prefix("com.signos.", Family.SIGNOS),
        Prefix("com.gluroo.", Family.GLUROO),
        Prefix("com.sinocare.ican.health", Family.SINOCARE),
        Prefix("com.isens.csair", Family.CARESENS),
        Prefix("com.insulet.myblue.pdm", Family.OMNIPOD)
    )

    /** Fora da lista mesmo que um prefixo cubra (ver o topo). */
    val excluded: Set<String> = setOf("org.nativescript.librelinkup", "info.nightscout")

    /** Pacote das notificações postadas por `adb shell cmd notification post` (A6, só depuração). */
    const val SHELL_PACKAGE = "com.android.shell"

    /**
     * Apps que podem pôr a glicemia numa notificação COMUM (não fixa): `coOptedPackagesAll` do
     * xDrip+ ∪ `ONGOING_NOT_REQUIRED` do Strimma ∪ os casos explícitos do GDH (Eversense, ESEL e o
     * Dexcom G7, cuja notificação de valor não traz a marca de fixa). Os demais só valem fixos.
     */
    private val nonOngoingExact: Set<String> = setOf(
        // xDrip+ coOptedPackagesAll
        "com.dexcom.dexcomone", "com.dexcom.d1plus", "com.dexcom.stelo",
        "com.medtronic.diabetes.guardian", "com.medtronic.diabetes.simplera.eu",
        "com.senseonics.gen12androidapp", "com.senseonics.androidapp", "com.senseonics.eversense365.us",
        "com.microtech.aidexx.mgdl", "com.microtech.aidexx.linxneo.mmoll", "com.microtech.aidexx.equil.mmoll",
        "com.microtech.aidexx.diaexport.mmoll", "com.microtech.aidexx.smart.mmoll", "com.microtech.aidexx.grx1.mmoll",
        "com.microtech.aidexx", "com.ottai.seas", "com.ottai.tag", "com.sisensing.eco",
        "com.kakaohealthcare.pasta", "com.sinocare.cgm.ce", "com.sinocare.ican.health.ce",
        "com.sinocare.ican.health.ru", "com.sino.care", "com.suswel.ai", "com.glucotech.app.android",
        "com.diabeloop.dblg2",
        // Strimma ONGOING_NOT_REQUIRED (além dos acima)
        "com.medtronic.diabetes.guardianconnect", "com.medtronic.diabetes.guardianconnect.us",
        "com.medtronic.diabetes.minimedmobile.eu", "com.medtronic.diabetes.minimedmobile.us"
    )
    private val nonOngoingPrefixes = listOf("com.senseonics.", "esel.esel.", "com.dexcom.g7")

    private fun lower(pkg: String) = pkg.lowercase()

    /** O pacote está na lista? [allowShell] = build de depuração (A6). */
    fun isKnown(pkg: String, allowShell: Boolean = false): Boolean {
        val p = lower(pkg)
        if (p == SHELL_PACKAGE) return allowShell
        if (excluded.any { p == it || p.startsWith("$it.") }) return false
        return exact.any { it.pkg == p } || prefixes.any { p.startsWith(it.prefix) }
    }

    fun familyOf(pkg: String): Family? {
        val p = lower(pkg)
        if (p == SHELL_PACKAGE) return Family.SHELL
        return exact.firstOrNull { it.pkg == p }?.family ?: prefixes.firstOrNull { p.startsWith(it.prefix) }?.family
    }

    /** Quem conhece o pacote (para o log e a documentação). */
    fun originsOf(pkg: String): Set<Origin> {
        val p = lower(pkg)
        val set = exact.firstOrNull { it.pkg == p }?.origins.orEmpty().toMutableSet()
        if (prefixes.any { p.startsWith(it.prefix) } || p == "tk.glucodata" || p == "com.eveningoutpost.dexdrip") set += Origin.GDH
        return set
    }

    fun allowsNonOngoing(pkg: String): Boolean {
        val p = lower(pkg)
        return p == SHELL_PACKAGE || p in nonOngoingExact || nonOngoingPrefixes.any { p.startsWith(it) }
    }

    /**
     * Intervalo entre leituras do app, em minutos (regras do `getInterval` do GDH). 0 = o app só
     * repinta a notificação quando chega leitura nova (CamAPS, Signos, CareSens Air). Sem regra = 5.
     */
    fun intervalMinutes(pkg: String): Int {
        val p = lower(pkg)
        return when {
            p.startsWith("com.camdiab.") || p.startsWith("com.signos.") || p.startsWith("com.isens.csair") -> 0
            p.startsWith("com.microtech.aidexx.diaexport.") -> 1
            p.startsWith("com.sinocare.ican.health") -> 3
            p.startsWith("com.dexcom.") || p.startsWith("com.senseonics.") || p.startsWith("com.medtronic.") ||
                p.startsWith("com.microtechmd.cgms") -> 5
            p == SHELL_PACKAGE -> 0
            else -> 5
        }
    }

    /**
     * Quantas leituras iguais seguidas o xDrip+ aceita antes de achar que o app "travou" no último
     * valor (`UiBasedCollector.jamThreshold`): 9 no Medtronic, 6 nos demais.
     */
    fun jamThreshold(pkg: String): Int = if (lower(pkg).startsWith("com.medtronic")) 9 else 6

    /** Unidade sugerida pelo nome do pacote (`.mmol`/`.mmoll` ou `.mgdl`); null = não diz. */
    fun unitHint(pkg: String): GlucoseTextUnit? {
        val p = lower(pkg)
        return when {
            p.contains("mmol") -> GlucoseTextUnit.MMOL
            p.contains("mgdl") -> GlucoseTextUnit.MGDL
            else -> null
        }
    }

    /** Todos os pacotes exatos (para o `<queries>` do manifesto e o teste que confere os dois). */
    val exactPackages: List<String> get() = exact.map { it.pkg }
}

enum class GlucoseTextUnit { MGDL, MMOL }
