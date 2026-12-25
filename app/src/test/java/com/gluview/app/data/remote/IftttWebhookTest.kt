package com.gluview.app.data.remote

import android.app.Application
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
import java.io.IOException

/** O botão "Testar" só diz que deu certo quando o IFTTT aceitou. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IftttWebhookTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var client: IftttWebhookClient
    private val urls = mutableListOf<String>()
    private var code = 200

    @Before fun setUp() {
        store = ReadingStore(tmp.root)
        client = IftttWebhookClient(store.context, store.prefs).also {
            it.http = OkHttpClient.Builder().addInterceptor { chain ->
                urls += chain.request().url.toString()
                if (code == 0) throw IOException("sem internet")
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x").body("".toResponseBody()).build()
            }.build()
        }
    }

    @After fun tearDown() = store.close()

    @Test fun `aceito, recusado e sem internet`() = runBlocking {
        assertTrue(client.triggerTest(" chave ", "gluview_"))
        assertEquals("https://maker.ifttt.com/trigger/gluview_test/with/key/chave", urls.single())
        code = 401; assertFalse(client.triggerTest("errada", "gluview_"))
        code = 0; assertFalse(client.triggerTest("chave", "gluview_"))
    }

    @Test fun `sem chave nem tenta, e o prefixo nao muda o endereco`() = runBlocking {
        assertFalse(client.triggerTest("  ", "gluview_")); assertTrue(urls.isEmpty())
        assertTrue(client.triggerTest("chave", "casa/sala "))
        assertEquals("https://maker.ifttt.com/trigger/casa%2Fsalatest/with/key/chave", urls.single())
    }
}
