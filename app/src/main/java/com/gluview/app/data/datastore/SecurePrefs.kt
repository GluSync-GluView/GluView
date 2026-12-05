package com.gluview.app.data.datastore

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Abre os arquivos cifrados do app (tokens e segredos) sem fechar o app quando um deles não abre mais
 * (auditoria 28, AUD-040).
 *
 * Cada arquivo guarda as próprias chaves (Tink) cifradas com a chave-mestra do Android Keystore, que nunca
 * sai do aparelho. Se o arquivo chega a outro celular sem ela (na troca de celular alguns fabricantes copiam
 * os dados mesmo com `allowBackup="false"`; ver `data_extraction_rules.xml`), o `create()` falha em todo
 * acesso e o app fecha ao abrir. Aqui: tenta de novo (falha passageira do Keystore) e, se ainda falhar, apaga
 * o arquivo e cria outro vazio. Perde-se o que estava nele (a pessoa entra na conta de novo), mas o app abre.
 */
object SecurePrefs {
    private const val TAG = "SecurePrefs"

    fun open(context: Context, name: String): SharedPreferences {
        val app = context.applicationContext
        return openWithRecovery(
            open = { create(app, name) },
            resets = listOf({}, { app.deleteSharedPreferences(name) }),
            onFailure = { attempt, e -> Log.w(TAG, "$name não abriu (tentativa ${attempt + 1}): ${e.javaClass.simpleName}") }
        )
    }

    private fun create(app: Context, name: String): SharedPreferences {
        val masterKey = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedSharedPreferences.create(
            app, name, masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }
}

/**
 * Chama [open]; se falhar, roda o próximo passo de [resets] e tenta de novo. Sem passo sobrando, a falha sobe
 * (o mesmo que acontecia antes desta proteção).
 */
internal fun <T> openWithRecovery(
    open: () -> T,
    resets: List<() -> Unit>,
    onFailure: (attempt: Int, error: Exception) -> Unit = { _, _ -> }
): T {
    var attempt = 0
    while (true) {
        try {
            return open()
        } catch (e: Exception) {
            onFailure(attempt, e)
            if (attempt >= resets.size) throw e
            runCatching { resets[attempt]() }
            attempt++
        }
    }
}
