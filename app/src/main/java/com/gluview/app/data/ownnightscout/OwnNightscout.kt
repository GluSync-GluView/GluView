package com.gluview.app.data.ownnightscout

import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.local.entity.OwnNsTreatmentEntity
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import kotlin.math.roundToInt

/*
 * Plano 27, bloco E — "Nightscout próprio": o GluView manda a glicemia e o diário DIRETO para um
 * Nightscout da pessoa (cgm-remote-monitor, Nocturne…), em paralelo ao GluSync (decisão D5), sem
 * trocar o GluSync. Este arquivo é a parte pura (testável sem Android): endereço, autenticação,
 * formato do envio, leitura das respostas e o que falta mandar.
 */

/** Como o GluView se identifica no Nightscout (campo `device` das entradas). O GluSync ignora
 *  entradas com esse `device` quando puxa de um Nightscout (E4), para não formar laço. */
const val OWN_NS_DEVICE = "GluView"

enum class OwnNsAuth(val key: String) {
    /** API_SECRET do servidor; vai no cabeçalho `api-secret` como SHA-1 (nunca em texto puro). */
    SECRET("secret"),
    /** Token de acesso (Admin Tools › Subjects), com papel que possa gravar; vai em `?token=`. */
    TOKEN("token");

    companion object {
        fun of(key: String?): OwnNsAuth = entries.firstOrNull { it.key == key } ?: SECRET
    }
}

data class OwnNsSettings(
    val enabled: Boolean = false,
    val url: String = "",
    val auth: OwnNsAuth = OwnNsAuth.SECRET,
    val sendGlucose: Boolean = true,
    val sendDiary: Boolean = true
)

/** Último resultado. [lastError] é um código ([OwnNsError]) e não texto: a tela traduz. */
data class OwnNsStatus(val lastOkMs: Long = 0L, val lastError: String = "", val lastErrorMs: Long = 0L)

data class OwnNsConfig(val baseUrl: String, val auth: OwnNsAuth, val credential: String)

/** Códigos de erro guardados em [OwnNsStatus.lastError] — "código" ou "código detalhe". */
object OwnNsError {
    const val AUTH = "auth"
    const val HTTP = "http"
    const val NETWORK = "network"
    const val CONFIG = "config"

    fun http(code: Int) = "$HTTP $code"
    fun network(detail: String?) = if (detail.isNullOrBlank()) NETWORK else "$NETWORK $detail"
    fun kind(code: String): String = code.substringBefore(' ')
    fun detail(code: String): String = code.substringAfter(' ', "")
}

/**
 * Por que o "Testar conexão" não teve resposta, em palavras de gente. A mensagem crua da exceção
 * (`Unable to resolve host "…"`) vai só para o registro: na tela ela é técnica e, com fonte grande,
 * quebra o endereço no meio.
 */
enum class OwnNsNetIssue {
    /** O nome do servidor não existe (endereço digitado errado) ou o celular está sem internet. */
    HOST,
    /** O servidor demorou demais (dormindo, sobrecarregado). */
    TIMEOUT,
    /** Certificado HTTPS inválido, vencido ou de outro site. */
    TLS,
    /** O servidor existe, mas recusou a conexão (porta fechada, fora do ar). */
    REFUSED,
    OTHER;

    companion object {
        fun of(error: Throwable): OwnNsNetIssue {
            var t: Throwable? = error
            var depth = 0
            while (t != null && depth++ < 8) {
                when (t) {
                    is java.net.UnknownHostException -> return HOST
                    is java.net.SocketTimeoutException -> return TIMEOUT
                    is javax.net.ssl.SSLException -> return TLS
                    is java.net.ConnectException -> return REFUSED
                }
                t = t.cause
            }
            return OTHER
        }
    }
}

object OwnNsUrl {
    /**
     * Endereço-raiz do Nightscout: sem barra no fim, sem `/api/v1…` (quem cola a URL de uma rota
     * fica com a raiz), sem usuário, consulta ou âncora; `https://` quando falta o esquema; host em
     * minúsculas e sem a porta padrão. null = não é um endereço http(s) válido.
     */
    fun normalize(raw: String): String? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        if (!s.contains("://")) s = "https://$s"
        val uri = runCatching { URI(s) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val defaultPort = (scheme == "https" && uri.port == 443) || (scheme == "http" && uri.port == 80)
        val port = if (uri.port == -1 || defaultPort) "" else ":${uri.port}"
        var path = (uri.rawPath ?: "").trimEnd('/')
        val api = path.lowercase().indexOf("/api/v")
        if (api >= 0) path = path.substring(0, api).trimEnd('/')
        return "$scheme://$host$port$path"
    }

    /** O Android bloqueia http sem criptografia neste app (e o segredo iria aberto): só https. */
    fun isSecure(normalized: String): Boolean = normalized.startsWith("https://")

    /** Só esquema://host[:porta] — para comparar com o endereço do GluSync, que tem caminho próprio. */
    fun origin(raw: String): String? = normalize(raw)?.let { Regex("^https?://[^/]+").find(it)?.value }

