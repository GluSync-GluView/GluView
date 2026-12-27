package com.gluview.wear.data

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.gluview.wear.contract.WearOwner
import com.gluview.wear.contract.WearPaths
import com.gluview.wear.contract.WearToken
import com.gluview.wear.contract.WearTokenRefusal
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Token de acesso ao GluSync entregue pelo celular (plano B da Fase 7), guardado cifrado
 * (EncryptedSharedPreferences, mesmo padrão do celular — achado #3 da auditoria de segurança).
 * Sem tela de login no relógio: sem token, o relógio só recebe pelo celular.
 */
object TokenStore {
    private const val FILE = "gluview_token"

    /**
     * Auditoria 28 (AUD-040): se o arquivo não abre mais (chave do Keystore perdida ou arquivo estragado),
     * tenta de novo e depois começa vazio; o celular manda o token outra vez. Antes o save() fechava o app.
     */
    private fun prefs(context: Context): SharedPreferences {
        val app = context.applicationContext
        return try {
            open(app)
        } catch (e: Exception) {
            try {
                open(app)
            } catch (e2: Exception) {
                app.deleteSharedPreferences(FILE)
                open(app)
            }
        }
    }

    /** Trocado nos testes: o Keystore do Android não existe fora do aparelho. */
    @VisibleForTesting internal var open: (Context) -> SharedPreferences = ::create

    private fun create(app: Context): SharedPreferences {
        val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedSharedPreferences.create(
            app, FILE, key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun save(context: Context, token: WearToken) {
        if (token.accessToken.isBlank()) return clear(context)
        prefs(context).edit()
            .putString(WearToken.K_TOKEN, token.accessToken)
            .putString(WearToken.K_BASE_URL, token.baseUrl)
            .putLong(WearToken.K_EXPIRES, token.expiresAtMs)
            .putString(WearOwner.KEY, token.owner)
            .apply()
    }

    fun load(context: Context): WearToken? = runCatching {
        val p = prefs(context)
        val token = p.getString(WearToken.K_TOKEN, null) ?: return null
        WearToken(token, p.getString(WearToken.K_BASE_URL, "").orEmpty(), p.getLong(WearToken.K_EXPIRES, 0L),
            p.getString(WearOwner.KEY, null))
    }.getOrNull()

    /** Apaga a credencial se ela não for de [owner] (a de um celular antigo não diz de quem é: sai também). */
    fun clearUnless(context: Context, owner: String) {
        if (load(context)?.owner != owner) clear(context)
    }

    // ── Credencial que o servidor recusou ──

    private const val REFUSED = "gluview_token_refused"
    private const val K_TOLD_AT = "toldAt"
    private const val TELL_AGAIN_MS = 60 * 60_000L

    /** Trocado nos testes: o Data Layer não existe fora do relógio. */
    @VisibleForTesting internal var tell: suspend (Context, WearTokenRefusal) -> Unit = { context, refusal ->
        val request = PutDataMapRequest.create(WearPaths.TOKEN_REFUSED).apply {
            refusal.toMap().forEach { (k, v) ->
                when (v) {
                    is Int -> dataMap.putInt(k, v)
                    is Long -> dataMap.putLong(k, v)
                    is String -> dataMap.putString(k, v)
                }
            }
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(context).putDataItem(request).await()
    }

    /** O servidor recusou [token]: apaga, guarda só o resumo dela e pede outra ao celular. */
    suspend fun refuse(context: Context, token: WearToken, nowMs: Long) {
        clear(context)
        refusedPrefs(context).edit().clear().putString(WearTokenRefusal.K_FINGERPRINT, WearTokenRefusal.fingerprint(token.accessToken))
            .putLong(WearTokenRefusal.K_AT, nowMs).commit()
        tellRefused(context, token, nowMs)
    }

    /** Recusada há pouco? Depois de [WearTokenRefusal.AGAIN_MS] tenta outra vez: a recusa pode ter sido do servidor. */
    fun wasRefused(context: Context, token: WearToken, nowMs: Long): Boolean {
        val p = refusedPrefs(context)
        return nowMs - p.getLong(WearTokenRefusal.K_AT, 0L) in 0 until WearTokenRefusal.AGAIN_MS &&
            p.getString(WearTokenRefusal.K_FINGERPRINT, null) == WearTokenRefusal.fingerprint(token.accessToken)
    }

    /** Conta ao celular, no máximo de hora em hora. Fica no Data Layer até ele aparecer. */
    suspend fun tellRefused(context: Context, token: WearToken, nowMs: Long) {
        val p = refusedPrefs(context)
        if (nowMs - p.getLong(K_TOLD_AT, 0L) in 0 until TELL_AGAIN_MS) return
        val told = runCatching { withTimeoutOrNull(2_000) { tell(context.applicationContext, WearTokenRefusal.of(token.accessToken, nowMs)); true } }
            .getOrNull() == true
        if (told) p.edit().putLong(K_TOLD_AT, nowMs).commit()
        android.util.Log.w("GluViewWear", "Credencial da nuvem recusada pelo servidor; celular avisado=$told")
    }

    private fun refusedPrefs(context: Context) = context.applicationContext.getSharedPreferences(REFUSED, Context.MODE_PRIVATE)

    fun clear(context: Context) {
        runCatching { prefs(context).edit().clear().apply() }
    }
}
