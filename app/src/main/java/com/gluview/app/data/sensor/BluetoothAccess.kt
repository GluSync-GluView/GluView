package com.gluview.app.data.sensor

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.service.restartReadingService
import kotlinx.coroutines.flow.first

/** O que o celular precisa liberar para o app usar o Bluetooth, e o que está faltando agora. */
internal object BluetoothAccess {

    /** Para procurar um sensor: a partir do Android 12 são permissões próprias; antes, a busca dependia da localização. */
    val permissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun canSearch(context: Context): Boolean =
        permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Conectar a um sensor de endereço já conhecido: antes do Android 12 isso não pede nada à pessoa. */
    fun canConnect(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || canSearch(context)

    /** O que impede de procurar o sensor, ou só de conectar a ele quando [search] é falso; null = nada. */
    fun problem(context: Context, search: Boolean = true): FailureReason? = when {
        !(if (search) canSearch(context) else canConnect(context)) -> FailureReason.BLUETOOTH_PERMISSION
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled != true -> FailureReason.BLUETOOTH_UNAVAILABLE
        // Do Android 9 ao 11 a busca não acha nada com a localização desligada, e o assistente culpava o sensor.
        search && Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            context.getSystemService(LocationManager::class.java)?.isLocationEnabled == false -> FailureReason.LOCATION_OFF
        else -> null
    }

    /** A permissão chegou com um sensor já em uso: religa a leitura, que tinha desistido de conectar. */
    suspend fun onAllowed(context: Context, preferences: AppPreferences) {
        if (DataSourceType.fromId(preferences.dataSource.first()).usesBluetooth) restartReadingService(context)
    }
}
