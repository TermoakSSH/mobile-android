package com.termoak.app.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.termoak.app.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The "Mosh" fields of a host and of a group. PNGs in app/build/screenshots/mosh/. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp-port-xxhdpi")
class MoshScreenshotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun show(dark: Boolean, content: @Composable () -> Unit) = rule.setContent {
        MaterialTheme(if (dark) darkColorScheme() else MaterialTheme.colorScheme) {
            Box(Modifier.background(MaterialTheme.colorScheme.surface).padding(12.dp)) { content() }
        }
    }

    private fun save(name: String) {
        rule.waitForIdle()
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        File("build/screenshots/mosh/$name.png").apply { parentFile!!.mkdirs() }
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun text(id: Int) = rule.activity.getString(id)

    @Test
    fun host() {
        var mosh by mutableStateOf<Boolean?>(null)
        var indirect by mutableStateOf(true)
        show(dark = false) {
            FormSection("Advanced") {
                MoshFields(mosh, { mosh = it }, "", {}, inherited = false, inheritedPorts = null, card = true, indirect = indirect)
            }
        }
        // SSH only: neither ports nor a warning about the way to the host.
        rule.onNodeWithText(text(R.string.mosh_ports)).assertDoesNotExist()
        rule.onNodeWithTag("mosh-route").assertDoesNotExist()
        save("host-off")
        mosh = true
        rule.waitForIdle()
        rule.onNodeWithTag("mosh-route").assertIsDisplayed()
        save("host-on-indirect")
        indirect = false
        rule.waitForIdle()
        rule.onNodeWithTag("mosh-route").assertDoesNotExist()
        save("host-on")
    }

    @Test
    @Config(qualifiers = "+es")
    fun fromItsGroup() {
        show(dark = true) {
            FormSection("Advanced") {
                MoshFields(
                    null, {}, "60001-", {}, inherited = true, inheritedPorts = "60000:60010", card = true,
                    error = text(R.string.mosh_error_ports),
                )
            }
        }
        rule.onNodeWithText(text(R.string.mosh_error_ports)).assertIsDisplayed()
        save("host-inherited-error-es")
    }

    @Test
    fun group() {
        show(dark = true) {
            Column { MoshFields(true, {}, "60000:60010", {}, inherited = false, inheritedPorts = null, card = false) }
        }
        rule.onNodeWithText("60000:60010").assertIsDisplayed()
        save("group-on")
    }
}
