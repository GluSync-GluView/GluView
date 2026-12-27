package com.gluview.app.data.datastore

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.CharConversionException
import java.io.File
import java.io.IOException
import java.security.NoSuchAlgorithmException
import java.util.concurrent.TimeUnit
import javax.crypto.AEADBadTagException

/**
 * Abre os arquivos cifrados do app (tokens e segredos) sem fechar o app quando um deles não abre (auditoria 28, AUD-040).
 *
 * Cada arquivo guarda as próprias chaves (Tink) cifradas com a chave-mestra do Android Keystore, que nunca sai do
 * aparelho. Se o arquivo chega a outro celular sem ela (na troca de celular alguns fabricantes copiam os dados mesmo com
 * `allowBackup="false"`; ver `data_extraction_rules.xml`), ele nunca mais abre: vai para uma cópia, e outro vazio toma o
 * lugar. Já o Keystore ocupado ou fora do ar passa: apagar o arquivo nessa hora tirava a pessoa da conta à toa (ver
 * [VaultPrefs]).
 */
object SecurePrefs {
    private const val TAG = "SecurePrefs"
    private const val STATE = "gluview_vault"
    private const val COPIES = "vault_copies"
    private const val MIN_FAILURES = 5
    private val GIVE_UP_AFTER_MS = TimeUnit.DAYS.toMillis(1)
    private val KEEP_COPY_MS = TimeUnit.DAYS.toMillis(7)

