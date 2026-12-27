package com.gluview.wear.data

import android.net.Uri
import android.util.Log
import com.gluview.wear.contract.FaceAck
import com.gluview.wear.contract.WatchFaceSnapshot
import com.gluview.wear.watchface.FacePusher
import com.gluview.wear.contract.WearOwner
import com.gluview.wear.contract.WearPaths
import com.gluview.wear.contract.WearToken
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Recebe do celular (Fase 5): a leitura em [WearPaths.READING] (DataItem com o mapa do contrato e o
 * PNG do minigráfico como Asset), o token em [WearPaths.TOKEN] (mensagem) e de quem são esses dados em
 * [WearPaths.ACCOUNT].
 *
 * O Google Play Services chama isto numa thread de fundo e só segura o processo até o método
 * voltar, por isso o `runBlocking` curto para baixar o Asset.
 */
class PhoneListenerService : WearableListenerService() {
    private val tag = "GluViewWear"

    override fun onDataChanged(events: DataEventBuffer) {
        // Primeiro de tudo: de quem são os dados. O que vier abaixo de outra conta ou pessoa é recusado.
        val changed = events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == WearPaths.ACCOUNT }
            .mapNotNull { WearOwner.parse(DataMapItem.fromDataItem(it.dataItem).dataMap.toPlainMap()[WearOwner.KEY]) }
            .lastOrNull()?.let { WatchOwner.set(this, it) } == true
        // Plano 17, Fase 4 — resumo do dia, próximo lembrete, avisos e cadastros do celular.
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == WearPaths.DAY_INFO }
            .forEach { onDay(it.dataItem) }
        // Antes da leitura: ela já deve contar com os limites e a soneca mais novos.
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == WearPaths.ALARM_CONFIG }
            .forEach { event ->
                com.gluview.wear.contract.WearAlarmConfig.fromMap(DataMapItem.fromDataItem(event.dataItem).dataMap.toPlainMap())
                    ?.let { WatchAlarms.onConfig(this, it) } ?: Log.w(tag, "Avisos próprios: configuração recusada")
            }
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == WearPaths.WATCHFACE }
            .forEach { event -> installFace(DataMapItem.fromDataItem(event.dataItem).dataMap, event.dataItem.uri.host) }
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path == WearPaths.READING }
            .forEach { onReading(it.dataItem) }
        // Plano 17, F4.2 — o celular tirou o registro da fila (gravou) ou respondeu que não vai gravar.
        events.filter { it.type == DataEvent.TYPE_CHANGED && it.dataItem.uri.path?.startsWith("${WearPaths.DIARY_REFUSED}/") == true }
            .forEach { event ->
                val map = DataMapItem.fromDataItem(event.dataItem).dataMap.toPlainMap()
                DiaryStore.refused(this, event.dataItem.uri.lastPathSegment.orEmpty(), com.gluview.wear.contract.WearDiaryEntry.fromMap(map))
            }
        events.filter { it.type == DataEvent.TYPE_DELETED && it.dataItem.uri.path?.startsWith("${WearPaths.DIARY_ENTRY}/") == true }
            .forEach { DiaryStore.acked(this, it.dataItem.uri.lastPathSegment.orEmpty()) }
        // Também com o app do relógio recém-instalado: o resumo já está no Data Layer e o celular só repete o que muda.
        if (changed || DiaryStore.loadDay(this) == null) recoverOwned()
        // O celular está falando com o relógio: boa hora de pôr na fila o registro que não entrou nela.
        if (DiaryStore.pending(this).value.any { !it.refused && !it.queued }) runCatching {
            runBlocking { withTimeoutOrNull(15_000) { DiaryStore.reconcile(this@PhoneListenerService) } }
        }
    }

    private fun onDay(item: DataItem) {
        com.gluview.wear.contract.WearDayInfo.fromMap(DataMapItem.fromDataItem(item).dataMap.toPlainMap())
            ?.let { DiaryStore.saveDay(this, it) }
    }

    private fun onReading(item: DataItem) {
        val dataMap = DataMapItem.fromDataItem(item).dataMap
        val snapshot = WatchFaceSnapshot.fromMap(dataMap.toPlainMap())
        if (snapshot == null) {
            // Formato inválido ou de versão futura: não mostra nada em vez de mostrar errado.
            Log.w(tag, "Leitura recusada (formato inválido)")
            return
        }
        val graph = dataMap.getAsset(WearPaths.ASSET_GRAPH)?.let { readAsset(it) }
        if (!SnapshotStore.save(this, snapshot, graph)) {
            Log.i(tag, "Leitura recusada: é de outra conta ou pessoa")
            return
        }
        Log.i(tag, "Leitura recebida: ${snapshot.sgvMgdl} medida em ${snapshot.measuredAtMs}")
        // Chegou atrasada e a da nuvem, mais nova, ficou: os avisos sobre a mais nova continuam valendo.
        if (SnapshotStore.load(this)?.measuredAtMs != snapshot.measuredAtMs) return
        WatchAlarms.onPhoneReading(this, snapshot)
    }

    /**
     * O Data Layer não garante a ordem: a leitura e o resumo da conta nova podem ter chegado antes do aviso de
     * que a conta mudou, e foram recusados. Eles continuam guardados lá; lê de novo os que são da conta de agora.
     */
    private fun recoverOwned() {
        val owner = WatchOwner.current(this)
        fun mine(path: String, use: (DataItem) -> Unit) = runCatching {
            val uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).path(path).build()
            val items = runBlocking { withTimeoutOrNull(5_000) { Wearable.getDataClient(this@PhoneListenerService).getDataItems(uri).await() } }
                ?: return@runCatching
            try {
                items.filter { owner == null || WearOwner.parse(DataMapItem.fromDataItem(it).dataMap.toPlainMap()[WearOwner.KEY]) == owner }.forEach(use)
            } finally { items.release() }
        }.onFailure { Log.i(tag, "Não releu $path: ${it.message}") }
        if (SnapshotStore.load(this) == null) mine(WearPaths.READING, ::onReading)
        if (DiaryStore.loadDay(this) == null) mine(WearPaths.DAY_INFO, ::onDay)
    }

    override fun onMessageReceived(event: MessageEvent) {
        // Plano 21, F7.1 — alerta com a vibração escolhida no celular.
        if (event.path == WearPaths.ALERT) {
            com.gluview.wear.contract.WearAlert.decode(event.data)?.let {
                AlertNotifier.show(this, it)
                WatchAlarms.onPhoneAlerted(this, it.kind, shown = true)
                runCatching {
                    runBlocking {
                        withTimeoutOrNull(10_000) {
                            Wearable.getMessageClient(this@PhoneListenerService)
                                .sendMessage(event.sourceNodeId, WearPaths.ALERT_ACK, it.id.toString().toByteArray()).await()
                        }
                    }
                }.onFailure { e -> Log.i(tag, "Confirmação do alerta não saiu: ${e.message}") }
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
        if (token.accessToken.isBlank()) TokenStore.clear(this) else if (TokenStore.wasRefused(this, token, System.currentTimeMillis())) {
            // A mesma que o servidor já recusou: o celular ainda não trocou. Lembra ele em vez de tentar de novo.
            runBlocking { TokenStore.tellRefused(this@PhoneListenerService, token, System.currentTimeMillis()) }
            return
        } else {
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
