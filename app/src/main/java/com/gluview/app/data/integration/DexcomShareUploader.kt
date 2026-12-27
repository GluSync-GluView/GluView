package com.gluview.app.data.integration

import androidx.annotation.StringRes
import com.gluview.app.R
import com.gluview.app.util.UiText
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.util.AppLogger
import com.gluview.app.util.FUTURE_TOLERANCE_MS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Envio da glicemia do GluView PARA o Dexcom Share (plano 21, F8.3; decisão do Felipe em 21/11/2026:
 * não há API oficial de escrita, então pela API não oficial, com aviso na tela). Porte do xDrip
 * (GPLv3) `sharemodels/ShareRest.java` + `DexcomShare.java` + `models/Egv.java`:
 *
 *  1. General/LoginPublisherAccountByName {accountName, password, applicationId} → sessionId;
 *  2. General/AuthenticatePublisherAccount, Publisher/StartRemoteMonitoringSession e, se o receptor
 *     não estiver "AssignedToYou", Publisher/ReplacePublisherAccountMonitoredReceiver — com o número
 *     de série de um RECEPTOR Dexcom da conta (exigência do Share; sem ele a Dexcom recusa);
 *  3. Publisher/PostReceiverEgvRecords?sessionId=… {SN, Egvs:[{Trend, Value, ST, DT}], TA:-5};
 *     HTTP 500 = sessão vencida → um novo login e mais uma tentativa (AuthenticatingCallback).
 *
 * Diferença proposital do xDrip: a verificação TLS fica LIGADA (o xDrip aceita qualquer certificado).
 * Só leituras do sensor local são enviadas (o chamador filtra), nunca dados vindos da nuvem.
 */
