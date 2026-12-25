package com.gluview.app.data.remote

import android.app.Application
import com.gluview.app.data.remote.auth.TokenRefreshCoordinator
import com.gluview.app.data.remote.auth.TokenRefreshCoordinator.RefreshOutcome
import com.gluview.app.testing.FakeAndroidKeyStore
import com.gluview.app.testing.ReadingStore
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
        store.prefs.saveTokens("velho", "renovacao", 0L)
        val refresher = TokenRefreshCoordinator(store.prefs, store.api)
        for ((code, expired) in listOf(400 to true, 401 to true, 403 to true, 408 to false, 425 to false, 429 to false, 500 to false, 503 to false)) {
            store.cloud = { _, _ -> throw HttpException(Response.error<Any>(code, "".toResponseBody())) }
            val r = refresher.refresh("velho")
            assertEquals("HTTP $code", expired, r is RefreshOutcome.Invalid)
            if (!expired) assertTrue("HTTP $code", r is RefreshOutcome.NetworkError)
        }
    }
}
