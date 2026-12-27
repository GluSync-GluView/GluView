package com.gluview.app.data.broadcast

import android.content.Context
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.util.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** [declared]: o que o app escolhido diz de onde a glicemia vem. [changedTo]: passou a dizer outra coisa, sem confirmação. */
data class XdripOriginState(val app: String = "", val declared: String = "", val changedTo: String = "")

/**
 * De qual app vem a glicemia do broadcast do xDrip+. Qualquer app do celular pode mandar esse broadcast, e o nome da
 * origem quem escreve é ele: a glicemia aparece e alarma sempre, mas só vale para dose com o app escolhido pela pessoa
 * e enquanto a origem declarada for a mesma.
 */
@Singleton
class XdripOrigin @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val logger: AppLogger
) {
    val state: Flow<XdripOriginState> =
        combine(preferences.xdripInApp, preferences.xdripInDeclared, preferences.xdripInChangedTo) { app, declared, changedTo ->
            XdripOriginState(app, declared, changedTo)
        }

    /** Apps conhecidos que mandam este broadcast e estão instalados: pacote e nome. */
    fun installedSenders(): List<Pair<String, String>> = SENDERS.mapNotNull { pkg ->
        runCatching { context.packageManager.run { pkg to getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }.getOrNull()
    }

    suspend fun choose(app: String) {
        if (app == preferences.xdripInApp.first()) return
        // A origem declarada é a da próxima leitura: a de antes podia ser de outro app.
        preferences.saveXdripIn(app, declared = "")
        logger.usage(LOG, "App de origem escolhido", mapOf("app" to app))
    }

    suspend fun confirmChange() {
        val s = state.first()
        if (s.changedTo.isBlank()) return
        preferences.saveXdripIn(s.app, s.changedTo)
        logger.usage(LOG, "Nova origem confirmada", mapOf("app" to s.app, "antes" to s.declared, "agora" to s.changedTo))
    }

    /**
     * Com que qualidade gravar uma leitura que acabou de chegar; null = recusar, porque o Android informou quem mandou
     * ([sender], só no 14+ e se o app deixar) e não é o escolhido.
     */
    suspend fun check(sender: String?, declared: String?): ReadingQuality? {
        val s = state.first()
        if (s.app.isBlank()) return ReadingQuality.UNCONFIRMED_SOURCE
        if (sender != null && sender != s.app) {
            logger.usage(LOG, "Broadcast recusado: veio de outro app", mapOf("app" to sender, "escolhido" to s.app, "origem" to (declared ?: "?")))
            return null
        }
        val now = declared?.takeIf { it.isNotBlank() } ?: "?"
        return when {
            now == s.declared || s.declared.isBlank() -> {
                if (now != s.declared || s.changedTo.isNotBlank()) preferences.saveXdripIn(s.app, now)
                ReadingQuality.NORMAL
            }
            else -> {
                if (now != s.changedTo) {
                    preferences.saveXdripIn(s.app, s.declared, changedTo = now)
                    logger.usage(LOG, "A origem declarada mudou", mapOf("app" to s.app, "antes" to s.declared, "agora" to now))
                }
                ReadingQuality.UNCONFIRMED_SOURCE
            }
        }
    }

    companion object {
        private const val LOG = "XDRIP_IN"
        val SENDERS = listOf("com.eveningoutpost.dexdrip", "tk.glucodata")
    }
}
