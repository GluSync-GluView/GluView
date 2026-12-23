package com.gluview.app.data.followsource

import com.gluview.app.data.ownnightscout.OwnNsAuth
import com.gluview.app.data.ownnightscout.OwnNsNetIssue
import com.gluview.app.data.ownnightscout.OwnNsUrl
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.roundToInt

/*
 * Fonte direta da cabeceira: um celular reserva mostra a glicemia lida direto do Nightscout, do Juggluco
 * ou do xDrip+, sem passar pelo GluSync. É só para ver: nada daqui entra no histórico, nos relatórios nem
 * na nuvem. Este arquivo é a parte pura (testável sem Android).
 */

/** De onde ler. [port] = porta padrão na rede de casa (servidor web do Juggluco e do xDrip+). */
enum class FollowKind(val id: String, val label: String, val port: Int?, val paths: List<String>) {
    NIGHTSCOUT("nightscout", "Nightscout", null, listOf("/api/v1/entries/sgv.json")),
    JUGGLUCO("juggluco", "Juggluco", 17580, listOf("/sgv.json", "/api/v1/entries/sgv.json")),
    XDRIP("xdrip", "xDrip+", 17580, listOf("/sgv.json", "/api/v1/entries/sgv.json"));

    companion object { fun of(id: String?): FollowKind = entries.firstOrNull { it.id == id } ?: NIGHTSCOUT }
}

data class FollowSettings(
    val kind: FollowKind,
    /** Endereço já conferido por [FollowUrl.check]. */
    val url: String,
    val auth: OwnNsAuth = OwnNsAuth.SECRET,
    val credential: String = "",
    /** De quem é a glicemia (aparece na tela). */
    val name: String = ""
) {
    fun encode(): String = JSONObject().put("kind", kind.id).put("url", url).put("auth", auth.key)
        .put("credential", credential).put("name", name).toString()

    /** Sem a senha: este texto pode acabar num registro. */
    override fun toString() = "FollowSettings(${kind.id})"

    companion object {
        fun decode(raw: String?): FollowSettings? = runCatching {
            val o = JSONObject(raw.orEmpty())
            val kind = FollowKind.of(o.getString("kind"))
            val url = (FollowUrl.check(o.getString("url"), kind) as? FollowUrl.Check.Ok)?.url ?: return null
            FollowSettings(kind, url, OwnNsAuth.of(o.optString("auth")), o.optString("credential"), o.optString("name"))
        }.getOrNull()
    }
}

/** Uma leitura vinda da fonte direta (sempre mg/dL, como a API do Nightscout manda). */
data class FollowEntry(val epochMs: Long, val sgvMgDl: Double, val direction: String)

object FollowUrl {
    sealed interface Check {
        data class Ok(val url: String) : Check
        data object Invalid : Check
        /** http fora de casa: a glicemia e a senha iriam abertas pela internet. */
        data object PublicHttp : Check
    }

    /**
     * Sem esquema: endereço de casa vira http (com a porta padrão do app escolhido) e o resto vira https.
     * http só vale para endereço de casa; a conexão ainda confere o IP de verdade ([isPrivate]).
     */
    fun check(raw: String, kind: FollowKind): Check {
        val text = raw.trim()
        val hasScheme = text.contains("://")
        val host = runCatching { URI(if (hasScheme) text else "http://$text").host }.getOrNull() ?: return Check.Invalid
        val local = looksLocal(host)
        val url = OwnNsUrl.normalize(if (hasScheme) text else (if (local) "http://" else "https://") + text) ?: return Check.Invalid
        if (url.startsWith("https://")) return Check.Ok(url)
        if (!local) return Check.PublicHttp
        val uri = URI(url)
        // Quem digitou só o IP do outro celular quer a porta do Juggluco/xDrip+, não a 80.
        val typedPort = runCatching { URI(if (hasScheme) text else "http://$text").port }.getOrDefault(-1)
        val port = if (typedPort == -1 && kind.port != null) ":${kind.port}" else if (uri.port == -1) "" else ":${uri.port}"
        return Check.Ok("http://${uri.host}$port${uri.rawPath.orEmpty()}")
    }

