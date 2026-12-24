package com.gluview.app.service

import android.annotation.SuppressLint
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Tipo do serviço em primeiro plano.
 *
 * No Android 15+ o tipo `dataSync` só pode rodar 6 h por dia em segundo plano; depois disso o Android
 * encerra o app e recusa novas partidas até a pessoa abri-lo. Para quem acompanha a glicemia pela nuvem
 * (paciente ou seguidor) isso calava todos os alertas de madrugada. `connectedDevice` (sensor por
 * Bluetooth) e `specialUse` (nuvem) não têm esse limite e podem começar depois de reiniciar o celular.
 * `specialUse` existe a partir do Android 14; antes dele o `dataSync` não tinha limite.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal object ForegroundType {

    fun of(sdk: Int, localSensor: Boolean, bluetoothAllowed: Boolean): Int =
        if (localSensor && bluetoothAllowed) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else cloud(sdk)

    /** O que mais tentar, em ordem, se o Android recusar o tipo certo. */
    fun fallbacks(sdk: Int, bluetoothAllowed: Boolean): List<Int> =
        listOfNotNull(cloud(sdk), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE.takeIf { bluetoothAllowed })

    @SuppressLint("InlinedApi") // só usa a constante do Android 14 a partir dele: [sdk] é a versão do aparelho
    private fun cloud(sdk: Int): Int =
        if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
}