    fun open(context: Context, name: String): VaultPrefs {
        val app = context.applicationContext
        val state by lazy { app.getSharedPreferences(STATE, Context.MODE_PRIVATE) }
        return VaultPrefs(
            open = {
                create(app, name).also {
                    if (state.contains("$name.since")) state.edit().remove("$name.since").remove("$name.fails").apply()
                }
            },
            hopeless = { neverOpens(it) || failingForTooLong(state, name) },
            discard = {
                keepCopy(app, name)
                app.deleteSharedPreferences(name)
                state.edit().putBoolean("$name.lost", true).remove("$name.since").remove("$name.fails").commit()
            },
            lostFlag = { state.getBoolean("$name.lost", false) },
            clearLost = { state.edit().remove("$name.lost").apply() },
            onFailure = { Log.w(TAG, "$name não abriu: ${it.javaClass.simpleName}") }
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

    /** Um erro que não sabemos classificar, sem uma abertura sequer em um dia: esperar mais não vai resolver. */
    private fun failingForTooLong(state: SharedPreferences, name: String, now: Long = System.currentTimeMillis()): Boolean {
        val since = state.getLong("$name.since", 0L).takeIf { it in 1..now } ?: now
        val fails = state.getInt("$name.fails", 0) + 1
        state.edit().putLong("$name.since", since).putInt("$name.fails", fails).commit()
        return fails >= MIN_FAILURES && now - since >= GIVE_UP_AFTER_MS
    }

    /** O arquivo (cifrado) antes de apagar. Uma cópia recente fica: a de agora pode ser a do arquivo vazio que veio depois dela. */
    private fun keepCopy(app: Context, name: String) {
        val from = File(app.dataDir, "shared_prefs/$name.xml")
        val to = File(app.noBackupFilesDir, "$COPIES/$name.xml")
        if (!from.exists() || (to.exists() && System.currentTimeMillis() - to.lastModified() < KEEP_COPY_MS)) return
        runCatching { from.copyTo(to, overwrite = true) }
    }
}

/** O arquivo não vai abrir nunca com a chave deste celular. */
internal fun neverOpens(e: Throwable): Boolean {
    val causes = causes(e)
    if (Build.VERSION.SDK_INT >= 33 && causes.any { it is android.security.KeyStoreException && it.isTransientFailure }) return false
    return causes.any {
        it is AEADBadTagException || it is KeyPermanentlyInvalidatedException || it is CharConversionException ||
            // O conjunto de chaves ilegível: a exceção é da cópia interna do protobuf no Tink, com o nome trocado no app publicado.
            (it is IOException && !it.javaClass.name.startsWith("java."))
    }
}

private fun causes(e: Throwable): List<Throwable> = generateSequence(e) { it.cause }.take(10).toList()

/**
 * Um arquivo cifrado que pode demorar a abrir. Enquanto o Keystore não responde, as leituras devolvem o padrão e o que
 * for gravado espera na memória e vai para o arquivo quando ele abrir; nada é apagado. Só o erro que não tem volta
 * ([hopeless]) troca o arquivo por outro vazio.
 */
class VaultPrefs internal constructor(
    private val open: () -> SharedPreferences,
    private val hopeless: (Exception) -> Boolean,
    private val discard: () -> Unit,
    private val lostFlag: () -> Boolean = { false },
    private val clearLost: () -> Unit = {},
    private val onFailure: (Exception) -> Unit = {},
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    private val clock: () -> Long = SystemClock::elapsedRealtime
) : SharedPreferences {
    private val lock = Any()
    @Volatile private var real: SharedPreferences? = null
    /** Gravado com o arquivo fechado; null = apagado. */
    private val waiting = LinkedHashMap<String, Any?>()
    private var clearFirst = false
    private var triedAtMs: Long? = null

    /** O que estava guardado sumiu ou não pode ser lido agora, sem a pessoa ter pedido. Vale até [settled]. */
    val lost: Boolean get() = file() == null || lostFlag()
    /** Um login novo, ou sair da conta: o que se perdeu não faz mais falta. */
    fun settled() = clearLost()

    private fun file(): SharedPreferences? = real ?: synchronized(lock) {
        real ?: run {
            val first = triedAtMs == null
            if (!first && clock() - triedAtMs!! < RETRY_MS) return@run null
            var error = attempt()
            // Sem Keystore nenhum (só fora de um celular), esperar não adianta.
            if (first && error != null && causes(error).none { it is NoSuchAlgorithmException }) for (ms in WAITS_MS) {
                pause(ms)
                error = attempt() ?: break
            }
            if (real == null && error != null && hopeless(error)) {
                runCatching(discard)
                attempt()
            }
            triedAtMs = clock()
            real
        }
    }

    private fun attempt(): Exception? = try {
        val opened = open()
        if (clearFirst || waiting.isNotEmpty()) {
            opened.edit().apply { if (clearFirst) clear() }.putAll(waiting).commit()
            waiting.clear(); clearFirst = false
        }
        real = opened
        null
    } catch (e: Exception) {
        onFailure(e)
        e
    }

    private fun SharedPreferences.Editor.putAll(changes: Map<String, Any?>) = apply {
        changes.forEach { (key, value) ->
            when (value) {
                null -> remove(key)
                is String -> putString(key, value)
                is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                is Int -> putInt(key, value)
                is Long -> putLong(key, value)
                is Float -> putFloat(key, value)
                is Boolean -> putBoolean(key, value)
            }
        }
    }

    private inline fun <reified T> read(key: String?, default: T, get: SharedPreferences.() -> T): T =
        file()?.get() ?: synchronized(lock) { waiting[key] as? T } ?: default

    override fun getAll(): MutableMap<String, *> = file()?.all ?: synchronized(lock) { waiting.filterValues { it != null }.toMutableMap() }
    override fun getString(key: String?, defValue: String?): String? = read(key, defValue) { getString(key, defValue) }
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = read(key, defValues) { getStringSet(key, defValues) }
    override fun getInt(key: String?, defValue: Int): Int = read(key, defValue) { getInt(key, defValue) }
    override fun getLong(key: String?, defValue: Long): Long = read(key, defValue) { getLong(key, defValue) }
    override fun getFloat(key: String?, defValue: Float): Float = read(key, defValue) { getFloat(key, defValue) }
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = read(key, defValue) { getBoolean(key, defValue) }
    override fun contains(key: String?): Boolean = file()?.contains(key) ?: synchronized(lock) { waiting[key] != null }
    override fun edit(): SharedPreferences.Editor = file()?.edit() ?: WaitingEditor()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        file()?.registerOnSharedPreferenceChangeListener(listener)
    }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        file()?.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private inner class WaitingEditor : SharedPreferences.Editor {
        private val changes = LinkedHashMap<String, Any?>()
        private var clearing = false
        private fun put(key: String?, value: Any?) = apply { if (key != null) changes[key] = value }
        override fun putString(key: String?, value: String?) = put(key, value)
        override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values?.toMutableSet())
        override fun putInt(key: String?, value: Int) = put(key, value)
        override fun putLong(key: String?, value: Long) = put(key, value)
        override fun putFloat(key: String?, value: Float) = put(key, value)
        override fun putBoolean(key: String?, value: Boolean) = put(key, value)
        override fun remove(key: String?) = put(key, null)
        override fun clear() = apply { clearing = true }
        override fun apply() { commit() }
        /** true só se foi mesmo para o arquivo. */
        override fun commit(): Boolean {
            synchronized(lock) {
                // O arquivo abriu depois do edit(): a fila de espera já foi para ele e ninguém mais a lê.
                real?.let { file ->
                    return file.edit().apply { if (clearing) clear() }.putAll(changes).commit().also { changes.clear(); clearing = false }
                }
                if (clearing) { waiting.clear(); clearFirst = true }
                waiting += changes
                changes.clear(); clearing = false
            }
            return file() != null
        }
    }

    internal companion object {
        /** Entre uma tentativa e outra ao abrir: o Keystore ocupado costuma responder em menos de um segundo. */
        val WAITS_MS = listOf(100L, 300L, 1_000L)
        /** Depois disso, só de vez em quando e sem espera: cada leitura do app passa por aqui. */
        const val RETRY_MS = 30_000L
    }
}
