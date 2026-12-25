package com.termoak.app.term

import android.app.Application
import android.os.Looper
import com.termoak.app.EngineObjects
import com.termoak.app.R
import com.termoak.app.UiText
import com.termoak.app.store.FakeLineTracker
import com.termoak.app.store.FakeScreen
import com.termoak.app.store.FakeWatcher
import com.termoak.app.uiText
import com.termoak.ffi.ScreenEvent
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A terminal on a serial port: opening, typing, unplugging and closing (with a stand-in adapter). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SerialTerminalTest {
    private val shown = StringBuilder()
    private val port = SerialPort("/dev/bus/usb/001/002", 0x10c4, 0xea60, 0, 1, "CP2102 USB to UART Bridge Controller", "CP210x")

    private class FakeLink : SerialLink {
        val typed = StringBuilder()
        var closed = 0
        override fun write(bytes: ByteArray) {
            typed.append(String(bytes))
        }
        override fun close() {
            closed++
        }
    }

    private class FakePorts : SerialPorts {
        /** What opening gives: held until the test decides. */
        val opening = ArrayDeque<CompletableDeferred<SerialLink>>()
        val bauds = mutableListOf<Int>()
        var onData: (ByteArray) -> Unit = {}
        var onLost: (UiText) -> Unit = {}
        override val available = true
        override fun list() = emptyList<SerialPort>()
        override suspend fun open(port: SerialPort, baud: Int, onData: (ByteArray) -> Unit, onLost: (UiText) -> Unit): SerialLink {
            bauds += baud
            this.onData = onData
            this.onLost = onLost
            return CompletableDeferred<SerialLink>().also { opening += it }.await()
        }
    }

    @Before
    fun setUp() {
        EngineObjects.newScreen = {
            object : FakeScreen() {
                override fun feed(data: ByteArray): List<ScreenEvent> {
                    shown.append(String(data))
                    return emptyList()
                }
            }
        }
        EngineObjects.newWatcher = { FakeWatcher() }
        EngineObjects.newLineTracker = { FakeLineTracker() }
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun opensTypesAndCloses() {
        val ports = FakePorts()
        val t = SerialTerminal(ports, port, 9600)
        t.start()
        settle()
        assertTrue(t.state.value is TermState.Connecting)
        // Nothing is typed before it is open.
        t.write("x".toByteArray())
        val link = FakeLink()
        ports.opening.removeFirst().complete(link)
        settle()
        assertEquals(TermState.Running, t.state.value)
        assertEquals(listOf(9600), ports.bauds)
        ports.onData("Router>".toByteArray())
        t.write("enable\r".toByteArray())
        assertEquals("Router>", shown.toString())
        assertEquals("enable\r", link.typed.toString())
        assertFalse(t.persistent)
        assertEquals(null, t.hostId)
        t.close()
        settle()
        assertEquals(1, link.closed)
        // What the adapter still had for a closed tab goes nowhere.
        ports.onData("late".toByteArray())
        assertEquals("Router>", shown.toString())
    }

    @Test
    fun unpluggedAndBack() {
        val ports = FakePorts()
        val t = SerialTerminal(ports, port, 115_200)
        t.start()
        settle()
        val first = FakeLink()
        ports.opening.removeFirst().complete(first)
        settle()
        val lost = ports.onLost
        lost(uiText(R.string.serial_unplugged))
        settle()
        assertTrue(t.state.value is TermState.Closed)
        assertEquals(1, first.closed)
        t.reconnect()
        settle()
        val second = FakeLink()
        ports.opening.removeFirst().complete(second)
        settle()
        assertEquals(TermState.Running, t.state.value)
        // The first adapter's farewell arrives late: the new terminal goes on.
        lost(uiText(R.string.serial_unplugged))
        settle()
        assertEquals(TermState.Running, t.state.value)
        assertEquals(0, second.closed)
    }

    @Test
    fun saysWhyItDoesNotOpen() {
        val ports = FakePorts()
        val t = SerialTerminal(ports, port, 9600)
        t.start()
        settle()
        ports.opening.removeFirst().completeExceptionally(SerialException(uiText(R.string.serial_no_permission)))
        settle()
        assertEquals(TermState.Closed(uiText(R.string.serial_no_permission)), t.state.value)
    }

    @Test
    fun theSamePortPluggedAgain() {
        assertTrue(port.sameAs(port.copy(device = "/dev/bus/usb/001/007")))
        assertFalse(port.sameAs(port.copy(productId = 0xea70)))
        assertEquals("CP2102 USB to UART Bridge Controller", port.label)
        assertEquals("FT2232H (2)", SerialPort("d", 1, 2, 1, 2, "FT2232H", "FTDI").label)
        assertEquals(SERIAL_BAUD_RATES.sorted().distinct(), SERIAL_BAUD_RATES)
    }
}
