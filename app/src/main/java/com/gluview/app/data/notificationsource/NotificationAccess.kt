package com.gluview.app.data.notificationsource

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.gluview.app.BuildConfig

/** Um app oficial instalado que o GluView sabe ler. */
data class InstalledSensorApp(val pkg: String, val label: String, val family: NotificationAppCatalog.Family?)

/**
 * Plano 27, A4 — "Acesso a notificações": saber se está liberado, abrir a tela certa e listar os
 * apps oficiais instalados que estão na lista fixa.
 */
object NotificationAccess {

    fun component(context: Context) = ComponentName(context, GluNotificationListener::class.java)

    /** Liberado = o componente do GluView está em `enabled_notification_listeners` (Strimma/xDrip+). */
    fun isGranted(context: Context): Boolean {
        val flat = runCatching {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        }.getOrNull() ?: return false
        return flat.split(":").any { ComponentName.unflattenFromString(it)?.packageName == context.packageName }
    }

    /**
     * Android 14+ abre direto o interruptor do GluView; antes, a lista geral de acesso a
     * notificações (mesma escolha do Strimma).
     */
    fun settingsIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(context).flattenToString())
        } else {
            Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
        }

    /** Fallback quando a tela de detalhe não existe no aparelho. */
    fun generalSettingsIntent(): Intent = Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")

    /**
     * Informações do app — onde fica "⋮ → Permitir configurações restritas" no Android 13+ quando o
     * GluView foi instalado fora da Play Store e o acesso aparece bloqueado.
     */
    fun appInfoIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

    /** O aviso de configuração restrita só existe do Android 13 em diante. */
    val restrictedSettingsApply: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /**
     * Apps da lista que estão instalados: os de nome exato (declarados no `<queries>` do manifesto)
     * e, para as regras por prefixo do GDH, os que estão com notificação na tela agora
     * ([activePackages], vindo do leitor quando o acesso já foi liberado).
     */
    fun installedKnownApps(context: Context, activePackages: Collection<String> = emptyList()): List<InstalledSensorApp> {
        val pm = context.packageManager
        val candidates = (NotificationAppCatalog.exactPackages + activePackages).distinct()
            .filter { NotificationAppCatalog.isKnown(it, BuildConfig.NOTIFICATION_SHELL_TEST) && it != NotificationAppCatalog.SHELL_PACKAGE }
        return candidates.mapNotNull { pkg ->
            val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return@mapNotNull null
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrNull()
                ?: NotificationAppCatalog.familyOf(pkg)?.display ?: pkg
            InstalledSensorApp(pkg, label, NotificationAppCatalog.familyOf(pkg))
        }.sortedBy { it.label.lowercase() }
    }
}
