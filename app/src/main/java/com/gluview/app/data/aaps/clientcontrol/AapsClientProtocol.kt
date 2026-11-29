package com.gluview.app.data.aaps.clientcontrol

import org.json.JSONArray
import org.json.JSONObject

/**
 * Plano 25, L1.10c — os formatos do canal de clientes do AndroidAPS 4.0 (`core/nssdk/.../localmodel/
 * clientcontrol/` e `plugins/sync/.../nsclientV3/clientcontrol/ClientControlPublisher.kt`).
 *
 * Tudo passa por documentos da coleção "settings" do Nightscout (no GluSync, a rota
 * `/api/glusync/v1/aaps/settings`). O GluView é um cliente com papel "Assistente de refeição": manda
 * só o "olá" do pareamento e REGISTROS de carbo/insulina (`recordOnly = true`) — nunca uma dose para
 * a bomba aplicar. Puro (org.json) e testável.
 */
object AapsClientProtocol {
    const val PREFIX = "aaps_clientcontrol_"
    const val OFFER_PREFIX = "${PREFIX}offer_"
    const val HELLO_PREFIX = "${PREFIX}hello_"
    const val CMD_PREFIX = "${PREFIX}cmd_"
    const val ACK_PREFIX = "${PREFIX}ack_"
    const val KEY_PREFIX = "${PREFIX}key_"

    /** `date` fixo do documento: o Nightscout não deixa mudar o `date` num PUT seguinte. */
    const val DOC_DATE = 946_684_800_001L
    const val SCHEMA_VERSION = 1

    const val TYPE_HELLO = "hello"
    const val TYPE_PING = "ping"
    const val TYPE_BATCH_PREPARE = "batch_prepare"
    const val TYPE_BOLUS_COMMIT = "bolus_commit"

    fun helloIdentifier(clientId: String) = HELLO_PREFIX + clientId
    fun commandIdentifier(type: String, clientId: String) = "$CMD_PREFIX${type}_$clientId"
    fun ackIdentifier(clientId: String) = ACK_PREFIX + clientId
    fun keyIdentifier(clientId: String) = KEY_PREFIX + clientId

    // ── Envelope que o cliente assina ──

    data class SignedEnvelope(
        val clientId: String,
        val counter: Long,
        val timestamp: Long,
        val type: String,
        val payload: String,
        val signature: String,
        val validUntil: Long = Long.MAX_VALUE,
        val wantsAck: Boolean = false
    ) {
        /** Entrada do HMAC: contrato de fio do AAPS, não mudar. */
        fun canonicalString(): String = "$clientId|$counter|$timestamp|$validUntil|$wantsAck|$type|$payload"

        fun toJson(): JSONObject = JSONObject()
            .put("clientId", clientId).put("counter", counter).put("timestamp", timestamp).put("type", type)
            .put("payload", payload).put("signature", signature).put("validUntil", validUntil).put("wantsAck", wantsAck)
    }

    fun sign(secret: ByteArray, draft: SignedEnvelope): SignedEnvelope =
        draft.copy(signature = AapsClientCrypto.sign(secret, draft.canonicalString()))

    /** O documento que vai para a coleção settings. */
    fun document(envelope: SignedEnvelope): JSONObject = JSONObject()
        .put("date", DOC_DATE).put("utcOffset", 0).put("app", "GluView").put("schemaVersion", SCHEMA_VERSION)
        .put("envelope", envelope.toJson())

    // ── Mensagens (o "payload" assinado; o discriminador é o campo "type") ──

    fun helloPayload(publicKey: String?): String = JSONObject().put("type", TYPE_HELLO).put("protocolVersion", 1)
        .apply { if (publicKey != null) put("publicKey", publicKey) }.toString()

    fun pingPayload(): String = JSONObject().put("type", TYPE_PING).toString()

    /**
     * Um registro do diário para o AAPS: ação "bolus" com `recordOnly = true` (o AAPS guarda, a bomba
     * não aplica). Carbo sozinho vai com insulina 0; insulina de caneta com carbo 0.
     */
    fun recordPayload(insulin: Double, carbs: Int, timestampMs: Long, notes: String): String {
        require(insulin >= 0.0 && carbs >= 0 && (insulin > 0.0 || carbs > 0)) { "registro vazio" }
        val action = JSONObject()
            .put("type", "bolus").put("insulin", insulin).put("carbs", carbs)
            .put("recordOnly", true).put("timestamp", timestampMs).put("notes", notes)
        return JSONObject().put("type", TYPE_BATCH_PREPARE).put("actions", JSONArray().put(action)).toString()
    }

    fun commitPayload(bolusId: Long): String =
        JSONObject().put("type", TYPE_BOLUS_COMMIT).put("bolusId", bolusId).put("asAdvisor", false).put("correctionU", 0.0).toString()

    // ── Oferta de pareamento (PIN) ──

    data class PairingOffer(val clientId: String, val expiresAt: Long, val saltB64: String, val ivB64: String, val wrappedB64: String)

    data class PairingPayload(
        val masterInstallId: String,
        val clientId: String,
        val secretHex: String,
        val expiresAt: Long,
        val role: String?,
        val name: String?
    ) {
        override fun toString(): String = "PairingPayload(clientId=$clientId, secretHex=****, expiresAt=$expiresAt, role=$role)"
    }

