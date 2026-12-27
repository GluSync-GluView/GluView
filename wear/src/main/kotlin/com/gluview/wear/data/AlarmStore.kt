package com.gluview.wear.data

import android.content.Context
import com.gluview.wear.contract.SnapshotZone
import com.gluview.wear.contract.WearAlarmConfig
import com.gluview.wear.contract.WearAlarmState

/** Configuração dos avisos próprios (vinda do celular) e o que o relógio já avisou. */
internal object AlarmStore {
    private const val CONFIG = "gluview_alarm_config"
    private const val STATE = "gluview_alarm_state"

    fun config(context: Context): WearAlarmConfig? =
        WearAlarmConfig.fromMap(context.applicationContext.getSharedPreferences(CONFIG, Context.MODE_PRIVATE).all)

    fun saveConfig(context: Context, config: WearAlarmConfig) {
        context.applicationContext.getSharedPreferences(CONFIG, Context.MODE_PRIVATE).edit().apply {
            clear()
            config.toMap().forEach { (k, v) ->
                when (v) {
                    is Int -> putInt(k, v)
                    is Long -> putLong(k, v)
                    is Boolean -> putBoolean(k, v)
                    is String -> putString(k, v)
                }
            }
        }.apply()
    }

    fun state(context: Context): WearAlarmState {
        val p = context.applicationContext.getSharedPreferences(STATE, Context.MODE_PRIVATE)
        return WearAlarmState(
            noSignalForMs = p.getLong("noSignalFor", 0L), phoneStaleAtMs = p.getLong("phoneStaleAt", 0L),
            zone = SnapshotZone.entries.firstOrNull { it.name == p.getString("zone", null) },
            zoneAtMs = p.getLong("zoneAt", 0L), cloudFailures = p.getInt("cloudFailures", 0),
            credentialWarned = p.getBoolean("credentialWarned", false),
            phoneAlertKind = p.getString("phoneAlert", null), phoneAlertAtMs = p.getLong("phoneAlertAt", 0L))
    }

    /** Outra pessoa: o que já foi avisado sobre a anterior não vale para ela. */
    @Synchronized
    fun resetState(context: Context) {
        context.applicationContext.getSharedPreferences(STATE, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Synchronized
    fun update(context: Context, change: (WearAlarmState) -> WearAlarmState): WearAlarmState {
        val old = state(context)
        val s = change(old)
        if (s != old) context.applicationContext.getSharedPreferences(STATE, Context.MODE_PRIVATE).edit()
            .putLong("noSignalFor", s.noSignalForMs).putLong("phoneStaleAt", s.phoneStaleAtMs)
            .putString("zone", s.zone?.name).putLong("zoneAt", s.zoneAtMs)
            .putInt("cloudFailures", s.cloudFailures).putBoolean("credentialWarned", s.credentialWarned)
            .putString("phoneAlert", s.phoneAlertKind).putLong("phoneAlertAt", s.phoneAlertAtMs).commit()
        return s
    }
}