    fun sameServer(a: String, b: String): Boolean {
        val x = normalize(a) ?: return false
        return x == normalize(b)
    }

    /** Token colado junto com a URL (`https://x.herokuapp.com/?token=abc-123`). */
    fun tokenIn(raw: String): String? = runCatching {
        val q = URI(raw.trim().let { if (it.contains("://")) it else "https://$it" }).rawQuery ?: return null
        q.split('&').map { it.split('=', limit = 2) }
            .firstOrNull { it.size == 2 && it[0] == "token" }?.get(1)
            ?.let { java.net.URLDecoder.decode(it, "UTF-8") }?.takeIf { it.isNotBlank() }
    }.getOrNull()
}

object OwnNsPayload {
    /** O Nightscout compara o cabeçalho `api-secret` com o SHA-1 (hex minúsculo) do API_SECRET. */
    fun sha1Hex(secret: String): String =
        MessageDigest.getInstance("SHA-1").digest(secret.trim().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** Entrada `sgv` da API v1 (o servidor faz upsert por {sysTime, type}: reenviar não duplica). */
    fun entry(dateMs: Long, sgvMgDl: Double, direction: String): JSONObject = JSONObject()
        .put("type", "sgv")
        .put("sgv", sgvMgDl.roundToInt())
        .put("date", dateMs)
        .put("dateString", Instant.ofEpochMilli(dateMs).toString())
        .put("direction", direction.ifBlank { "NONE" })
        .put("device", OWN_NS_DEVICE)

    fun entries(rows: List<OwnNsReadingQueue.Row>): JSONArray =
        JSONArray().also { a -> rows.forEach { a.put(entry(it.dateMs, it.sgvMgDl, it.direction)) } }

    /** `_id` do primeiro documento da resposta de um POST (vem como lista ou como objeto). */
    fun firstId(raw: String?): String? = runCatching {
        val t = raw?.trim().orEmpty()
        when {
            t.startsWith("[") -> JSONArray(t).optJSONObject(0)?.optString("_id")
            t.startsWith("{") -> JSONObject(t).optString("_id")
            else -> null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /**
     * `_id` do tratamento deste registro numa resposta de busca — só se o documento for MESMO dele
     * (`identifier` ou `gluview.uuid`): servidor que ignora o filtro devolve outros, e apagar o
     * primeiro da lista apagaria o registro errado.
     */
    fun idForIdentifier(raw: String?, uuid: String): String? = runCatching {
        val arr = JSONArray(raw?.trim().orEmpty())
        (0 until arr.length()).asSequence().mapNotNull { arr.optJSONObject(it) }.firstOrNull { t ->
            t.optString("identifier") == uuid || t.optJSONObject("gluview")?.optString("uuid") == uuid
        }?.optString("_id")
    }.getOrNull()?.takeIf { it.isNotBlank() }

    data class ServerInfo(val name: String, val version: String)

    /** `/api/v1/status.json` → nome (título do site, se houver) e versão; null = não parece Nightscout. */
    fun status(raw: String?): ServerInfo? = runCatching {
        val o = JSONObject(raw?.trim().orEmpty())
        val version = o.optString("version")
        if (version.isBlank() && !o.has("apiEnabled") && !o.has("serverTime")) return null
        val title = o.optJSONObject("settings")?.optString("customTitle").orEmpty()
        ServerInfo(title.ifBlank { o.optString("name").ifBlank { "Nightscout" } }, version)
    }.getOrNull()

    enum class Access { WRITE, READ_ONLY, DENIED, UNKNOWN }

    /**
     * `/api/v1/verifyauth`. Versões novas: `message` é um objeto com canRead/canWrite/message;
     * versões antigas: `message` é "OK" (segredo aceito = administrador) ou "UNAUTHORIZED".
     */
    fun access(raw: String?): Access = runCatching {
        val o = JSONObject(raw?.trim().orEmpty())
        val m = o.opt("message")
        when {
            m is JSONObject -> when {
                m.optBoolean("canWrite") -> Access.WRITE
                // Segredo/token recusado: o papel padrão pode ainda deixar ler, mas não é a pessoa.
                m.optString("message").equals("UNAUTHORIZED", true) -> Access.DENIED
                m.optBoolean("canRead") -> Access.READ_ONLY
                else -> Access.UNKNOWN
            }
            m is String && m.equals("OK", true) -> Access.WRITE
            m is String && m.equals("UNAUTHORIZED", true) -> Access.DENIED
            else -> Access.UNKNOWN
        }
    }.getOrDefault(Access.UNKNOWN)
}

/** Monta as chamadas — a credencial vai do jeito que o tipo pede, e só para o servidor da pessoa. */
object OwnNsRequests {
    private val JSON = "application/json; charset=utf-8".toMediaType()

    fun build(
        cfg: OwnNsConfig,
        method: String,
        path: String,
        json: String? = null,
        query: List<Pair<String, String>> = emptyList()
    ): Request {
        val url = (cfg.baseUrl.trimEnd('/') + path).toHttpUrlOrNull()?.newBuilder()
            ?: throw IllegalArgumentException("endereço inválido")
        query.forEach { (k, v) -> url.addQueryParameter(k, v) }
        val credential = cfg.credential.trim()
        if (cfg.auth == OwnNsAuth.TOKEN && credential.isNotEmpty()) url.addQueryParameter("token", credential)
        val b = Request.Builder().url(url.build())
            .header("Accept", "application/json")
            .header("User-Agent", "GluView")
        if (cfg.auth == OwnNsAuth.SECRET && credential.isNotEmpty()) b.header("api-secret", OwnNsPayload.sha1Hex(credential))
        when (method) {
            "GET" -> b.get()
            "DELETE" -> b.delete()
            "POST" -> b.post((json ?: "{}").toRequestBody(JSON))
            else -> throw IllegalArgumentException(method)
        }
        return b.build()
    }
}

/** Fila da glicemia: tudo depois do cursor DESTE servidor, dentro das últimas 24 h, em lotes. */
object OwnNsReadingQueue {
    const val BATCH = 100
    const val MAX_PER_RUN = 300
    const val WINDOW_MS = 24L * 60 * 60 * 1000

    /** [savedAtMs]: quando o sensor deste celular a entregou; 0 = não veio de um sensor daqui. */
    data class Row(val dateMs: Long, val sgvMgDl: Double, val direction: String, val savedAtMs: Long = 0L)

    fun fromMs(cursor: Long, now: Long): Long = maxOf(cursor + 1, now - WINDOW_MS)

    /** Abaixo de 39 o Nightscout entende como código especial do sensor, não como glicemia. */
    fun pending(rows: List<Row>, cursor: Long, now: Long): List<Row> {
        val from = fromMs(cursor, now)
        return rows.asSequence()
            .filter { it.dateMs in from..now && it.sgvMgDl >= 39.0 }
            .distinctBy { it.dateMs }
            .sortedBy { it.dateMs }
            .toList()
    }

    /**
     * Recuperadas do sensor depois (o celular ficou longe dele): têm data anterior ao cursor, que já tinha
     * passado, e por isso nunca iam. [handledUpTo] = até que hora de chegada tudo já foi tratado.
     */
    fun late(rows: List<Row>, cursor: Long, handledUpTo: Long, now: Long): List<Row> =
        rows.asSequence()
            .filter { it.dateMs in (now - WINDOW_MS)..minOf(cursor, now) && it.savedAtMs > handledUpTo && it.sgvMgDl >= 39.0 }
            .distinctBy { it.dateMs }
            .sortedBy { it.dateMs }
            .toList()

    fun batches(pending: List<Row>, maxPerRun: Int = MAX_PER_RUN, batch: Int = BATCH): List<List<Row>> =
        pending.take(maxPerRun).chunked(batch)
}

/**
 * O que fazer com o diário neste servidor. Cada registro enviado fica ligado ao `_id` de lá
 * ([OwnNsTreatmentEntity]) — separado do `remoteId` do GluSync, porque no modo só local o diário
 * apaga na hora o que nunca foi à nuvem, e o Nightscout próprio ainda precisa saber que sumiu.
 */
object OwnNsDiaryPlanner {
    const val WINDOW_MS = 30L * 24 * 60 * 60 * 1000
    const val MAX_ACTIONS = 200

    sealed interface Action {
        /** Nunca foi: cria. */
        data class Create(val entry: EventLogEntity) : Action
        /** Mudou depois do envio: apaga o de lá e cria de novo (o v1 não tem "trocar" igual em todo servidor). */
        data class Replace(val entry: EventLogEntity, val link: OwnNsTreatmentEntity) : Action
        /** Apagado aqui (ou trocado por um registro novo): apaga lá. */
        data class Remove(val link: OwnNsTreatmentEntity) : Action
    }

    /**
     * [live] = registros vivos da janela (sem os do AndroidAPS); [isAlive] responde, para um
     * registro ligado que não está em [live] (mais antigo que a janela), se ele ainda existe.
     * Primeiro as exclusões, depois os envios em ordem de horário.
     */
    fun plan(
        live: List<EventLogEntity>,
        links: List<OwnNsTreatmentEntity>,
        isAlive: (String) -> Boolean,
        max: Int = MAX_ACTIONS
    ): List<Action> {
        val byUuid = links.associateBy { it.uuid }
        val liveUuids = live.mapTo(HashSet()) { it.uuid }
        val removes = links.filter { it.uuid !in liveUuids && !isAlive(it.uuid) }.map { Action.Remove(it) }
        val sends = live.sortedBy { it.occurredAt }.mapNotNull { e ->
            val link = byUuid[e.uuid]
            when {
                link == null -> Action.Create(e)
                e.updatedAt > link.sentUpdatedAt -> Action.Replace(e, link)
                else -> null
            }
        }
        return (removes + sends).take(max)
    }
}
