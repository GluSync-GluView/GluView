package com.gluview.app.data.datastore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.security.KeyStoreException

/** Auditoria 28 (AUD-040): o arquivo cifrado que não abre é recriado em vez de fechar o app. */
class SecurePrefsRecoveryTest {

    @Test fun abreDePrimeiraSemApagarNada() {
        val steps = mutableListOf<String>()
        val result = openWithRecovery(open = { "ok" }, resets = listOf({ steps += "retry" }, { steps += "delete" }))
        assertEquals("ok", result)
        assertEquals(emptyList<String>(), steps)
    }

    @Test fun falhaPassageiraAbreNaSegundaTentativaSemApagar() {
        val steps = mutableListOf<String>()
        var calls = 0
        val result = openWithRecovery(
            open = { if (++calls == 1) throw KeyStoreException("ocupado") else "ok" },
            resets = listOf({ steps += "retry" }, { steps += "delete" })
        )
        assertEquals("ok", result)
        assertEquals(listOf("retry"), steps)
    }

    @Test fun arquivoVindoDeOutroAparelhoEApagadoERecriado() {
        val steps = mutableListOf<String>()
        val failures = mutableListOf<Int>()
        var deleted = false
        val result = openWithRecovery(
            open = { if (!deleted) throw IOException("o conjunto de chaves não decifra") else "novo" },
            resets = listOf({ steps += "retry" }, { steps += "delete"; deleted = true }),
            onFailure = { attempt, _ -> failures += attempt }
        )
        assertEquals("novo", result)
        assertEquals(listOf("retry", "delete"), steps)
        assertEquals(listOf(0, 1), failures)
    }

    @Test fun semPassoSobrandoAFalhaSobeComoAntes() {
        val error = IllegalStateException("Keystore fora do ar")
        try {
            openWithRecovery<String>(open = { throw error }, resets = listOf({}, {}))
            fail("devia lançar")
        } catch (e: IllegalStateException) {
            assertSame(error, e)
        }
    }

    @Test fun passoQueFalhaNaoImpedeANovaTentativa() {
        var calls = 0
        val result = openWithRecovery(
            open = { if (++calls < 3) throw IOException("x") else "ok" },
            resets = listOf({ throw RuntimeException("apagar falhou") }, {})
        )
        assertEquals("ok", result)
        assertEquals(3, calls)
    }
}
