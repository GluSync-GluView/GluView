package com.gluview.app.data.aaps.clientcontrol

import android.content.Context
import android.content.SharedPreferences
import com.gluview.app.data.datastore.OwnerItem
import com.gluview.app.data.datastore.OwnerMove
import com.gluview.app.data.datastore.SecurePrefs
import com.gluview.app.util.AppLogger
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import javax.inject.Inject
import javax.inject.Singleton

/** Plano 25, L1.10 — rotas do GluSync para o canal de clientes do AAPS (login normal do app). */
interface AapsClientApi {
    @GET("/api/glusync/v1/aaps/settings")
    suspend fun list(@Query("prefix") prefix: String, @Query("limit") limit: Int = 500): Response<ResponseBody>

    @GET("/api/glusync/v1/aaps/settings/{identifier}")
    suspend fun get(@Path("identifier") identifier: String): Response<ResponseBody>

    @PUT("/api/glusync/v1/aaps/settings/{identifier}")
    suspend fun put(@Path("identifier") identifier: String, @Body body: RequestBody): Response<ResponseBody>
}

/**
 * Plano 25, L1.10d — o pareamento do GluView com o AAPS, guardado cifrado (Android Keystore), à parte
 * dos ajustes normais: o segredo do HMAC é o que autoriza mandar registros ao AAPS.
 */
@Singleton
class AapsPairingStore @Inject constructor(@ApplicationContext private val context: Context) {
    data class Pairing(
        val clientId: String,
        val secret: ByteArray,
        val role: String?,
        val name: String?,
        val pairedAt: Long,
        val keyExchanged: Boolean
    ) {
        override fun toString(): String = "Pairing(clientId=$clientId, secret=****, role=$role, keyExchanged=$keyExchanged)"
    }

    private val prefs: SharedPreferences by lazy { SecurePrefs.open(context, "gluview_aaps_client") }

    fun current(): Pairing? = read("")
    fun save(p: Pairing) { prefs.edit().write("", p).apply() }
    /** Só o pareamento de agora: o contador nunca volta, e o de quem usava antes espera a resposta. */
    fun clear() { prefs.edit().write("", null).remove("sent").apply() }

    /** Troca de conta: um registro nunca pode ir para o AndroidAPS pareado por outra pessoa. */
    fun move(m: OwnerMove) {
        val (inUse, aside) = m.of(OwnerItem.AAPS, current(), read(ASIDE))
        prefs.edit().write("", inUse).write(ASIDE, aside).commit()
    }

    private fun read(prefix: String): Pairing? {
        val id = prefs.getString("${prefix}clientId", null) ?: return null
        val secret = prefs.getString("${prefix}secretHex", null) ?: return null
        return Pairing(id, AapsClientCrypto.hexToBytes(secret), prefs.getString("${prefix}role", null), prefs.getString("${prefix}name", null),
            prefs.getLong("${prefix}pairedAt", 0L), prefs.getBoolean("${prefix}keyExchanged", false))
    }

    private fun SharedPreferences.Editor.write(prefix: String, p: Pairing?) = apply {
        if (p == null) { listOf("clientId", "secretHex", "role", "name", "pairedAt", "keyExchanged").forEach { remove(prefix + it) }; return@apply }
        putString("${prefix}clientId", p.clientId).putString("${prefix}secretHex", AapsClientCrypto.bytesToHex(p.secret))
        putString("${prefix}role", p.role).putString("${prefix}name", p.name).putLong("${prefix}pairedAt", p.pairedAt)
        putBoolean("${prefix}keyExchanged", p.keyExchanged)
    }

    /**
     * Contador estritamente crescente (o AAPS recusa um contador já visto). Usa o relógio como piso:
     * nunca repete mesmo depois de reinstalar o app ou apagar os dados.
     */
    @Synchronized
    fun nextCounter(now: Long = System.currentTimeMillis()): Long {
        val next = maxOf(prefs.getLong("counter", 0L) + 1, now)
        prefs.edit().putLong("counter", next).commit()
        return next
    }

    fun markSent(uuid: String) {
        val set = sentUuids().toMutableSet().apply { add(uuid) }
        prefs.edit().putStringSet("sent", set.toList().takeLast(500).toSet()).apply()
    }

    fun wasSent(uuid: String): Boolean = uuid in sentUuids()
    private fun sentUuids(): Set<String> = prefs.getStringSet("sent", emptySet()) ?: emptySet()

    private companion object { const val ASIDE = "prev_owner_" }
}

