package com.termoak.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cable
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.termoak.app.R
import com.termoak.app.TermoakApp
import com.termoak.app.term.SERIAL_BAUD_RATES
import com.termoak.app.term.SerialPort
import com.termoak.app.term.SerialTerminal
import com.termoak.app.term.TermState
import kotlinx.coroutines.flow.MutableStateFlow

object SerialUi {
    /** The dialog to choose a serial port is open (the + menu, the command palette, the banner). */
    val choosing = MutableStateFlow(false)
}

/** Chooses a USB serial port and its speed, and opens it as a terminal. */
@Composable
fun SerialPortDialog(app: TermoakApp, onDismiss: () -> Unit, onOpened: () -> Unit) {
    val ports by app.serial.ports.collectAsState()
    var baud by remember { mutableIntStateOf(app.prefs.serialBaud) }
    LaunchedEffect(Unit) { app.serial.watch() }
    SerialPortForm(ports, baud, onBaud = { baud = it }, onDismiss = onDismiss) { port ->
        app.prefs.serialBaud = baud
        onDismiss()
        app.sessions.openSerial(app.serial, port, baud)
        onOpened()
    }
}

/** The dialog with its data (the screenshot tests draw it [inline]). */
@Composable
fun SerialPortForm(
    ports: List<SerialPort>,
    baud: Int,
    onBaud: (Int) -> Unit,
    inline: Boolean = false,
    onDismiss: () -> Unit,
    onOpen: (SerialPort) -> Unit,
) {
    var picked by remember { mutableStateOf<SerialPort?>(null) }
    val port = picked?.takeIf { it in ports } ?: ports.firstOrNull()
    MaybeInlineDialog(
        inline = inline,
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Cable, null) },
        title = { Text(stringResource(R.string.serial_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ports.isEmpty()) {
                    Text(stringResource(R.string.serial_none))
                    Text(
                        stringResource(R.string.serial_none_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    ports.forEach { p ->
                        Row(
                            Modifier.fillMaxWidth().selectable(selected = p == port) { picked = p }.testTag("serial-port"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = p == port, onClick = null, modifier = Modifier.padding(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.label, style = MaterialTheme.typography.bodyLarge)
                                Text(p.chip, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Picker(
                        stringResource(R.string.serial_speed), stringResource(R.string.serial_baud, baud), null,
                        SERIAL_BAUD_RATES.map { it to stringResource(R.string.serial_baud, it) },
                    ) { onBaud(it) }
                    Text(
                        stringResource(R.string.serial_line_settings), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { port?.let(onOpen) }, enabled = port != null, modifier = Modifier.testTag("serial-open")) {
                Text(stringResource(R.string.serial_open))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

/** "CP2102 · Open" in Hosts while a serial adapter is plugged in and has no terminal. */
@Composable
fun SerialBanner(app: TermoakApp) {
    if (!app.serial.available) return
    LaunchedEffect(Unit) { app.serial.watch() }
    val ports by app.serial.ports.collectAsState()
    val open by app.sessions.list.collectAsState()
    var dismissed by rememberSaveable { mutableStateOf("") }
    val port = ports.firstOrNull { p ->
        p.device != dismissed && open.none { it is SerialTerminal && it.port.sameAs(p) && it.state.value !is TermState.Closed }
    } ?: return
    SerialBannerCard(port, onDismiss = { dismissed = port.device }) { SerialUi.choosing.value = true }
}

@Composable
internal fun SerialBannerCard(port: SerialPort, onDismiss: () -> Unit, onOpen: () -> Unit) {
    CardBox {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Cable, null, tint = MaterialTheme.colorScheme.primary)
            Text(
                stringResource(R.string.serial_banner, port.name), Modifier.weight(1f).padding(horizontal = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = onOpen, modifier = Modifier.testTag("serial-banner-open")) { Text(stringResource(R.string.serial_open)) }
            IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, stringResource(R.string.common_close)) }
        }
    }
}
