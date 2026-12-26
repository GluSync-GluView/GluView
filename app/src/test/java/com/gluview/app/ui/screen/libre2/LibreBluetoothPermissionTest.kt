package com.gluview.app.ui.screen.libre2

import android.app.Application
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.data.sensor.BluetoothAccess
import com.gluview.app.ui.screen.sensorsetup.rememberBluetoothPermission
import com.gluview.app.ui.theme.GluViewTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Libre sem a permissão de Bluetooth: pede uma vez, a recusa mostra texto e botão, e a ativação só aparece depois de permitir. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR-w411dp-h891dp")
class LibreBluetoothPermissionTest {
    @get:Rule val compose = createComposeRule()
    private val app: Application = ApplicationProvider.getApplicationContext()
    private var requests = 0
    private var arrived = 0
    /** O que a pessoa responde ao pedido do Android. */
    private var answer = false

    private val owner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                requests++
                if (answer) shadowOf(app).grantPermissions(*BluetoothAccess.permissions)
                @Suppress("UNCHECKED_CAST")
                dispatchResult(requestCode, BluetoothAccess.permissions.associateWith { answer } as O)
            }
        }
    }

    @Before fun setUp() = shadowOf(app).denyPermissions(*BluetoothAccess.permissions)

    private fun open(askOnOpen: Boolean = true) = compose.setContent {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
            GluViewTheme {
                val bluetooth = rememberBluetoothPermission(askOnOpen) { arrived++ }
                Libre2ActivationContent(Libre2ActivationUiState(), usable = true, onBack = {}, onStartNfc = {}, onStopNfc = {}, onOpenCalibration = {},
                    onForget = {}, bluetoothAllowed = bluetooth.allowed, onAllowBluetooth = bluetooth.ask)
            }
        }
    }

    @Test fun `recusou - texto e botao no lugar da ativacao, sem pedir em laco`() {
        open()
        compose.waitForIdle()
        assertEquals("pede sozinho uma vez só", 1, requests)
        compose.onNodeWithText("nenhuma leitura chega ao GluView", substring = true).assertExists()
        compose.onNodeWithText("Encostar", substring = true).assertDoesNotExist()
        answer = true
        compose.onNodeWithText("Permitir").performClick()
        compose.waitForIdle()
        assertEquals(2, requests); assertEquals(1, arrived)
        compose.onNodeWithText("nenhuma leitura chega ao GluView", substring = true).assertDoesNotExist()
    }

    @Test fun `aceitou - segue para a ativacao`() {
        answer = true
        open()
        compose.waitForIdle()
        assertEquals(1, requests); assertEquals(1, arrived)
        compose.onNodeWithText("Permitir").assertDoesNotExist()
    }

    @Test fun `ja tinha a permissao - nao pede nada`() {
        shadowOf(app).grantPermissions(*BluetoothAccess.permissions)
        open()
        compose.waitForIdle()
        assertEquals(0, requests); assertEquals(0, arrived)
    }
}
