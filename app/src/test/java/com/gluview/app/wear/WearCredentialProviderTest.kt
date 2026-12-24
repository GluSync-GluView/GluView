package com.gluview.app.wear

import android.app.Application
import android.content.Context
import com.gluview.app.data.remote.GluSyncApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/** A credencial do relógio lê a glicemia da conta que a pediu: nunca pode servir a outra. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WearCredentialProviderTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val now = 1_794_150_000_000L
    private val month = 30L * 86_400_000
    private var requests = 0
    private var offline = false

    private val api = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GluSyncApi::class.java)) { _, m, _ ->
        check(m.name == "createWearCredential") { "chamada inesperada: ${m.name}" }
        requests++
        if (offline) throw java.io.IOException("sem rede")
        WearCredentialDto("glsk_$requests", now + month)
    } as GluSyncApi

    private val saved get() = context.getSharedPreferences("credencial_teste", Context.MODE_PRIVATE)
    private fun provider() = WearCredentialProvider(context, api).apply { open = { saved } }

    @Test fun mesmaConta_reaproveita_ateDepoisDeReabrirOApp() = runBlocking {
        assertEquals("glsk_1", provider().current("ana", now)!!.first)
        assertEquals("glsk_1", provider().current("ana", now + 1)!!.first)
        assertEquals(1, requests)
    }

    @Test fun outraConta_pedeOutra() = runBlocking {
        val p = provider()
        assertEquals("glsk_1", p.current("ana", now)!!.first)
        assertEquals("glsk_2", p.current("bia", now)!!.first)
        assertEquals("a da Ana não volta", "glsk_3", p.current("ana", now)!!.first)
    }

    @Test fun outraConta_semRede_ficaSemCredencial_emVezDeUsarADaAnterior() = runBlocking {
        val p = provider()
        p.current("ana", now)
        offline = true
        assertNull(p.current("bia", now))
        assertNull(p.current("bia", now + 1))
        assertEquals("falha não é repetida a cada leitura", 2, requests)
    }

    @Test fun guardadaPorVersaoAntiga_semDono_ehJogadaFora() = runBlocking {
        saved.edit().putString("key", "glsk_velha").putLong("expiresAt", now + month).commit()
        assertEquals("glsk_1", provider().current("ana", now)!!.first)
    }

    @Test fun saiuDaConta_esquece() = runBlocking {
        val p = provider()
        p.current("ana", now)
        p.clear()
        assertEquals(emptyMap<String, Any?>(), saved.all)
        assertEquals("glsk_2", p.current("ana", now)!!.first)
    }
}
