package com.gluview.app.data.datastore

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.testing.FakeAndroidKeyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Pacote 7.3: as chaves de pulseira, IFTTT e Pushover ficam no arquivo cifrado, e perder o cofre não para o sensor. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SecretsInVaultTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val file by lazy { File(tmp.root, "teste.preferences_pb") }
    private val store by lazy { PreferenceDataStoreFactory.create(scope = scope) { file } }
    private val prefs by lazy { AppPreferences(store, context) }

    @Before fun setUp() = FakeAndroidKeyStore.install()
    @After fun tearDown() = scope.cancel()

    private fun plainText() = file.readBytes().toString(Charsets.ISO_8859_1)

    @Test fun `as chaves antigas mudam para o cofre e somem do arquivo comum`() = runBlocking {
        store.edit {
            it[AppPreferences.KEY_MIBAND_AUTH_KEY] = "chave-mi"; it[AppPreferences.KEY_XIAOMI_KEY] = "chave-xiaomi"
            it[AppPreferences.KEY_IFTTT_API_KEY] = "chave-ifttt"; it[AppPreferences.KEY_PUSHOVER_USER_KEY] = "chave-push"
        }
        suspend fun all() = listOf(prefs.miBandAuthKey, prefs.xiaomiBandKey, prefs.iftttApiKey, prefs.pushoverUserKey).map { it.first() }
        val keys = listOf("chave-mi", "chave-xiaomi", "chave-ifttt", "chave-push")
        assertEquals("antes da mudança já valem", keys, all())
        prefs.moveSecretsToVault()
        assertEquals(keys, all())
        keys.forEach { assertFalse(it, it in plainText()) }
        prefs.moveSecretsToVault()
        assertEquals("repetir não apaga", keys, all())
    }

    @Test fun `chave nova vai direto para o cofre, e apagar apaga`() = runBlocking {
        prefs.saveIftttApiKey("nova"); prefs.saveMiBandPairing("AA:BB", "0xABCD"); prefs.savePushover(true, " u1 ", "[]")
        assertEquals(listOf("nova", "abcd", "u1"), listOf(prefs.iftttApiKey, prefs.miBandAuthKey, prefs.pushoverUserKey).map { it.first() })
        assertFalse("abcd" in plainText())
        prefs.saveIftttApiKey("")
        assertEquals("", prefs.iftttApiKey.first())
    }

    @Test fun `sem o login, o sensor so segue se foi o cofre que se perdeu`() = runBlocking {
        val lost = context.getSharedPreferences("gluview_vault", android.content.Context.MODE_PRIVATE)
        prefs.saveBaseUrl("https://x"); prefs.saveDataSource(DataSourceType.LIBRE3.id)
        assertFalse("saiu da conta", prefs.isConfigured.first())
        lost.edit().putBoolean(com.gluview.app.demo.DemoMode.securePrefsName + ".lost", true).commit()
        assertTrue("o cofre se perdeu", prefs.isConfigured.first())
        assertFalse("e o app pede o login", prefs.hasAccount.first())
        prefs.saveDataSource(DataSourceType.GLUSYNC.id)
        assertFalse("sem sensor neste celular não há o que ler", prefs.isConfigured.first())
        prefs.saveDataSource(DataSourceType.LIBRE3.id); prefs.saveTokens("a", "b", 1L)
        assertTrue(prefs.hasAccount.first())
        prefs.clearSession()
        assertFalse("sair da conta depois disso para de verdade", prefs.isConfigured.first())
    }
}
