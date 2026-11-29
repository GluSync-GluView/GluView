package com.gluview.app.data.aaps.clientcontrol

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plano 25, L1.10c — formatos do canal de clientes do AAPS 4.0 (contrato de fio). */
class AapsClientProtocolTest {
    private val secret = ByteArray(32) { it.toByte() }
    private val now = 1_800_000_000_000L

    @Test fun identifiers_follow_aaps() {
        assertEquals("aaps_clientcontrol_hello_c1", AapsClientProtocol.helloIdentifier("c1"))
        assertEquals("aaps_clientcontrol_cmd_batch_prepare_c1", AapsClientProtocol.commandIdentifier("batch_prepare", "c1"))
        assertEquals("aaps_clientcontrol_ack_c1", AapsClientProtocol.ackIdentifier("c1"))
    }

    @Test fun envelope_canonical_string_and_signature() {
        val env = AapsClientProtocol.sign(secret, AapsClientProtocol.SignedEnvelope(
            clientId = "c1", counter = 7, timestamp = now, type = "ping", payload = """{"type":"ping"}""",
            signature = "", validUntil = now + 8_000, wantsAck = true))
        assertEquals("c1|7|$now|${now + 8_000}|true|ping|{\"type\":\"ping\"}", env.canonicalString())
        assertEquals(AapsClientCrypto.sign(secret, env.canonicalString()), env.signature)
        val doc = AapsClientProtocol.document(env)
        assertEquals(946_684_800_001L, doc.getLong("date"))
        assertEquals(7L, doc.getJSONObject("envelope").getLong("counter"))
        assertTrue(doc.getJSONObject("envelope").getBoolean("wantsAck"))
    }

    @Test fun record_payload_is_record_only_and_never_empty() {
        val p = JSONObject(AapsClientProtocol.recordPayload(insulin = 4.5, carbs = 0, timestampMs = now, notes = "caneta"))
        assertEquals("batch_prepare", p.getString("type"))
        val a = p.getJSONArray("actions").getJSONObject(0)
        assertEquals("bolus", a.getString("type"))
        assertTrue(a.getBoolean("recordOnly"))
        assertEquals(4.5, a.getDouble("insulin"), 1e-9)
        assertEquals(now, a.getLong("timestamp"))
        val carbs = JSONObject(AapsClientProtocol.recordPayload(0.0, 30, now, "")).getJSONArray("actions").getJSONObject(0)
        assertEquals(30, carbs.getInt("carbs"))
        assertTrue(runCatching { AapsClientProtocol.recordPayload(0.0, 0, now, "") }.isFailure)
        assertTrue(runCatching { AapsClientProtocol.recordPayload(-1.0, 10, now, "") }.isFailure)
    }

    @Test fun hello_carries_the_public_key_when_given() {
        assertEquals("hello", JSONObject(AapsClientProtocol.helloPayload(null)).getString("type"))
        assertEquals("PUB", JSONObject(AapsClientProtocol.helloPayload("PUB")).getString("publicKey"))
        assertFalse(JSONObject(AapsClientProtocol.helloPayload(null)).has("publicKey"))
    }

    /** A oferta como o PairingOfferPublisher do AAPS grava (JSON com nulos explícitos). */
    private fun offerDoc(pin: String, clientId: String = "c1", role: String? = "MealAssistant", expiresAt: Long = now + 600_000): JSONObject {
        val payload = JSONObject().put("v", 1).put("masterInstallId", "m1").put("clientId", clientId)
            .put("secretHex", AapsClientCrypto.bytesToHex(secret)).put("expiresAt", expiresAt)
            .put("role", role ?: JSONObject.NULL).put("name", JSONObject.NULL)
        val salt = ByteArray(16) { 1 }; val iv = ByteArray(12) { 2 }
        val wrapped = AapsClientCrypto.wrap(payload.toString().toByteArray(), pin, salt, iv)
        return JSONObject().put("date", 946_684_800_001L).put("offer", JSONObject()
            .put("schemaVersion", 1).put("clientId", clientId).put("expiresAt", expiresAt)
            .put("kdfSaltB64", AapsClientCrypto.b64(salt)).put("ivB64", AapsClientCrypto.b64(iv))
            .put("wrappedB64", AapsClientCrypto.b64(wrapped)))
    }

    @Test fun offer_opens_with_the_pin_and_reads_nulls_as_null() {
        val offer = AapsClientProtocol.parseOffer(offerDoc("12345678", role = null))!!
        val p = AapsClientProtocol.openOffer(offer, "12345678", now)!!
        assertEquals("c1", p.clientId)
        assertEquals(AapsClientCrypto.bytesToHex(secret), p.secretHex)
        assertNull(p.role)
        assertNull(p.name)
        assertNull(AapsClientProtocol.openOffer(offer, "87654321", now))
    }

    @Test fun expired_offer_is_refused() {
        val offer = AapsClientProtocol.parseOffer(offerDoc("12345678", expiresAt = now - 1))!!
        assertNull(AapsClientProtocol.openOffer(offer, "12345678", now))
    }

    /** O ack como o ClientControlReceiver.writeAck grava ("ack", nulos omitidos). */
    @Test fun ack_verifies_and_preview_is_read() {
        val payload = """{"bolusId":42,"lines":[{"role":"CARBS","text":"Carboidratos: 30 g"}]}"""
        val canonical = "c1|7|Done|Ok||$payload|$now"
        val doc = JSONObject().put("ack", JSONObject().put("clientId", "c1").put("commandCounter", 7).put("phase", "Done")
            .put("status", "Ok").put("payload", payload).put("timestamp", now).put("signature", AapsClientCrypto.sign(secret, canonical)))
        val ack = AapsClientProtocol.parseAck(doc)!!
        assertNull(ack.reason)
        assertTrue(AapsClientProtocol.verifyAck(secret, ack))
        assertFalse(AapsClientProtocol.verifyAck(ByteArray(32), ack))
        val preview = AapsClientProtocol.parsePreview(ack.payload)!!
        assertEquals(42L, preview.bolusId)
        assertEquals(listOf("Carboidratos: 30 g"), preview.lines)
        // Um "Ok" forjado (outro status com a mesma assinatura) não passa.
        assertFalse(AapsClientProtocol.verifyAck(secret, ack.copy(status = "Failed")))
    }

    @Test fun key_exchange_answer_is_read_from_key() {
        val doc = JSONObject().put("key", JSONObject().put("clientId", "c1").put("clientPublicKey", "CPK")
            .put("masterPublicKey", "MPK").put("timestamp", now).put("signature", "ab"))
        val k = AapsClientProtocol.parseKeyExchange(doc)!!
        assertNull(k.token)
        assertEquals("c1|CPK|MPK|||$now", k.canonicalString())
        assertNotNull(AapsClientProtocol.parseKeyExchange(doc))
        assertNull(AapsClientProtocol.parseKeyExchange(JSONObject().put("ack", JSONObject())))
    }
}
