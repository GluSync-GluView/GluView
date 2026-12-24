package com.gluview.wear.data

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.gluview.wear.contract.WearOwner
import com.gluview.wear.contract.WearToken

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

    fun clear(context: Context) {
        runCatching { prefs(context).edit().clear().apply() }
    }
}
