package com.gluview.app.alert

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.annotation.StringRes
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** Por que parou de chegar leitura, quando dá para afirmar. Sem certeza, não inventa: [UNKNOWN]. */
enum class SignalLossCause(@StringRes val textRes: Int?) {
    BLUETOOTH_OFF(R.string.alert_stale_cause_bluetooth),
    BLUETOOTH_PERMISSION(R.string.alert_stale_cause_permission),
    /** A leitura vem da nuvem e este celular está sem internet. */
    OFFLINE(R.string.alert_stale_cause_offline),
    /** Conectado ao sensor, mas ele não mandou leitura nova. */
    SENSOR_SILENT(R.string.alert_stale_cause_sensor),
    UNKNOWN(null);

    companion object {
        fun of(usesBluetooth: Boolean, fromCloud: Boolean, bluetoothOn: Boolean, bluetoothAllowed: Boolean,
               online: Boolean, sensorConnected: Boolean): SignalLossCause = when {
            usesBluetooth && !bluetoothAllowed -> BLUETOOTH_PERMISSION
            usesBluetooth && !bluetoothOn -> BLUETOOTH_OFF
            usesBluetooth && sensorConnected -> SENSOR_SILENT
            fromCloud && !online -> OFFLINE
            else -> UNKNOWN
        }
    }
}

@Singleton
class SignalLossReader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val statusHolder: SibionicsStatusHolder
) {
    suspend fun cause(): SignalLossCause = runCatching {
        val follower = preferences.isFollowerOnly.first()
        val source = DataSourceType.fromId(preferences.dataSource.first())
        val cm = context.getSystemService(ConnectivityManager::class.java)
        SignalLossCause.of(
            usesBluetooth = !follower && source.usesBluetooth,
            fromCloud = follower || source == DataSourceType.GLUSYNC,
            bluetoothOn = context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true,
            bluetoothAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED,
            online = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
            sensorConnected = statusHolder.status.value.connected
        )
    }.getOrDefault(SignalLossCause.UNKNOWN)
}