    /** IP privado escrito por extenso, `localhost`, nome sem ponto ou `.local` (o nome é conferido ao conectar). */
    fun looksLocal(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".local")) return true
        val octets = h.split('.').map { it.toIntOrNull() }
        if (octets.size == 4 && octets.all { it != null && it in 0..255 }) {
            val (a, b) = octets[0]!! to octets[1]!!
            return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
        }
        if (h.contains(':')) return runCatching { isPrivate(InetAddress.getByName(h)) }.getOrDefault(false)
        return !h.contains('.') && h.isNotEmpty() && !h.all { it.isDigit() }
    }

    fun isPrivate(a: InetAddress): Boolean = a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
        (a is Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC)
}

object FollowEntries {
    /** Abaixo de 39 o Nightscout manda códigos do sensor; também barra quem respondesse em mmol/L. */
    private val VALID = 39.0..600.0
    const val FUTURE_TOLERANCE_MS = 5 * 60_000L

    data class Parsed(val entries: List<FollowEntry>, val received: Int, val future: Int)

    /** null = não é a lista que o Nightscout, o Juggluco e o xDrip+ mandam. Mais nova primeiro. */
    fun parse(raw: String, nowMs: Long): Parsed? {
        val arr = runCatching { JSONArray(raw.trim()) }.getOrNull() ?: return null
        var future = 0
        var received = 0
        val out = ArrayList<FollowEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("type", "sgv") !in setOf("sgv", "")) continue
            val sgv = o.optDouble("sgv", Double.NaN).takeIf { !it.isNaN() } ?: continue
            received++
            val at = dateOf(o) ?: continue
            if (at > nowMs + FUTURE_TOLERANCE_MS) { future++; continue }
            if (sgv !in VALID) continue
            out += FollowEntry(at, sgv, o.optString("direction", "NONE"))
        }
        return Parsed(out.distinctBy { it.epochMs }.sortedByDescending { it.epochMs }, received, future)
    }

    private fun dateOf(o: JSONObject): Long? {
        o.optDouble("date", Double.NaN).takeIf { !it.isNaN() && it > 1e12 }?.let { return it.toLong() }
        val s = o.optString("dateString").ifBlank { return null }
        return runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
    }

    /** Junta o que chegou com o que já havia, sem repetir, só da janela [fromMs]. Mais nova primeiro. */
    fun merge(old: List<FollowEntry>, fresh: List<FollowEntry>, fromMs: Long): List<FollowEntry> =
        (fresh + old).distinctBy { it.epochMs }.filter { it.epochMs >= fromMs }.sortedByDescending { it.epochMs }

    /** Variação entre as duas mais novas, se houver até 15 min entre elas (como no resto do app). */
    fun delta(entries: List<FollowEntry>): Int? {
        val (a, b) = (entries.getOrNull(0) ?: return null) to (entries.getOrNull(1) ?: return null)
        return if (a.epochMs - b.epochMs in 1..15 * 60_000L) (a.sgvMgDl - b.sgvMgDl).roundToInt() else null
    }
}

sealed interface FollowResult {
    data class Ok(val entries: List<FollowEntry>) : FollowResult
    /** Respondeu certo, mas sem nenhuma leitura aproveitável. */
    data object Empty : FollowResult
    /** Todas as leituras vieram "do futuro": a hora de um dos aparelhos está errada. */
    data object Clock : FollowResult
    data object Denied : FollowResult
    data object NotGlucose : FollowResult
    data class Http(val code: Int) : FollowResult
    /** O nome digitado levou para fora da rede de casa. */
    data object PublicHttp : FollowResult
    data class Unreachable(val issue: OwnNsNetIssue) : FollowResult
}
