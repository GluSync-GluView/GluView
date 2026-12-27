package com.gluview.app.data.aaps

import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.diary.InsulinKind
import com.gluview.app.data.local.entity.EventLogEntity
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import kotlin.math.abs

/**
 * Plano 25, L1.5 — bolus e carboidrato que o AndroidAPS manda aos apps do celular pelo plugin de
 * sincronização "xDrip+" (`plugins/sync/.../xdrip/XdripPlugin.kt`, AAPS 4.0.0): broadcast com o
 * campo `treatments` (um JSON array), na ação `info.nightscout.client.NEW_FOOD` (e, em versões
 * antigas, `NEW_TREATMENT`).
 *
 * O que entra no diário (só leitura, nunca vai à nuvem pelo GluView — o AAPS já sobe o dele):
 * - bolus normal (`isSMB` presente; tipo diferente de PRIMING e SMB);
 * - carboidrato (`carbs` sem `insulin` e sem `bolusCalculatorResult`).
 * Ficam de fora: SMB (um a cada 5 min encheria o diário; aparece no IOB do cartão), preenchimento
 * da cânula (PRIMING não vai para o corpo), basal temporária, alvos e o resto.
 *
 * Puro e testável.
 */
object AapsTreatments {
    const val ACTION_NEW_FOOD = "info.nightscout.client.NEW_FOOD"
    const val ACTION_NEW_TREATMENT = "info.nightscout.client.NEW_TREATMENT"
    const val EXTRA_TREATMENTS = "treatments"
    const val UUID_PREFIX = "aaps-"

    /** Mais que isto não é bolus nem refeição de verdade: é erro ou outro app se passando pelo AAPS. */
    const val MAX_UNITS = 100.0
    const val MAX_CARBS_G = 500.0
    private const val FUTURE_MS = 5 * 60_000L
    /** O AAPS deixa marcar o carboidrato para depois do bolus, e manda uma vez só. */
    private const val FUTURE_CARBS_MS = 12 * 3_600_000L
    private const val OLDEST_MS = 90 * 86_400_000L

    enum class Kind { BOLUS, CARBS }

    data class Item(
        val kind: Kind,
        val atMs: Long,
        val amount: Double,
        val valid: Boolean,
        /** `_id` no AAPS = id no Nightscout/GluSync; num registro que veio do GluView é o uuid dele. */
        val nsId: String?
    ) {
        /** Estável mesmo quando o AAPS manda de novo já com o `_id` da nuvem. */
        val uuid: String get() = UUID_PREFIX + (if (kind == Kind.BOLUS) "bolus-" else "carbs-") + atMs
    }

    /** O que tem hora e quantidade possíveis. O resto não entra no diário. */
    fun plausible(items: List<Item>, nowMs: Long): List<Item> = items.filter {
        it.atMs in (nowMs - OLDEST_MS)..(nowMs + (if (it.kind == Kind.BOLUS) FUTURE_MS else FUTURE_CARBS_MS)) &&
            it.amount <= (if (it.kind == Kind.BOLUS) MAX_UNITS else MAX_CARBS_G)
    }

    /** Chegou algum tratamento, mesmo dos que não vão para o diário. */
    fun hasAny(raw: String?): Boolean =
        !raw.isNullOrBlank() && (runCatching { JSONArray(raw) }.getOrNull()?.length() ?: 0) > 0

    fun parse(raw: String?): List<Item> {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::item) }
    }

    private fun item(o: JSONObject): Item? {
        val at = o.optLong("date").takeIf { it > 0 }
            ?: runCatching { Instant.parse(o.optString("created_at")).toEpochMilli() }.getOrNull()
            ?: return null
        val valid = o.optBoolean("isValid", true)
        val nsId = o.optString("_id").takeIf { it.isNotBlank() }
        return when {
            o.has("isSMB") && o.has("insulin") -> {
                val type = o.optString("type")
                if (o.optBoolean("isSMB") || type == "SMB" || type == "PRIMING") return null
                val u = o.optDouble("insulin").takeIf { !it.isNaN() && it > 0 } ?: return null
                Item(Kind.BOLUS, at, u, valid, nsId)
            }
            o.has("carbs") && !o.has("insulin") && !o.has("bolusCalculatorResult") -> {
                val g = o.optDouble("carbs").takeIf { !it.isNaN() && it > 0 } ?: return null
                Item(Kind.CARBS, at, g, valid, nsId)
            }
            else -> null
        }
    }

    fun diaryType(kind: Kind): String = if (kind == Kind.BOLUS) DiaryType.INSULIN.key else DiaryType.MEAL.key

    /**
     * O registro do próprio GluView que foi ao AAPS e voltou, ou null. Casa pelo `_id` (o AAPS guarda o
     * `identifier` do GluView, que é o uuid do registro) ou, sem `_id`, pelo mesmo tipo, hora (±1 s) e valor.
     */
    fun echoOf(item: Item, byUuid: EventLogEntity?, nearby: List<EventLogEntity>): EventLogEntity? {
        if (byUuid != null && byUuid.source != EventLogEntity.SOURCE_AAPS) return byUuid
        // O AAPS só guarda gramas inteiras: 12,5 g vão como 13 g e voltavam como outra refeição.
        val slack = if (item.kind == Kind.CARBS) 0.501 else 0.01
        return nearby.firstOrNull {
            it.source != EventLogEntity.SOURCE_AAPS && it.type == diaryType(item.kind) &&
                abs(it.occurredAt - item.atMs) <= 1_000L && abs(it.value - item.amount) < slack &&
                (item.kind == Kind.CARBS || InsulinKind.of(it.subtype) == InsulinKind.RAPID)
        }
    }

    fun toEntry(item: Item, owner: String, now: Long): EventLogEntity = EventLogEntity(
        occurredAt = item.atMs,
        type = diaryType(item.kind),
        value = item.amount,
        uuid = item.uuid,
        subtype = if (item.kind == Kind.BOLUS) InsulinKind.RAPID.key else "",
        // A etiqueta "AndroidAPS" do diário já diz de onde veio (source); o nome fica vazio.
        source = EventLogEntity.SOURCE_AAPS,
        ownerEmail = owner,
        updatedAt = now,
        dirty = false
    )
}
