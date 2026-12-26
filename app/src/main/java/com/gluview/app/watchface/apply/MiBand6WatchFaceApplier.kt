package com.gluview.app.watchface.apply

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.watchface.WatchFaceDesign
import com.gluview.app.watchface.miband.MiBandWatchFacePusher
import com.gluview.app.watchface.showsGlucose
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * F8 — Envio do visor para a Mi Band 6 (e demais Mi Band/Huami) DIRETO do celular, estilo WatchDrip:
 * não precisa de app no relógio — o celular fala o protocolo BLE Huami/Xiaomi e faz upload do
 * watchface, re-enviando para refletir glicemia/hora ao vivo. Coexiste com Zepp/Mi Fitness/MiNotify.
 *
 * Aqui só se confere o que falta para enviar um visor desenhado no editor ([WatchFaceDesign]); desenhar,
 * enviar e reenviar a cada leitura nova é com o [MiBandWatchFacePusher].
 */
@Singleton
class MiBand6WatchFaceApplier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val pusher: MiBandWatchFacePusher
) : WatchFaceApplier {

    override val id = "miband_huami"
    override val displayName = "Mi Band (Xiaomi/Huami)"

    override fun supports(design: WatchFaceDesign): Boolean =
        matchesWearable(design.wearable.id)

    override suspend fun apply(design: WatchFaceDesign): ApplyResult {
        if (!hasBtConnectPermission()) {
            return ApplyResult.NeedsSetup("Conceda a permissão de Bluetooth para enviar visores à Mi Band.")
        }
        val mac = preferences.miBandMac.first().trim()
        val authKey = preferences.miBandAuthKey.first().trim()
        if (mac.isBlank() || authKey.isBlank()) {
            return ApplyResult.NeedsSetup(
                "Configure o MAC e a auth key da sua Mi Band 6 para o envio (a chave de pareamento de 32 caracteres)."
            )
        }
        if (!isValidAuthKey(authKey)) {
            return ApplyResult.NeedsSetup("Auth key inválida — deve ter 32 caracteres hexadecimais.")
        }

        if (design.showsGlucose() && !preferences.miBandAutoSend.first()) {
            // O visor é uma imagem: sem reenvio, a glicemia de agora ficaria na pulseira para sempre.
            return ApplyResult.NeedsSetup("visor com glicemia sem envio automatico ligado",
                R.string.wf_msg_needs_auto_send)
        }
        var lastLog = ""
        return if (pusher.sendDrawn(design) { lastLog = it }) ApplyResult.Success
        else ApplyResult.Failure(lastLog.ifBlank { "sem detalhes" })
    }

    private fun hasBtConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun isValidAuthKey(key: String): Boolean {
        val k = key.removePrefix("0x")
        return k.length == 32 && k.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
    }

    companion object {
        // Serviço/característica Huami de autenticação (fee1) — usadas também por MiBandClient
        // (camada 1, tela de teste de pareamento).
        const val HUAMI_SERVICE_FEE1 = "0000fee1-0000-1000-8000-00805f9b34fb"
        const val CHARACTERISTIC_AUTH = "00000009-0000-3512-2118-0009af100700"

        // Restrito à Mi Band 6 especificamente (não "qualquer mi_band_*"): o template/gerador por
        // trás (WatchFaceDesignGenerator, assets em miband_watchface_parts/miband6/) está
        // hardcoded pro canvas 152x240 da Mi Band 6. Aceitar outra Mi Band aqui produziria um
        // .bin incorreto sem aviso — ver achado P1 do plano 06_watchfaces_v2_arquitetura.md.
        // Função pura (sem as dependências injetadas da classe) para poder ser testada sem mock.
        fun matchesWearable(wearableId: String): Boolean = wearableId == "mi_band_6"
    }
}
