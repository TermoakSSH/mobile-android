package com.termoak.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.termoak.app.R
import com.termoak.app.UiText
import com.termoak.app.asString
import com.termoak.app.data.HostMetrics
import com.termoak.app.data.HostOpsApi
import com.termoak.app.data.OpsRules
import com.termoak.app.toUiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** [block], with its error as a value (a cancellation is not one). */
internal suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

/**
 * CPU, memory, disk and network of a server under the terminal bar, read
 * every few seconds while the app is on screen. It backs off when the
 * server does not answer and stops when asking again cannot help.
 */
@Composable
internal fun LiveMonitorStrip(api: HostOpsApi, onClose: () -> Unit) {
    var metrics by remember(api) { mutableStateOf<HostMetrics?>(null) }
    var rate by remember(api) { mutableStateOf<Pair<Double, Double>?>(null) }
    var error by remember(api) { mutableStateOf<UiText?>(null) }
    var expanded by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(api) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var failures = 0
            while (true) {
                val read = attempt { api.metrics() }
                read.onSuccess {
                    rate = OpsRules.netRate(metrics, it)
                    metrics = it
                    error = null
                    failures = 0
                }.onFailure {
                    error = it.toUiText(R.string.ops_monitor_stale)
                    if (OpsRules.isFinal(it)) return@repeatOnLifecycle
                    failures++
                }
                delay(OpsRules.pollDelayMs(failures))
            }
        }
    }
    MonitorStrip(metrics, rate, error, expanded, onExpand = { expanded = !expanded }, onClose = onClose)
}

/** What [LiveMonitorStrip] shows (also drawn alone by the tests). */
@Composable
internal fun MonitorStrip(
    metrics: HostMetrics?,
    rate: Pair<Double, Double>?,
    error: UiText?,
    expanded: Boolean,
    onExpand: () -> Unit,
    onClose: () -> Unit,
) {
    val small = MaterialTheme.typography.labelSmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (metrics == null) {
                    Text(
                        error?.asString() ?: stringResource(R.string.ops_monitor_loading), Modifier.weight(1f).padding(vertical = 6.dp),
                        style = small, color = if (error != null) MaterialTheme.colorScheme.error else muted,
                        maxLines = 3, overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Old numbers are not shown as if they were current.
                        if (error != null) Text(stringResource(R.string.ops_monitor_stale), style = small, color = Brand.Amber)
                        val disk = metrics.disks.firstOrNull { it.mount == "/" } ?: metrics.disks.firstOrNull()
                        val memory = metrics.memTotalBytes?.takeIf { it > 0 }?.let { total -> metrics.memUsedBytes?.let { it * 100f / total } }
                        Metric("CPU", metrics.cpuPercent)
                        Metric("RAM", memory)
                        if (disk != null) Metric(if (disk.mount == "/") stringResource(R.string.ops_monitor_disk) else disk.mount, disk.usedPercent)
                        metrics.load1?.let { Text(stringResource(R.string.ops_monitor_load, "%.2f".format(it)), style = small, color = muted) }
                        rate?.let { (rx, tx) -> Text("↓ ${OpsRules.bytes(rx)}/s  ↑ ${OpsRules.bytes(tx)}/s", style = small, color = muted) }
                    }
                    TextButton(onClick = onExpand) {
                        Text(stringResource(if (expanded) R.string.ops_monitor_less else R.string.ops_monitor_details), style = small)
                    }
                }
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, stringResource(R.string.ops_monitor_close), Modifier.size(16.dp)) }
            }
            if (expanded && metrics != null) {
                HorizontalDivider()
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    error?.let { Text(it.asString(), style = small, color = MaterialTheme.colorScheme.error) }
                    val about = listOfNotNull(
                        metrics.hostname.ifBlank { null }, metrics.os.ifBlank { null },
                        metrics.uptimeSecs?.let { stringResource(R.string.ops_monitor_uptime, OpsRules.uptime(it)) },
                        metrics.memTotalBytes?.let { "RAM ${OpsRules.bytes(metrics.memUsedBytes)} / ${OpsRules.bytes(it)}" },
                    )
                    Text(about.joinToString(" · "), style = small)
                    if (metrics.disks.isNotEmpty()) Heading(stringResource(R.string.ops_monitor_disks))
                    metrics.disks.forEach {
                        DetailLine(it.mount, "${OpsRules.bytes(it.usedBytes)} / ${OpsRules.bytes(it.totalBytes)} · ${"%.0f".format(it.usedPercent)} %")
                    }
                    if (metrics.topProcesses.isNotEmpty()) Heading(stringResource(R.string.ops_monitor_top_processes))
                    metrics.topProcesses.take(5).forEach {
                        DetailLine("${it.command} · ${it.user} · PID ${it.pid}", "CPU ${"%.1f".format(it.cpuPercent)} % · RAM ${"%.1f".format(it.memPercent)} %")
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun Metric(name: String, percent: Float?) {
    val color = when {
        percent == null -> MaterialTheme.colorScheme.onSurfaceVariant
        percent >= 90 -> MaterialTheme.colorScheme.error
        percent >= 75 -> Brand.Amber
        else -> Color.Unspecified
    }
    Text(name + " " + (percent?.let { "%.0f %%".format(it) } ?: "—"), style = MaterialTheme.typography.labelSmall, color = color)
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DetailLine(name: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            name, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(value, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