    fun parseOffer(doc: JSONObject): PairingOffer? {
        val o = doc.optJSONObject("offer") ?: return null
        return PairingOffer(
            clientId = o.optString("clientId").takeIf { it.isNotBlank() } ?: return null,
            expiresAt = o.optLong("expiresAt"),
            saltB64 = o.optString("kdfSaltB64").takeIf { it.isNotBlank() } ?: return null,
            ivB64 = o.optString("ivB64").takeIf { it.isNotBlank() } ?: return null,
            wrappedB64 = o.optString("wrappedB64").takeIf { it.isNotBlank() } ?: return null
        )
    }

    /** Abre a oferta com o PIN; null = PIN errado, vencida ou malformada. */
    fun openOffer(offer: PairingOffer, pin: String, now: Long): PairingPayload? {
        if (offer.expiresAt in 1 until now) return null
        val plain = runCatching {
            AapsClientCrypto.unwrap(AapsClientCrypto.unb64(offer.wrappedB64), pin, AapsClientCrypto.unb64(offer.saltB64), AapsClientCrypto.unb64(offer.ivB64))
        }.getOrNull() ?: return null
        val j = runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() ?: return null
        val p = PairingPayload(
            masterInstallId = j.optString("masterInstallId"),
            clientId = j.optString("clientId").takeIf { it.isNotBlank() } ?: return null,
            secretHex = j.optString("secretHex").takeIf { it.length == 64 } ?: return null,
            expiresAt = j.optLong("expiresAt"),
            // O AAPS grava nulos explícitos (encodeDefaults); optString devolveria a palavra "null".
            role = if (j.isNull("role")) null else j.optString("role").takeIf { it.isNotBlank() },
            name = if (j.isNull("name")) null else j.optString("name").takeIf { it.isNotBlank() }
        )
        // A oferta diz de quem é: a de outro cliente não serve, mesmo abrindo.
        return p.takeIf { it.clientId == offer.clientId && (it.expiresAt == 0L || it.expiresAt >= now) }
    }

    // ── Resposta do AAPS (ack) ──

    enum class AckPhase { Executing, Done, Delivery }
    enum class AckStatus { Pending, Ok, Failed, Expired }

    data class AckEnvelope(
        val clientId: String,
        val commandCounter: Long,
        val phase: String,
        val status: String,
        val reason: String?,
        val payload: String?,
        val timestamp: Long,
        val signature: String
    ) {
        /** Entrada do HMAC: contrato de fio do AAPS (nulo e vazio viram ""). */
        fun canonicalString(): String = "$clientId|$commandCounter|$phase|$status|${reason ?: ""}|${payload ?: ""}|$timestamp"
    }

    fun parseAck(doc: JSONObject): AckEnvelope? {
        // ClientControlReceiver.writeAck grava em "ack".
        val a = doc.optJSONObject("ack") ?: return null
        return AckEnvelope(
            clientId = a.optString("clientId"),
            commandCounter = a.optLong("commandCounter", -1),
            phase = a.optString("phase"),
            status = a.optString("status"),
            reason = if (a.isNull("reason")) null else a.optString("reason"),
            payload = if (a.isNull("payload")) null else a.optString("payload"),
            timestamp = a.optLong("timestamp"),
            signature = a.optString("signature")
        ).takeIf { it.clientId.isNotBlank() && it.signature.isNotBlank() }
    }

    fun verifyAck(secret: ByteArray, ack: AckEnvelope): Boolean = AapsClientCrypto.verify(secret, ack.canonicalString(), ack.signature)

    /** O que o AAPS preparou para confirmar: id da confirmação e as linhas que ele escreveu. */
    data class Preview(val bolusId: Long, val lines: List<String>)

    fun parsePreview(payload: String?): Preview? {
        val j = runCatching { JSONObject(payload ?: return null) }.getOrNull() ?: return null
        val id = j.optLong("bolusId", -1).takeIf { it >= 0 } ?: return null
        val arr = j.optJSONArray("lines") ?: JSONArray()
        return Preview(id, (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("text")?.takeIf { t -> t.isNotBlank() } })
    }

    // ── Resposta da troca de chave ──

    data class KeyExchangeEnvelope(
        val clientId: String,
        val clientPublicKey: String,
        val masterPublicKey: String,
        val tokenIv: String?,
        val token: String?,
        val timestamp: Long,
        val signature: String
    ) {
        fun canonicalString(): String = "$clientId|$clientPublicKey|$masterPublicKey|${tokenIv ?: ""}|${token ?: ""}|$timestamp"
    }

    fun parseKeyExchange(doc: JSONObject): KeyExchangeEnvelope? {
        // ClientControlReceiver.answerKeyExchange grava em "key".
        val k = doc.optJSONObject("key") ?: return null
        return KeyExchangeEnvelope(
            clientId = k.optString("clientId"),
            clientPublicKey = k.optString("clientPublicKey"),
            masterPublicKey = k.optString("masterPublicKey"),
            tokenIv = if (k.isNull("tokenIv")) null else k.optString("tokenIv").ifBlank { null },
            token = if (k.isNull("token")) null else k.optString("token").ifBlank { null },
            timestamp = k.optLong("timestamp"),
            signature = k.optString("signature")
        ).takeIf { it.clientId.isNotBlank() && it.masterPublicKey.isNotBlank() && it.signature.isNotBlank() }
    }
}
