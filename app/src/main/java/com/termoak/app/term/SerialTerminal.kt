package com.termoak.app.term

import com.termoak.app.R
import com.termoak.app.UiText
import com.termoak.app.uiText
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A serial port on USB: an adapter, or a board that has its own. */
data class SerialPort(
    /** Where it is plugged now (Android's device name; it changes when it is plugged again). */
    val device: String,
    val vendorId: Int,
    val productId: Int,
    /** Which of the device's ports (from 0), of [ports]. */
    val index: Int,
    val ports: Int,
    /** What the device calls itself ("CP2102 USB to UART Bridge Controller"), or its chip. */
    val name: String,
    /** The kind of chip: "FTDI", "CP210x", "CH34x", "PL2303" or "CDC". */
    val chip: String,
) {
    /** The name with its port when the device has several. */
    val label: String get() = if (ports > 1) "$name (${index + 1})" else name

    /** The same port of the same model, also after plugging it again. */
    fun sameAs(o: SerialPort): Boolean = vendorId == o.vendorId && productId == o.productId && index == o.index
}

/** An open port. */
interface SerialLink {
    /** Queues [bytes] (any thread). */
    fun write(bytes: ByteArray)
    fun close()
}

/** Why a port could not be opened, or was lost. */
class SerialException(val text: UiText) : Exception()

/** The serial ports plugged into the phone ([UsbSerial]; the tests have their own). */
interface SerialPorts {
    /** This phone can use USB devices. */
    val available: Boolean
    fun list(): List<SerialPort>

    /**
     * Opens [port] (asking Android's permission the first time) at [baud],
     * always 8N1 and without flow control, like the desktop app.
     * [onData] and [onLost] arrive on the port's own threads.
     */
    suspend fun open(port: SerialPort, baud: Int, onData: (ByteArray) -> Unit, onLost: (UiText) -> Unit): SerialLink
}

/** Speeds offered (baud), the desktop's. */
val SERIAL_BAUD_RATES = listOf(300, 1200, 2400, 4800, 9600, 19_200, 38_400, 57_600, 115_200, 230_400, 460_800, 921_600, 1_500_000)

/**
 * A terminal on a serial port over USB: the console of a router or a switch,
 * a board... There is no host behind it: no files, tunnels or window size.
 */
class SerialTerminal(private val ports: SerialPorts, val port: SerialPort, val baud: Int) : TermSession(port.label, null) {
    @Volatile private var link: SerialLink? = null
    private var opening: Job? = null
    override val persistent = false

    override fun start() {
        if (link != null || opening?.isActive == true) return
        _state.value = TermState.Connecting(uiText(R.string.serial_opening, port.label, baud))
        // What comes from a port that was closed meanwhile is not for this terminal.
        val turn = Any()
        current = turn
        opening = scope.launch {
            try {
                val opened = ports.open(
                    port, baud,
                    onData = { if (current === turn) runCatching { output(it) } },
                    onLost = { why ->
                        if (current === turn) {
                            current = null
                            scope.launch {
                                closeLink()
                                _state.value = TermState.Closed(why)
                            }
                        }
                    },
                )
                if (current === turn) {
                    link = opened
                    _state.value = TermState.Running
                } else {
                    opened.close()
                }
            } catch (e: SerialException) {
                if (current === turn) _state.value = TermState.Closed(e.text)
            }
        }
    }

    /** The opening whose output counts. */
    @Volatile private var current: Any? = null

    override fun send(bytes: ByteArray) {
        link?.write(bytes)
    }

    /** A serial port has no window size. */
    override fun resizeRemote(cols: UInt, rows: UInt) = Unit

    override fun release() {
        current = null
        opening?.cancel()
        opening = null
        closeLink()
    }

    private fun closeLink() {
        val l = link ?: return
        link = null
        l.close()
    }
}