@Singleton
class DexcomShareUploader @Inject constructor(
    private val preferences: AppPreferences,
    private val appLogger: AppLogger
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .build()
    private val mutex = Mutex()
    @Volatile private var sessionId: String? = null
    /** Com que conta e receptor [sessionId] foi aberta: salvar outra pede um novo login. */
    private var sessionConfig: Config? = null
    @Volatile private var lastSentMs = 0L

    data class Config(val username: String, val password: String, val receiverSerial: String, val us: Boolean)

    suspend fun onNewReading(reading: GlucoseReading) = mutex.withLock {
        if (com.gluview.app.demo.DemoMode.active) return@withLock // Plano 24, P5: nada sai do aparelho na demonstração.
        if (reading.patientId != null) return@withLock // modo seguidor: é a glicemia de outra pessoa
        if (!preferences.dexcomUploadEnabled.first()) return@withLock
        if (lastSentMs - System.currentTimeMillis() > FUTURE_TOLERANCE_MS) lastSentMs = 0L // o relógio do celular voltou
        if (reading.epochMs <= lastSentMs || reading.sgvMgDl < 39) return@withLock
        val cfg = config() ?: run { status(STATUS_INCOMPLETE, false); return@withLock }
        val result = withContext(Dispatchers.IO) { runCatching { if (upload(cfg, listOf(reading))) STATUS_SENT else STATUS_FAILED }.getOrElse {
            appLogger.error(LOG, "Envio ao Dexcom Share falhou", mapOf("erro" to (it.message ?: it::class.simpleName.orEmpty())))
            if (it is BadCredentials) STATUS_BAD_LOGIN else STATUS_FAILED
        } }
        // A falha também fica na tela, com a hora: antes ela seguia mostrando o último "Enviado".
        if (result == STATUS_SENT) lastSentMs = reading.epochMs
        status(result, result == STATUS_SENT)
    }

    /** Teste da tela de ajustes: só faz o login e a ligação do receptor, sem enviar leitura. */
    suspend fun testLogin(): UiText = mutex.withLock {
        val cfg = config() ?: return@withLock UiText.Res(R.string.dexcom_test_fill)
        withContext(Dispatchers.IO) {
            runCatching<UiText> { sessionId = login(cfg); sessionConfig = cfg; UiText.Res(R.string.dexcom_test_ok) }
                .getOrElse {
                    val reason: Any = if (it is BadCredentials) UiText.Res(R.string.dexcom_test_bad_credentials)
                                      else it.message ?: it::class.simpleName.orEmpty()
                    UiText.Res(R.string.dexcom_test_failed, reason)
                }
        }
    }

    private suspend fun config(): Config? {
        val u = preferences.dexcomUploadUsername.first().trim()
        val p = preferences.dexcomUploadPassword()
        val s = preferences.dexcomUploadReceiverSerial.first().trim()
        if (u.isBlank() || p.isBlank() || s.isBlank()) return null
        return Config(u, p, s, preferences.dexcomUploadUs.first())
    }

    /** Guarda um código ([STATUS_SENT], [STATUS_INCOMPLETE]); a tela o traduz com [dexcomStatusRes]. */
    private suspend fun status(code: String, ok: Boolean) =
        preferences.saveDexcomUploadStatus(System.currentTimeMillis(), code, ok)

    /** A Dexcom devolveu a sessão nula: conta ou senha erradas. */
    private class BadCredentials : IllegalStateException("conta ou senha recusadas pela Dexcom")

    private fun upload(cfg: Config, readings: List<GlucoseReading>): Boolean {
        val body = payload(cfg.receiverSerial, readings)
        repeat(2) { attempt ->
            val sid = sessionId?.takeIf { sessionConfig == cfg } ?: login(cfg).also { sessionId = it; sessionConfig = cfg }
            val code = post(cfg, "Publisher/PostReceiverEgvRecords?sessionId=$sid", body).first
            when {
                code in 200..299 -> return true
                code == 500 && attempt == 0 -> sessionId = null      // sessão vencida: novo login
                else -> throw IllegalStateException("HTTP $code no envio")
            }
        }
        return false
    }

    private fun login(cfg: Config): String {
        val auth = JSONObject().put("accountName", cfg.username).put("password", cfg.password)
            .put("applicationId", APPLICATION_ID).toString()
        val (code, text) = post(cfg, "General/LoginPublisherAccountByName", auth)
        if (code !in 200..299) throw IllegalStateException("login recusado (HTTP $code)")
        val sid = text.trim().trim('"')
        if (sid.isBlank() || sid == NULL_SESSION) throw BadCredentials()
        val sn = cfg.receiverSerial
        post(cfg, "General/AuthenticatePublisherAccount?sessionId=$sid&serialNumber=$sn", auth)
        post(cfg, "Publisher/StartRemoteMonitoringSession?sessionId=$sid&serialNumber=$sn", "")
        val assignment = post(cfg, "Publisher/CheckMonitoredReceiverAssignmentStatus?sessionId=$sid&serialNumber=$sn", "").second.trim().trim('"')
        if (assignment != "AssignedToYou") {
            post(cfg, "Publisher/ReplacePublisherAccountMonitoredReceiver?sessionId=$sid&serialNumber=$sn", "")
        }
        appLogger.usage(LOG, "Login no Dexcom Share", mapOf("receptor" to assignment))
        return sid
    }

    private fun post(cfg: Config, path: String, json: String): Pair<Int, String> {
        val req = Request.Builder()
            .url((if (cfg.us) US_BASE else NON_US_BASE) + path)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .post(json.toRequestBody(JSON))
            .build()
        client.newCall(req).execute().use { r -> return r.code to (r.body?.string() ?: "") }
    }

    companion object {
        private const val LOG = "DEXCOM_UPLOAD"
        const val US_BASE = "https://share2.dexcom.com/ShareWebServices/Services/"
        const val NON_US_BASE = "https://shareous1.dexcom.com/ShareWebServices/Services/"
        /** xDrip ShareAuthenticationBody.applicationId. */
        const val APPLICATION_ID = "d89443d2-327c-4a6f-89e5-496bbb0317db"
        private const val NULL_SESSION = "00000000-0000-0000-0000-000000000000"
        private const val USER_AGENT = "CGM-Store-1.2/22 CFNetwork/711.5.6 Darwin/14.0.0"
        private val JSON = "application/json".toMediaType()

        /** xDrip ShareUploadPayload/Egv: "/Date(ms)/" com o ms truncado ao segundo, TA = -5. */
        fun payload(serial: String, readings: List<GlucoseReading>): String {
            val egvs = JSONArray()
            readings.forEach { r ->
                val date = "/Date(${(r.epochMs / 1000) * 1000})/"
                egvs.put(JSONObject().put("Trend", trendOrdinal(r.direction.ifBlank { r.arrow })).put("Value", Math.round(r.sgvMgDl).toInt())
                    .put("ST", date).put("DT", date))
            }
            return JSONObject().put("SN", serial).put("Egvs", egvs).put("TA", -5).toString()
        }

        /** xDrip ShareUploadableBg ordinais: 1 ↑↑ … 4 → … 7 ↓↓, 0 sem seta. */
        fun trendOrdinal(arrow: String): Int = when (arrow.trim()) {
            "↑↑", "DoubleUp" -> 1
            "↑", "SingleUp" -> 2
            "↗", "FortyFiveUp" -> 3
            "→", "Flat" -> 4
            "↘", "FortyFiveDown" -> 5
            "↓", "SingleDown" -> 6
            "↓↓", "DoubleDown" -> 7
            else -> 0
        }
    }
}

const val STATUS_SENT = "sent"
const val STATUS_INCOMPLETE = "incomplete"
const val STATUS_FAILED = "failed"
const val STATUS_BAD_LOGIN = "bad_login"

/**
 * Frase do estado guardado pelo envio. Até a 1.8.0 o texto pronto em português era gravado; ele
 * continua reconhecido para quem atualiza. Outro texto qualquer aparece como veio.
 */
@StringRes
fun dexcomStatusRes(code: String): Int? = when (code) {
    STATUS_SENT, "Enviado" -> R.string.dexcom_status_sent
    STATUS_INCOMPLETE, "Configuração incompleta (conta, senha e série do receptor)" -> R.string.dexcom_status_incomplete
    STATUS_FAILED -> R.string.dexcom_status_failed
    STATUS_BAD_LOGIN -> R.string.dexcom_status_bad_login
    else -> null
}
