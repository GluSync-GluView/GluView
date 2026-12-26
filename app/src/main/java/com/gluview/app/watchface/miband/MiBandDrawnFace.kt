package com.gluview.app.watchface.miband

import com.gluview.app.watchface.WatchFaceDesign
import com.gluview.app.watchface.WatchFaceJson
import com.gluview.app.watchface.WearableCatalog
import com.gluview.app.wearables.huami.HuamiLegacyModel
import org.json.JSONObject

/**
 * O visor desenhado que foi para a pulseira, guardado para ir de novo com cada leitura nova. Vale só para a pulseira
 * que o recebeu ([mac] e [model] escolhidos na hora do envio): noutra, o arquivo teria o formato errado.
 */
data class MiBandDrawnFace(val design: WatchFaceDesign, val mac: String, val model: String) {
    fun toJson(): String = JSONObject()
        .put("mac", mac).put("model", model)
        .put("wearable", design.wearable.id)
        .put("components", WatchFaceJson.encodeComponents(design.components)).toString()

    companion object {
        fun fromJson(json: String): MiBandDrawnFace? = runCatching {
            val o = JSONObject(json)
            val components = WatchFaceJson.decodeComponents(o.getString("components")).ifEmpty { return null }
            MiBandDrawnFace(
                WatchFaceDesign(wearable = WearableCatalog.find(o.getString("wearable")), components = components),
                o.getString("mac"), o.getString("model"))
        }.getOrNull()

        fun template(wearableId: String): MiBandTemplateSpec? = when (wearableId) {
            "mi_band_5" -> MiBandTemplateSpec.MI_BAND_5
            "mi_band_6" -> MiBandTemplateSpec.MI_BAND_6
            else -> null
        }

        fun profile(wearableId: String): HuamiProfile? = HuamiLegacyModel.fromId(wearableId)?.let(HuamiProfile::of)
    }
}
