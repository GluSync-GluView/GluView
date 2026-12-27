package com.gluview.app.data.remote

import android.app.Application
import com.gluview.app.data.remote.auth.TokenAuthenticator
import com.gluview.app.data.remote.auth.TokenRefreshCoordinator
import com.gluview.app.data.remote.auth.TokenRefreshCoordinator.RefreshOutcome
import com.gluview.app.data.remote.dto.TokenResponseDto
import com.gluview.app.testing.FakeAndroidKeyStore
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.HttpException
import retrofit2.Response

/** Servidor ocupado não é sessão expirada: ninguém precisa entrar de novo por causa dele. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TokenRefreshOutcomeTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore

    @Before fun setUp() { FakeAndroidKeyStore.install(); store = ReadingStore(tmp.root) }
    @After fun tearDown() = store.close()

    @Test fun `so uma recusa de verdade encerra a sessao`() = runBlocking<Unit> {
        val refresher = TokenRefreshCoordinator(store.prefs, store.api)
        for ((code, expired) in listOf(400 to true, 401 to true, 403 to true, 408 to false, 425 to false, 429 to false, 500 to false, 503 to false)) {
            store.prefs.saveTokens("velho", "renovacao-$code", 0L)
            store.cloud = { _, _ -> throw HttpException(Response.error<Any>(code, "".toResponseBody())) }
            val r = refresher.refresh("velho")
            assertEquals("HTTP $code", expired, r is RefreshOutcome.Invalid)
            if (!expired) assertTrue("HTTP $code", r is RefreshOutcome.NetworkError)
        }
    }

    @Test fun `sessao recusada nao e perguntada de novo a cada 5 minutos`() = runBlocking<Unit> {
        var calls = 0; var now = 0L
        val refresher = TokenRefreshCoordinator(store.prefs, store.api).apply { clock = { now } }
        store.cloud = { _, _ -> calls++; throw HttpException(Response.error<Any>(401, "".toResponseBody())) }
        store.prefs.saveTokens("velho", "renovacao", 0L)
        repeat(12) { assertTrue(refresher.refresh("velho") is RefreshOutcome.Invalid); now += 5 * 60_000L }
        assertEquals("uma vez por hora", 1, calls)
        assertTrue(refresher.refresh("velho") is RefreshOutcome.Invalid); assertEquals(2, calls)
        store.cloud = { _, _ -> calls++; TokenResponseDto("novo", "renovacao-3") }
        store.prefs.saveTokens("velho", "renovacao-2", 0L)
        assertEquals("entrou de novo: vale na hora", RefreshOutcome.Success("novo"), refresher.refresh("velho"))
    }

    @Test fun `renovacao que termina depois de sair ou trocar de conta nao traz a sessao de volta`() = runBlocking<Unit> {
        val refresher = TokenRefreshCoordinator(store.prefs, store.api)
        for (after in listOf("" to "", "acesso-b" to "renovacao-b")) {
            store.prefs.saveTokens("acesso-a", "renovacao-a", 0L)
            store.cloud = { _, _ ->
                runBlocking { store.prefs.clearSession(); if (after.first.isNotEmpty()) store.prefs.saveTokens(after.first, after.second, 0L) }
                TokenResponseDto("acesso-a2", "renovacao-a2")
            }
            assertTrue(refresher.refresh("acesso-a") is RefreshOutcome.NetworkError)
            assertEquals(after, store.prefs.accessToken.first() to store.prefs.refreshToken.first())
        }
    }

    @Test fun `chamada da conta anterior nao e repetida com o acesso da nova`() = runBlocking<Unit> {
        fun token(sub: String, n: Int) = "x." + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("{\"sub\":\"$sub\",\"n\":$n}".toByteArray()) + ".y"
        val authenticator = TokenAuthenticator(TokenRefreshCoordinator(store.prefs, store.api))
        fun refusedFor(token: String) = okhttp3.Response.Builder().code(401).message("").protocol(okhttp3.Protocol.HTTP_1_1)
            .request(okhttp3.Request.Builder().url("https://exemplo/entries").header("Authorization", "Bearer $token").build()).build()
        store.prefs.saveTokens(token("b", 2), "renovacao-b", 0L)
        assertEquals(null, authenticator.authenticate(null, refusedFor(token("a", 1))))
        assertEquals("Bearer ${token("b", 2)}", authenticator.authenticate(null, refusedFor(token("b", 1)))?.header("Authorization"))
    }
}
