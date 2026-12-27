package com.gluview.app.data.datastore

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.CharConversionException
import java.io.IOException
import java.security.KeyStoreException
import java.security.NoSuchAlgorithmException
import java.security.ProviderException
import javax.crypto.AEADBadTagException

/** Auditoria 28 (AUD-040) e pacote 7.3: o arquivo cifrado que não abre não fecha o app nem tira a pessoa da conta à toa. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SecurePrefsRecoveryTest {
    private lateinit var file: SharedPreferences
    private var now = 0L
    private val waits = mutableListOf<Long>()
    private var discarded = 0
    private var opens = 0
    private var error: Exception? = null

    @Before fun setUp() {
        file = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("cofre", Context.MODE_PRIVATE)
        file.edit().clear().putString("token", "abc").commit()
    }

    private fun vault(hopeless: (Exception) -> Boolean = ::neverOpens, fixedBy: Int = Int.MAX_VALUE) = VaultPrefs(
        open = { if (++opens < fixedBy) error?.let { throw it }; file },
        hopeless = hopeless, discard = { discarded++; file.edit().clear().commit(); error = null },
        lostFlag = { discarded > 0 }, pause = { waits += it; now += it }, clock = { now })

    @Test fun `abre de primeira sem esperar`() {
        val v = vault()
        assertEquals("abc", v.getString("token", ""))
        assertEquals("abc", v.getString("token", ""))
        assertEquals(1 to emptyList<Long>(), opens to waits)
        assertFalse(v.lost)
    }

    @Test fun `o cofre ocupado espera e abre sem apagar nada`() {
        error = KeyStoreException("ocupado")
        assertEquals("abc", vault(fixedBy = 4).getString("token", ""))
        assertEquals(VaultPrefs.WAITS_MS to 0, waits to discarded)
    }

    @Test fun `o cofre fora do ar nao apaga, e o que foi gravado entra quando ele volta`() {
        error = ProviderException("fora do ar")
        val v = vault()
        assertEquals("padrão", v.getString("token", "padrão"))
        assertTrue(v.lost)
        assertFalse("não foi para o arquivo", v.edit().putString("novo", "x").putLong("hora", 7).remove("token").commit())
        assertEquals("x" to 7L, v.getString("novo", "") to v.getLong("hora", 0))
        val tries = opens
        repeat(50) { v.getString("token", "") }
        assertEquals("sem insistir a cada leitura", tries, opens)
        error = null; now += VaultPrefs.RETRY_MS
        assertEquals("x", v.getString("novo", ""))
        assertEquals(mapOf("novo" to "x", "hora" to 7L), file.all)
        assertEquals(0 to false, discarded to v.lost)
        assertTrue(v.edit().putString("novo", "y").commit())
    }

    @Test fun `gravacao comecada com o cofre fora do ar e terminada com ele aberto nao se perde`() {
        error = ProviderException("fora do ar")
        val v = vault()
        val late = v.edit().putString("token", "novo")
        error = null; now += VaultPrefs.RETRY_MS
        assertEquals("outra parte do app abriu o cofre", "abc", v.getString("token", ""))
        assertTrue(late.commit())
        assertEquals("novo" to "novo", v.getString("token", "") to file.getString("token", ""))
    }

    @Test fun `o arquivo de outro celular vira um vazio, e isso fica anotado`() {
        error = IOException("embrulho", AEADBadTagException("não decifra"))
        val v = vault()
        assertEquals("", v.getString("token", ""))
        assertEquals(1, discarded)
        assertTrue(v.lost)
        assertTrue(v.edit().putString("token", "novo").commit())
        assertEquals("novo", file.getString("token", ""))
    }

    @Test fun `o que tem volta e o que nao tem`() {
        assertTrue(neverOpens(AEADBadTagException()))
        assertTrue(neverOpens(CharConversionException("hex")))
        class InvalidKeySet : IOException()
        assertTrue(neverOpens(RuntimeException(InvalidKeySet())))
        assertFalse(neverOpens(IOException("disco")))
        assertFalse(neverOpens(KeyStoreException("ocupado")))
        assertFalse(neverOpens(ProviderException("Keystore operation failed")))
    }

    @Test fun `sem cofre nenhum nao espera`() {
        error = KeyStoreException("AndroidKeyStore not found", NoSuchAlgorithmException())
        assertEquals("", vault().getString("token", ""))
        assertEquals(1 to emptyList<Long>(), opens to waits)
    }
}
