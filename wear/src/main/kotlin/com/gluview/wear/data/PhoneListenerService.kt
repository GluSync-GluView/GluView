package com.gluview.wear.data

import android.util.Log
import com.gluview.wear.contract.FaceAck
import com.gluview.wear.contract.WatchFaceSnapshot
import com.gluview.wear.watchface.FacePusher
import com.gluview.wear.contract.WearPaths
import com.gluview.wear.contract.WearToken
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Recebe do celular (Fase 5): a leitura em [WearPaths.READING] (DataItem com o mapa do contrato e o
 * PNG do minigráfico como Asset) e o token em [WearPaths.TOKEN] (mensagem).
 *
 * O Google Play Services chama isto numa thread de fundo e só segura o processo até o método
 * voltar, por isso o `runBlocking` curto para baixar o Asset.
 */
class PhoneListenerService : WearableListenerService() {
    private val tag = "GluViewWear"

    override fun onDataChanged(events: DataEventBuffer) {
        // Plano 17, Fase 4 — resumo do dia, próximo lembrete, avisos e cadastros do celular.
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == WearPaths.DAY_INFO }
            .forEach { event ->
                com.gluview.wear.contract.WearDayInfo.fromMap(DataMapItem.fromDataItem(event.dataItem).dataMap.toPlainMap())
                    ?.let { DiaryStore.saveDay(this, it) }
            }
        // Antes da leitura: ela já deve contar com os limites e a soneca mais novos.
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == WearPaths.ALARM_CONFIG }
            .forEach { event ->
                com.gluview.wear.contract.WearAlarmConfig.fromMap(DataMapItem.fromDataItem(event.dataItem).dataMap.toPlainMap())
                    ?.let { WatchAlarms.onConfig(this, it) } ?: Log.w(tag, "Avisos próprios: configuração recusada")
            }
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == WearPaths.WATCHFACE }
            .forEach { event -> installFace(DataMapItem.fromDataItem(event.dataItem).dataMap, event.dataItem.uri.host) }
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == WearPaths.READING }
            .forEach { event ->
                val dataMap = DataMapItem.fromDataItem(event.dataItem).dataMap
                val snapshot = WatchFaceSnapshot.fromMap(dataMap.toPlainMap())
                if (snapshot == null) {
                    // Formato inválido ou de versão futura: não mostra nada em vez de mostrar errado.
                    Log.w(tag, "Leitura recusada (formato inválido)")
                    return@forEach
                }
                val graph = dataMap.getAsset(WearPaths.ASSET_GRAPH)?.let { readAsset(it) }
                SnapshotStore.save(this, snapshot, graph)
                WatchAlarms.onPhoneReading(this, snapshot)
                Log.i(tag, "Leitura recebida: ${snapshot.sgvMgdl} medida em ${snapshot.measuredAtMs}")
            }
    }

    override fun onMessageReceived(event: MessageEvent) {
        // Plano 21, F7.1 — alerta com a vibração escolhida no celular.
        if (event.path == WearPaths.ALERT) {
            com.gluview.wear.contract.WearAlert.decode(event.data)?.let {
                AlertNotifier.show(this, it)
                WatchAlarms.onPhoneAlerted(this, it.kind)
            }
                ?: Log.w(tag, "Alerta recusado (formato inválido)")
            return
        }
        if (event.path == WearPaths.PHONE_ALERTED) {
            WatchAlarms.onPhoneAlerted(this, event.data.toString(Charsets.UTF_8))
            return
        }
        if (event.path == WearPaths.DIARY_ACK) {
            DiaryStore.acked(this, event.data.toString(Charsets.UTF_8))
            return
        }
        if (event.path != WearPaths.TOKEN) return
        val token = WearToken.decode(event.data) ?: return
        if (token.accessToken.isBlank()) TokenStore.clear(this) else {
            TokenStore.save(this, token)
            AlarmStore.update(this) { it.copy(credentialWarned = false) }
            AlertNotifier.cancel(this, AlertNotifier.ID_ACCESS)
        }
        CloudFetchWorker.schedule(this)
    }

    /**
     * Plano 16, W3: visor personalizado vindo do celular (APK já validado + token). Instala pelo
     * Watch Face Push e responde ao celular que mandou em [WearPaths.WATCHFACE_ACK].
     */
    private fun installFace(dataMap: DataMap, sourceNode: String?) {
        val ack = runCatching {
            val token = dataMap.getString(WearPaths.K_FACE_TOKEN).orEmpty()
            val bytes = dataMap.getAsset(WearPaths.ASSET_FACE)?.let { readAsset(it) }
            if (bytes == null || token.isBlank()) FaceAck.Failed("visor incompleto")
            else {
                val apk = java.io.File(filesDir, "visor.apk").apply { writeBytes(bytes) }
                runBlocking { FacePusher.install(this@PhoneListenerService, apk, token) }
            }
        }.getOrElse { FaceAck.Failed(it.message ?: it::class.java.simpleName) }
        Log.i(tag, "Visor recebido do celular -> $ack")
        if (sourceNode != null) runCatching {
            runBlocking {
                withTimeoutOrNull(10_000) {
                    Wearable.getMessageClient(this@PhoneListenerService)
                        .sendMessage(sourceNode, WearPaths.WATCHFACE_ACK, FaceAck.encode(ack)).await()
                }
            }
        }
    }

    private fun readAsset(asset: Asset): ByteArray? = runCatching {
        runBlocking {
            withTimeoutOrNull(10_000) {
                Wearable.getDataClient(this@PhoneListenerService).getFdForAsset(asset).await()
                    .inputStream.use { it.readBytes() }
            }
        }
    }.getOrNull()
}

/** DataMap → mapa simples com os tipos que o contrato usa (Int, Long, Boolean, String). */
internal fun DataMap.toPlainMap(): Map<String, Any?> = keySet().associateWith { key ->
    @Suppress("DEPRECATION")
    when (val v = get<Any?>(key)) {
        is Int, is Long, is Boolean, is String -> v
        else -> null
    }
}
