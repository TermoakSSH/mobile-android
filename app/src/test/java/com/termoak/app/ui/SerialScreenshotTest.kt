package com.termoak.app.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.termoak.app.R
import com.termoak.app.term.SerialPort
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The serial port dialog and its notice in Hosts. PNGs in app/build/screenshots/serial/. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp-port-xxhdpi")
class SerialScreenshotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val cp = SerialPort("a", 0x10c4, 0xea60, 0, 1, "CP2102 USB to UART Bridge Controller", "CP210x")
    private val ft = SerialPort("b", 0x0403, 0x6010, 1, 2, "FT2232H", "FTDI")

    private fun show(dark: Boolean, content: @Composable () -> Unit) = rule.setContent {
        MaterialTheme(if (dark) darkColorScheme() else MaterialTheme.colorScheme) {
            Box(Modifier.background(MaterialTheme.colorScheme.surface).padding(12.dp)) { content() }
        }
    }

    private fun save(name: String) {
        rule.waitForIdle()
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        File("build/screenshots/serial/$name.png").apply { parentFile!!.mkdirs() }
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun choosesAPort() {
        var opened: SerialPort? = null
        show(dark = false) { SerialPortForm(listOf(cp, ft), 115_200, onBaud = {}, inline = true, onDismiss = {}) { opened = it } }
        save("ports")
        rule.onNodeWithText("FT2232H (2)").performClick()
        rule.onNodeWithTag("serial-open").performClick()
        assertEquals(ft, opened)
    }

    @Test
    @Config(qualifiers = "+es")
    fun nothingPluggedIn() {
        show(dark = true) { SerialPortForm(emptyList(), 9600, onBaud = {}, inline = true, onDismiss = {}) {} }
        rule.onNodeWithTag("serial-open").assertIsNotEnabled()
        save("none-es")
    }

    @Test
    fun notice() {
        var open = 0
        show(dark = true) { SerialBannerCard(cp, onDismiss = {}) { open++ } }
        save("banner")
        rule.onNodeWithText(rule.activity.getString(R.string.serial_open)).performClick()
        assertEquals(1, open)
    }
}
