package com.gluview.app.data.followsource

import com.gluview.app.data.ownnightscout.OwnNsAuth
import com.gluview.app.data.ownnightscout.OwnNsConfig
import com.gluview.app.data.ownnightscout.OwnNsNetIssue
import com.gluview.app.data.ownnightscout.OwnNsRequests
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

fun interface FollowTransport { fun get(request: Request): Pair<Int, String> }

/** Lê as últimas leituras da fonte direta. Só faz GET; não grava nem envia nada. */
@Singleton
class FollowSourceClient internal constructor(private val https: FollowTransport, private val lan: FollowTransport) {

    @Inject constructor() : this(httpsTransport(), FollowTransport { req ->
        LanHttp.get(req.url.toString(), req.headers.map { it.first to it.second }).let { it.code to it.body }
    })

    suspend fun fetch(s: FollowSettings, count: Int, nowMs: Long = System.currentTimeMillis()): FollowResult = withContext(Dispatchers.IO) {
        // O Juggluco e o xDrip+ só conhecem a senha no cabeçalho; token na URL é do Nightscout.
        val cfg = OwnNsConfig(s.url, if (s.kind == FollowKind.NIGHTSCOUT) s.auth else OwnNsAuth.SECRET, s.credential)
        val transport = if (s.url.startsWith("https://")) https else lan
        try {
            var response = 404 to ""
            for (path in s.kind.paths) {
                response = transport.get(OwnNsRequests.build(cfg, "GET", path, query = listOf("count" to count.toString())))
                if (response.first != 404) break
            }
            read(response, nowMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: PublicAddressException) {
            FollowResult.PublicHttp
        } catch (e: Exception) {
            // Só o motivo: a mensagem da exceção pode trazer o endereço com o token.
            FollowResult.Unreachable(OwnNsNetIssue.of(e))
        }
    }

    private fun read(response: Pair<Int, String>, nowMs: Long): FollowResult {
        val (code, body) = response
        if (code == 401 || code == 403) return FollowResult.Denied
        if (code !in 200..299) return FollowResult.Http(code)
        val parsed = FollowEntries.parse(body, nowMs) ?: return FollowResult.NotGlucose
        return when {
            parsed.entries.isNotEmpty() -> FollowResult.Ok(parsed.entries)
            parsed.future > 0 -> FollowResult.Clock
            else -> FollowResult.Empty
        }
    }

    private companion object {
        /** Não segue redirecionamento: a senha não pode ir parar em outro servidor. */
        fun httpsTransport(): FollowTransport {
            val http by lazy {
                OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS)
                    .followRedirects(false).followSslRedirects(false).build()
            }
            return FollowTransport { req -> http.newCall(req).execute().use { it.code to (it.body?.string() ?: "") } }
        }
    }
}
