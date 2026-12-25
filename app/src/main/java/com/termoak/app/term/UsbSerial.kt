package com.termoak.app.term

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.Ch34xSerialDriver
import com.hoho.android.usbserial.driver.Cp21xxSerialDriver
import com.hoho.android.usbserial.driver.FtdiSerialDriver
import com.hoho.android.usbserial.driver.ProlificSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.termoak.app.R
import com.termoak.app.UiText
import com.termoak.app.uiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * The USB-serial adapters and boards plugged into the phone (USB OTG), with
 * the drivers of usb-serial-for-android (third_party/): FTDI, CP210x, CH34x,
 * PL2303 and CDC ACM (Arduino, Raspberry Pi Pico, many consoles).
 */
class UsbSerial(context: Context) : SerialPorts {
    private val app = context.applicationContext
    private val manager: UsbManager? by lazy { app.getSystemService(UsbManager::class.java) }
    private val prober by lazy { UsbSerialProber.getDefaultProber() }

    override val available: Boolean by lazy { app.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST) && manager != null }

    private val _ports = MutableStateFlow<List<SerialPort>>(emptyList())
    /** What is plugged in now (kept up to date after the first [watch]). */
    val ports: StateFlow<List<SerialPort>> = _ports
    private val links = CopyOnWriteArrayList<UsbLink>()
    private var watching = false

    private val plugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                val gone = intent.device()?.deviceName
                links.filter { it.device == gone }.forEach { it.lost(uiText(R.string.serial_unplugged)) }
            }
            refresh()
        }
    }

    /** Follows what is plugged and unplugged (main thread). */
    fun watch() {
        if (!available) return
        if (!watching) {
            watching = true
            val filter = IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
            ContextCompat.registerReceiver(app, plugged, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        refresh()
    }

    fun refresh() {
        _ports.value = list()
    }

    override fun list(): List<SerialPort> = runCatching {
        drivers().flatMap { (device, driver) -> driver.ports.indices.map { portOf(device, driver, it) } }
    }.getOrDefault(emptyList())

    private fun drivers(): List<Pair<UsbDevice, UsbSerialDriver>> =
        manager?.deviceList?.values.orEmpty().sortedBy { it.deviceName }.mapNotNull { d ->
            // Security keys and phones have CDC-like interfaces the prober may stumble on: one bad device is not all of them.
            runCatching { prober.probeDevice(d) }.getOrNull()?.takeIf { it.ports.isNotEmpty() }?.let { d to it }
        }

    override suspend fun open(port: SerialPort, baud: Int, onData: (ByteArray) -> Unit, onLost: (UiText) -> Unit): SerialLink {
        val usb = manager ?: throw SerialException(uiText(R.string.serial_not_found))
        val found = drivers()
        // Plugged again it has another name: the same port of the same model.
        val (device, driver) = found.firstOrNull { it.first.deviceName == port.device && portOf(it.first, it.second, port.index).sameAs(port) }
            ?: found.firstOrNull { port.index < it.second.ports.size && portOf(it.first, it.second, port.index).sameAs(port) }
            ?: throw SerialException(uiText(R.string.serial_not_found))
        if (!usb.hasPermission(device) && !askPermission(usb, device)) throw SerialException(uiText(R.string.serial_no_permission))
        return withContext(Dispatchers.IO) {
            val connection = runCatching { usb.openDevice(device) }.getOrNull() ?: throw SerialException(uiText(R.string.serial_busy))
            val serial = driver.ports[port.index]
            try {
                serial.open(connection)
                serial.setParameters(baud, UsbSerialPort.DATABITS_8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                // Consoles wait for a terminal to be there; some adapters have no such lines.
                runCatching { serial.dtr = true }
                runCatching { serial.rts = true }
            } catch (e: Exception) {
                Log.w(TAG, "could not open the serial port", e)
                runCatching { serial.close() }
                runCatching { connection.close() }
                throw SerialException(
                    if (e is UnsupportedOperationException) uiText(R.string.serial_speed_unsupported, baud)
                    else uiText(R.string.serial_open_failed, e.message ?: e.javaClass.simpleName),
                )
            }
            UsbLink(device.deviceName, serial, connection, onData, onLost).also {
                links += it
                it.start()
            }
        }
    }

    /** Android's own dialog: "Allow Termoak to access …?". */
    private suspend fun askPermission(usb: UsbManager, device: UsbDevice): Boolean = withTimeoutOrNull(PERMISSION_WAIT_MS) {
        suspendCancellableCoroutine { answer ->
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.device()?.deviceName != device.deviceName) return
                    runCatching { app.unregisterReceiver(this) }
                    if (answer.isActive) answer.resume(usb.hasPermission(device))
                }
            }
            ContextCompat.registerReceiver(app, receiver, IntentFilter(ACTION_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED)
            answer.invokeOnCancellation { runCatching { app.unregisterReceiver(receiver) } }
            // Mutable: Android adds the device and the answer. Only for this app (explicit package).
            val reply = PendingIntent.getBroadcast(app, 0, Intent(ACTION_PERMISSION).setPackage(app.packageName), PendingIntent.FLAG_MUTABLE)
            usb.requestPermission(device, reply)
        }
    } ?: false

    /** A port with its two threads: one waits for data, the other writes what is typed. */
    private inner class UsbLink(
        val device: String,
        private val serial: UsbSerialPort,
        private val connection: UsbDeviceConnection,
        private val onData: (ByteArray) -> Unit,
        private val onLost: (UiText) -> Unit,
    ) : SerialLink {
        private val open = AtomicBoolean(true)
        private val typed = LinkedBlockingQueue<ByteArray>()

        fun start() {
            Thread({ read() }, "termoak-serial-read").start()
            Thread({ send() }, "termoak-serial-write").start()
        }

        private fun read() {
            val buffer = ByteArray(READ_BUFFER)
            try {
                while (open.get()) {
                    // 0: waits until there is something (close() wakes it up).
                    val n = serial.read(buffer, 0)
                    if (n > 0 && open.get()) onData(buffer.copyOf(n))
                }
            } catch (e: Exception) {
                lost(uiText(R.string.serial_lost, e.message ?: e.javaClass.simpleName))
            }
        }

        private fun send() {
            try {
                while (open.get()) {
                    val bytes = typed.take()
                    if (bytes.isNotEmpty() && open.get()) serial.write(bytes, WRITE_TIMEOUT_MS)
                }
            } catch (e: IOException) {
                lost(uiText(R.string.serial_lost, e.message ?: e.javaClass.simpleName))
            }
        }

        override fun write(bytes: ByteArray) {
            if (open.get()) typed.put(bytes)
        }

        /** The cable was pulled out, or the device failed: said once. */
        fun lost(why: UiText) {
            if (!open.compareAndSet(true, false)) return
            shut()
            onLost(why)
        }

        override fun close() {
            if (open.compareAndSet(true, false)) shut()
        }

        private fun shut() {
            links -= this
            // Wakes the writer up.
            typed.put(ByteArray(0))
            // USB transfers: not on the main thread.
            Thread({
                runCatching { serial.close() }
                runCatching { connection.close() }
            }, "termoak-serial-close").start()
        }
    }

    companion object {
        private const val TAG = "UsbSerial"
        private const val ACTION_PERMISSION = "com.termoak.USB_SERIAL_PERMISSION"
        private const val PERMISSION_WAIT_MS = 120_000L
        private const val WRITE_TIMEOUT_MS = 5000
        private const val READ_BUFFER = 4096

        private fun Intent.device(): UsbDevice? = androidx.core.content.IntentCompat.getParcelableExtra(this, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)

        internal fun portOf(device: UsbDevice, driver: UsbSerialDriver, index: Int): SerialPort {
            val chip = when (driver) {
                is FtdiSerialDriver -> "FTDI"
                is Cp21xxSerialDriver -> "CP210x"
                is Ch34xSerialDriver -> "CH34x"
                is ProlificSerialDriver -> "PL2303"
                is CdcAcmSerialDriver -> "CDC"
                else -> "USB"
            }
            val name = device.productName?.trim().orEmpty().ifEmpty { listOfNotNull(device.manufacturerName?.trim()?.ifEmpty { null }, chip).joinToString(" ") }
            return SerialPort(device.deviceName, device.vendorId, device.productId, index, driver.ports.size, name, chip)
        }
    }
}
