package com.gluview.app.data.libre2

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.util.AppLogger
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Devolve à biblioteca da Abbott a sessão salva do Libre 2 Gen2 (EUA/Brasil). A sessão mora só na
 * memória do nativo, então isto roda em dois momentos:
 *  - quando o serviço inicia ([restore]), porque o processo pode ter morrido;
 *  - quando um OUTRO sensor é encostado e não ativa ([restoreSensorInUse]): o `processScan` da leitura já
 *    trocou a identidade do nativo, e o sensor em uso passaria a ser lido com a identidade do outro.
 * O europeu guarda a sessão dele à parte ([Libre2EuSource]) e não passa por aqui.
 */
@Singleton
class Libre2SessionRestorer @Inject constructor(
    private val preferences: AppPreferences,
    private val appLogger: AppLogger
) {
    /** O que a restauração usa da ponte nativa (trocado nos testes, que não têm a biblioteca). */
    internal interface Bridge {
        fun usEnabledStreaming(uid: ByteArray, patchInfo: ByteArray, auth: ByteArray, address: ByteArray)
        fun processScan(uid: ByteArray, patchInfo: ByteArray, fram: ByteArray, scanEpochSec: Long): Libre2ScanResult?
        fun setSensorStart(epochSec: Long)
    }

    internal var bridge: Bridge = NativeBridge

    /** Restaura a sessão salva. `false` quando não há sessão completa para restaurar. */
    suspend fun restore(): Boolean {
        val uid = bytesOf(preferences.libre2Uid.first())
        val patchInfo = bytesOf(preferences.libre2PatchInfo.first())
        if (uid.isEmpty() || patchInfo.isEmpty()) return false
        val auth = bytesOf(preferences.libre2SessionKey.first())
        if (auth.isEmpty()) {
            appLogger.error(LOG, "Sessão nativa NÃO restaurada — auth ausente nas prefs; " +
                "re-ative o sensor por NFC")
            return false
        }
        val mac = preferences.libre2Mac.first()
        val startMs = preferences.libre2SensorStartMs.first()
        val fram = bytesOf(preferences.libre2Fram.first())

        bridge.usEnabledStreaming(uid, patchInfo, auth, macToBytes(mac))
        if (fram.size >= FRAM_BYTES) {
            val scanEpochSec = scanEpochSec(preferences.libre2FramTimeMs.first(), startMs, System.currentTimeMillis())
            val scan = bridge.processScan(uid, patchInfo, fram, scanEpochSec)
            appLogger.usage(LOG, "scanstate restaurado via processScan",
                mapOf("status" to (scan?.status ?: "null"), "mgdl" to (scan?.reading?.mgdl ?: 0),
                      "horaLeituraS" to scanEpochSec))
        }
        if (startMs > 0L) bridge.setSensorStart(startMs / 1000)
        appLogger.usage(LOG, "Sessão nativa restaurada das prefs",
            mapOf("authBytes" to auth.size, "mac" to mac, "startMs" to startMs))
        return true
    }

    /**
     * Um sensor foi encostado e a ativação falhou. Se ele não é o sensor em uso, volta à sessão do que está
     * em uso; se é o mesmo, o nativo já está com a identidade certa e nada muda.
     */
    suspend fun restoreSensorInUse(touchedUidHex: String) {
        val inUse = preferences.libre2Uid.first()
        if (inUse.isBlank() || inUse.equals(touchedUidHex, ignoreCase = true)) return
        if (preferences.libre2Gen.first() == 1) return
        val restored = restore()
        appLogger.usage(LOG, "Outro sensor não ativou — de volta ao sensor em uso",
            mapOf("encostado" to touchedUidHex, "emUso" to inUse, "restaurado" to restored))
    }

    private fun bytesOf(hex: String): ByteArray = runCatching { hexToBytes(hex) }.getOrDefault(ByteArray(0))

    private object NativeBridge : Bridge {
        override fun usEnabledStreaming(uid: ByteArray, patchInfo: ByteArray, auth: ByteArray, address: ByteArray) {
            Libre2Native.usEnabledStreaming(uid, patchInfo, auth, address)
        }
        override fun processScan(uid: ByteArray, patchInfo: ByteArray, fram: ByteArray, scanEpochSec: Long) =
            Libre2Native.processScan(uid, patchInfo, fram, scanEpochSec)
        override fun setSensorStart(epochSec: Long) = Libre2Native.setSensorStart(epochSec)
    }

    internal companion object {
        private const val LOG = "LIBRE2_SRC"
        const val FRAM_BYTES = 344

        /**
         * Hora (s) em que a memória salva foi lida do sensor. A memória traz a idade do sensor, e a
         * biblioteca conta para trás a partir desta hora para achar o início dele: com a hora errada, o
         * início sai errado na mesma medida.
         *
         * Sessão salva antes de a hora ser guardada ([framTimeMs] = 0), ou hora impossível (relógio do
         * celular mexido): vale o início do sensor, como sempre foi.
         */
        fun scanEpochSec(framTimeMs: Long, startMs: Long, nowMs: Long): Long = when {
            framTimeMs > 0L && framTimeMs in startMs..nowMs -> framTimeMs / 1000
            startMs > 0L -> startMs / 1000
            else -> nowMs / 1000
        }

        /**
         * MAC "XX:XX:XX:XX:XX:XX" → bleAddress de 6 bytes com ordem invertida (inverso de
         * `Libre2NfcActivator.bytesToMac`/`setDeviceAddressB` do Juggluco). Vazio se o MAC for inválido —
         * o handshake BLE não usa o address (só uid+auth), então isto é só para consistência do nativo.
         */
        fun macToBytes(mac: String): ByteArray {
            val parts = mac.split(':')
            if (parts.size != 6) return ByteArray(0)
            return runCatching {
                ByteArray(6) { parts[5 - it].toInt(16).toByte() }
            }.getOrDefault(ByteArray(0))
        }
    }
}
