package com.gluview.wear.data

import android.content.Context
import android.util.Log
import com.gluview.wear.contract.SnapshotSource
import com.gluview.wear.contract.SnapshotUnit
import com.gluview.wear.contract.SnapshotZone
import com.gluview.wear.contract.WatchFaceSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

/**
 * Plano B (Fase 7): o relógio busca a glicemia direto no GluSync quando o celular não está
 * mandando. Usa a rota Nightscout `/api/v1/entries/sgv.json` (traz a hora exata da medição em ms e
 * a direção — o `/glucose/wear` só traz "HH:mm", que não serve para a regra de dado velho) com o
 * token de acesso que o celular entregou.
 *
 * Desde a credencial própria do relógio (plano 14, "buscar na nuvem"), o celular manda uma API Key só
 * de leitura (prefixo `glsk_`, vale 30 dias): aí a busca vai pela API pública do GluSync com
 * `X-Api-Key` — `/api/glusync/v1/glucose/range`, que também traz a hora exata em ms e a direção.
 * Token antigo (Bearer de 1 h) continua aceito, para celular com GluSync sem a rota nova.
 */
object CloudFetcher {
    private const val TAG = "GluViewWear"
    /** Credencial própria do relógio: API Key do GluSync (só leitura). */
    internal const val API_KEY_PREFIX = "glsk_"

    sealed interface Result {
        data object Updated : Result
        data object NotNewer : Result
        data object NoToken : Result
        data class Failed(val reason: String) : Result
    }

    suspend fun fetch(context: Context, nowMs: Long = System.currentTimeMillis(),
                      connectTimeoutMs: Int = 10_000, readTimeoutMs: Int = 15_000): Result = withContext(Dispatchers.IO) {
        val token = TokenStore.load(context)
        if (token == null || !token.isUsable(nowMs) || !WatchOwner.accepts(context, token.owner)) return@withContext Result.NoToken

        val apiKey = token.accessToken.startsWith(API_KEY_PREFIX)
        val url = if (apiKey) "${token.baseUrl}/api/glusync/v1/glucose/range?order=desc&pageSize=2"
                  else "${token.baseUrl}/api/v1/entries/sgv.json?count=2"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            if (apiKey) setRequestProperty("X-Api-Key", token.accessToken)
            else setRequestProperty("Authorization", "Bearer ${token.accessToken}")
            setRequestProperty("Accept", "application/json")
        }
        try {
            when (val code = conn.responseCode) {
                200 -> Unit
                401, 403 -> {
                    // A curta (1 h) o celular renova sozinho; a própria do relógio vale 30 dias e só muda se ele souber.
                    if (apiKey) TokenStore.refuse(context, token, nowMs) else TokenStore.clear(context)
                    return@withContext Result.NoToken
                }
                else -> return@withContext Result.Failed("HTTP $code")
            }
            val raw = conn.inputStream.bufferedReader().use { it.readText() }
            // A API pública devolve {"data":[{date, sgv, direction...}]}: mesmos campos do Nightscout.
            val body = if (apiKey) JSONObject(raw).optJSONArray("data")?.toString() ?: "[]" else raw
            val previous = SnapshotStore.load(context)
            val snapshot = parse(body, previous) ?: return@withContext Result.Failed("resposta vazia")
            // Trocou de conta (ou saiu dela) enquanto a resposta vinha: ela é da conta anterior.
            val still = TokenStore.load(context)
            if (still == null || still.owner != token.owner) return@withContext Result.NoToken
            if (previous != null && previous.measuredAtMs >= snapshot.measuredAtMs) return@withContext Result.NotNewer
            if (!SnapshotStore.save(context, snapshot.copy(owner = token.owner), graphPng = null)) return@withContext Result.NoToken
            Log.i(TAG, "Leitura buscada na nuvem: ${snapshot.sgvMgdl}")
            Result.Updated
        } catch (e: Exception) {
            Log.w(TAG, "Falha no plano B: ${e.message}")
            Result.Failed(e.message ?: e::class.java.simpleName)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Resposta Nightscout → snapshot. Limites, unidade e formato de hora vêm da última leitura
     * mandada pelo celular (são as preferências do usuário); sem nenhuma, os padrões do GluView.
     */
    internal fun parse(json: String, previous: WatchFaceSnapshot?): WatchFaceSnapshot? {
        val arr = JSONArray(json)
        if (arr.length() == 0) return null
        val e0 = arr.getJSONObject(0)
        val sgv = e0.optDouble("sgv", Double.NaN).takeIf { !it.isNaN() }?.roundToInt() ?: return null
        val date = e0.optLong("date", 0L).takeIf { it > 0 } ?: return null
        val direction = WatchFaceSnapshot.directionName(e0.optString("direction"))
        val delta = if (arr.length() > 1) {
            val e1 = arr.getJSONObject(1)
            val d1 = e1.optLong("date", 0L)
            // Só calcula variação entre leituras próximas (até 15 min), como o resto do app.
            if (d1 > 0 && date - d1 in 1..15 * 60_000L) (sgv - e1.optDouble("sgv").roundToInt()) else null
        } else null

        val ul = previous?.urgentLowMgdl ?: 55
        val lo = previous?.lowMgdl ?: 70
        val hi = previous?.highMgdl ?: 180
        val uh = previous?.urgentHighMgdl ?: 250
        return WatchFaceSnapshot(
            sgvMgdl = sgv,
            deltaMgdl = delta,
            direction = direction,
            measuredAtMs = date,
            zone = SnapshotZone.classify(sgv, ul, lo, hi, uh, direction),
            urgentLowMgdl = ul, lowMgdl = lo, highMgdl = hi, urgentHighMgdl = uh,
            unit = previous?.unit ?: SnapshotUnit.MG_DL,
            use24h = previous?.use24h ?: true,
            source = SnapshotSource.CLOUD,
            // A nuvem só guarda o número de apoio: sem isto o relógio mostrava 39 e 401 como se fossem medidos.
            rangeMark = when (sgv) { WatchFaceSnapshot.LO_MGDL -> "LO"; WatchFaceSnapshot.HI_MGDL -> "HI"; else -> null },
            staleAfterMin = previous?.staleAfterMin ?: WatchFaceSnapshot.DEFAULT_STALE_AFTER_MIN,
        ).takeIf { WatchFaceSnapshot.fromMap(it.toMap()) != null } // mesma validação de faixa do contrato
    }
}