/** O caminho até o AAPS pareado: o que a fila de envio ([AapsSendCoordinator]) usa. */
interface AapsRecordChannel {
    fun pairing(): AapsPairingStore.Pairing?
    fun wasSent(uuid: String): Boolean
    fun markSent(uuid: String)
    suspend fun prepareRecord(insulin: Double, carbs: Int, atMs: Long, notes: String): AapsClientService.SendResult
    suspend fun commit(bolusId: Long): AapsClientService.SendResult
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AapsRecordChannelModule {
    @Binds abstract fun bind(service: AapsClientService): AapsRecordChannel
}

/**
 * Plano 25, L1.10d/e — o GluView como cliente pareado do AAPS 4.0 ("Assistente de refeição").
 *
 * Tudo passa pela coleção settings do GluSync; o AAPS lê pelo WebSocket. O GluView NUNCA manda dose
 * para a bomba: só registros de carbo e insulina de caneta (`recordOnly`), e só depois que a pessoa
 * vê e confirma as linhas que o PRÓPRIO AAPS escreveu. Resposta que não chega a tempo = "não chegou
 * ao AAPS" (nunca supor que chegou).
 */
@Singleton
class AapsClientService @Inject constructor(
    retrofit: Retrofit,
    private val store: AapsPairingStore,
    private val logger: AppLogger
) : AapsRecordChannel {
    private val api = retrofit.create(AapsClientApi::class.java)
    private val json = "application/json; charset=utf-8".toMediaType()
    private val mutex = Mutex()

    sealed interface PairResult {
        data class Ok(val role: String?, val keyExchanged: Boolean) : PairResult
        data object WrongPin : PairResult
        data object Ambiguous : PairResult
        data object NoConnection : PairResult
    }

    sealed interface SendResult {
        data class Prepared(val bolusId: Long, val lines: List<String>) : SendResult
        data object Done : SendResult
        data class Refused(val reason: String?) : SendResult
        data object NoAnswer : SendResult
        data object NotPaired : SendResult
        data object NoConnection : SendResult
    }

    override fun pairing(): AapsPairingStore.Pairing? = store.current()
    fun forget() = store.clear()
    override fun wasSent(uuid: String) = store.wasSent(uuid)
    override fun markSent(uuid: String) = store.markSent(uuid)

    /** Pareia pelo PIN de 8 dígitos que o AAPS mostra em "Clientes autorizados". */
    suspend fun pair(pin: String, now: Long = System.currentTimeMillis()): PairResult = mutex.withLock {
        // Plano 24, P5: a "nuvem" da demonstração é falsa e nada sai do aparelho.
        if (!AapsClientControl.available) return PairResult.NoConnection
        val docs = listDocs(AapsClientProtocol.OFFER_PREFIX) ?: return PairResult.NoConnection
        // PBKDF2 com 200 000 iterações por oferta: fora da thread principal.
        val matches = withContext(Dispatchers.Default) {
            docs.mapNotNull { AapsClientProtocol.parseOffer(it) }.mapNotNull { AapsClientProtocol.openOffer(it, pin, now) }
        }
        val payload = when (matches.size) {
            0 -> return PairResult.WrongPin
            1 -> matches[0]
            else -> return PairResult.Ambiguous
        }
        var pairing = AapsPairingStore.Pairing(payload.clientId, AapsClientCrypto.hexToBytes(payload.secretHex),
            payload.role, payload.name, now, keyExchanged = false)
        store.save(pairing)

        // Olá com a troca de chave: o AAPS responde em aaps_clientcontrol_key_<clientId>.
        val kp = AapsClientCrypto.newKeyPair()
        if (!send(pairing.secret, AapsClientProtocol.TYPE_HELLO, AapsClientProtocol.helloPayload(kp.publicKey),
                AapsClientProtocol.helloIdentifier(pairing.clientId), wantsAck = false, ttlMs = 5 * 60_000L)) {
            store.clear()
            return PairResult.NoConnection
        }
        logger.usage(LOG, "Pareamento com o AndroidAPS: olá enviado", mapOf("papel" to (payload.role ?: "")))

        val answer = waitFor(AapsClientProtocol.keyIdentifier(pairing.clientId), KEY_WAIT_MS) { doc ->
            AapsClientProtocol.parseKeyExchange(doc)?.takeIf {
                it.clientPublicKey == kp.publicKey && AapsClientCrypto.verify(pairing.secret, it.canonicalString(), it.signature)
            }
        }
        if (answer != null) {
            val keys = AapsClientCrypto.deriveKeys(kp.privateKey, answer.masterPublicKey, pairing.secret,
                pairing.clientId, kp.publicKey, answer.masterPublicKey)
            // O AAPS aceita os dois segredos até a primeira mensagem com o novo: um ping confirma.
            val ack = roundTrip(keys.secret, pairing.clientId, AapsClientProtocol.TYPE_PING, AapsClientProtocol.pingPayload(), ACK_WAIT_MS)
            if (ack?.status == AapsClientProtocol.AckStatus.Ok.name) {
                pairing = pairing.copy(secret = keys.secret, keyExchanged = true)
                store.save(pairing)
                logger.usage(LOG, "Pareamento com o AndroidAPS: segredo trocado")
            }
        }
        PairResult.Ok(payload.role, pairing.keyExchanged)
    }

    /** Passo 1: o AAPS prepara o registro e devolve as linhas para a pessoa confirmar. */
    override suspend fun prepareRecord(insulin: Double, carbs: Int, atMs: Long, notes: String): SendResult = mutex.withLock {
        val p = store.current() ?: return SendResult.NotPaired
        val ack = roundTrip(p.secret, p.clientId, AapsClientProtocol.TYPE_BATCH_PREPARE,
            AapsClientProtocol.recordPayload(insulin, carbs, atMs, notes), ACK_WAIT_MS) ?: return SendResult.NoAnswer
        if (ack.status != AapsClientProtocol.AckStatus.Ok.name) return SendResult.Refused(ack.reason ?: ack.status)
        val preview = AapsClientProtocol.parsePreview(ack.payload) ?: return SendResult.Refused("sem prévia")
        SendResult.Prepared(preview.bolusId, preview.lines)
    }

    /** Passo 2: a pessoa confirmou — o AAPS grava o registro preparado (uma vez só). */
    override suspend fun commit(bolusId: Long): SendResult = mutex.withLock {
        val p = store.current() ?: return SendResult.NotPaired
        val ack = roundTrip(p.secret, p.clientId, AapsClientProtocol.TYPE_BOLUS_COMMIT,
            AapsClientProtocol.commitPayload(bolusId), ACK_WAIT_MS) ?: return SendResult.NoAnswer
        if (ack.status == AapsClientProtocol.AckStatus.Ok.name) SendResult.Done else SendResult.Refused(ack.reason ?: ack.status)
    }

    // ── Envio e espera da resposta ──

    /** Comando com resposta: espera o ack "Done" do MESMO contador, assinado com [secret]. */
    private suspend fun roundTrip(secret: ByteArray, clientId: String, type: String, payload: String, waitMs: Long): AapsClientProtocol.AckEnvelope? {
        val counter = store.nextCounter()
        val ok = send(secret, type, payload, AapsClientProtocol.commandIdentifier(type, clientId), wantsAck = true,
            ttlMs = waitMs, counter = counter)
        if (!ok) return null
        return waitFor(AapsClientProtocol.ackIdentifier(clientId), waitMs + 5_000L) { doc ->
            AapsClientProtocol.parseAck(doc)?.takeIf {
                it.commandCounter == counter && it.phase == AapsClientProtocol.AckPhase.Done.name &&
                    AapsClientProtocol.verifyAck(secret, it)
            }
        }
    }

    private suspend fun send(
        secret: ByteArray, type: String, payload: String, identifier: String, wantsAck: Boolean, ttlMs: Long,
        counter: Long = store.nextCounter()
    ): Boolean {
        val now = System.currentTimeMillis()
        val env = AapsClientProtocol.sign(secret, AapsClientProtocol.SignedEnvelope(
            clientId = store.current()?.clientId ?: return false, counter = counter, timestamp = now, type = type,
            payload = payload, signature = "", validUntil = now + ttlMs, wantsAck = wantsAck))
        return runCatching {
            api.put(identifier, AapsClientProtocol.document(env).toString().toRequestBody(json)).isSuccessful
        }.getOrElse { logger.usage(LOG, "Falha ao enviar ao AndroidAPS", mapOf("erro" to (it.message ?: ""))); false }
    }

    private suspend fun <T> waitFor(identifier: String, timeoutMs: Long, accept: (JSONObject) -> T?): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val doc = runCatching {
                val r = api.get(identifier)
                if (r.isSuccessful) r.body()?.string()?.let(::JSONObject) else null
            }.getOrNull()
            doc?.let(accept)?.let { return it }
            delay(POLL_MS)
        }
        return null
    }

    private suspend fun listDocs(prefix: String): List<JSONObject>? = runCatching {
        val r = api.list(prefix)
        if (!r.isSuccessful) return null
        val arr = JSONArray(r.body()?.string() ?: "[]")
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }.getOrNull()

    companion object {
        private const val LOG = "AAPS_CLIENT"
        private const val POLL_MS = 1_500L
        /** Validade do comando no AAPS e quanto o GluView espera a resposta. */
        const val ACK_WAIT_MS = 45_000L
        private const val KEY_WAIT_MS = 45_000L
    }
}
