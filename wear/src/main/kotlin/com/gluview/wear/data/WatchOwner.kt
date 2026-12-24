package com.gluview.wear.data

import android.content.Context
import android.util.Log
import com.gluview.wear.contract.WearOwner

/**
 * De quem são os dados deste relógio ([WearOwner], dito pelo celular em WearPaths.ACCOUNT). Quando muda, sai
 * tudo o que era de antes: leitura, gráfico, credencial da nuvem, resumo do dia e o que os avisos lembravam.
 */
object WatchOwner {
    private const val PREFS = "gluview_owner"

    fun current(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(WearOwner.KEY, null)

    fun accepts(context: Context, owner: String?): Boolean = WearOwner.accepts(current(context), owner)

    /** true = mudou. O que já chegou com a marca nova (a ordem não é garantida) fica. */
    @Synchronized
    fun set(context: Context, owner: String): Boolean {
        if (current(context) == owner) return false
        // Antes de apagar: daqui em diante nada de outra marca entra (ver SnapshotStore.save).
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(WearOwner.KEY, owner).commit()
        TokenStore.clearUnless(context, owner)
        SnapshotStore.clearUnless(context, owner)
        DiaryStore.clearDayUnless(context, owner)
        WatchAlarms.onOwnerChanged(context)
        Log.i("GluViewWear", "Outra conta ou pessoa: dados anteriores apagados")
        return true
    }
}
