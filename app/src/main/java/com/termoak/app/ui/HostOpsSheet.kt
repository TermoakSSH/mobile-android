package com.termoak.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.termoak.app.R
import com.termoak.app.data.CloudIntegrationInfo
import com.termoak.app.data.HostMetrics
import com.termoak.app.data.HostOpsApi
import com.termoak.app.data.HostOpsSnapshot
import com.termoak.ffi.AccountHandle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun formatBytes(b: Long?): String {
    if (b == null || b < 0) return "—"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = b.toDouble()
    var u = 0
    while (v >= 1024 && u < units.lastIndex) {
        v /= 1024.0
        u++
    }
    return if (v >= 100 || u == 0) "%.0f %s".format(v, units[u]) else "%.1f %s".format(v, units[u])
}

/**
 * Compact live agentless SSH server metrics strip rendered under the terminal
 * bar while enabled (CPU, RAM, disk, load, expandable top processes).
 */
@Composable
internal fun LiveMonitorStrip(
    handle: AccountHandle,
    hostId: String,
    onClose: () -> Unit,
) {
    val api = remember(handle) { HostOpsApi(handle) }
    var metrics by remember(hostId) { mutableStateOf<HostMetrics?>(null) }
    var error by remember(hostId) { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(false) }

    LaunchedEffect(handle, hostId) {
        while (true) {
            runCatching { api.metrics(hostId) }
                .onSuccess { metrics = it; error = null }
                .onFailure { error = it.message }
            delay(5000)
        }
    }

    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val m = metrics
                if (m == null) {
                    Text(
                        error ?: stringResource(R.string.ops_monitor_loading),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val cpu = m.cpuPercent?.let { "CPU %.1f%%".format(it) } ?: "CPU —"
                        val ram = if (m.memTotalBytes != null) "RAM ${formatBytes(m.memUsedBytes)}/${formatBytes(m.memTotalBytes)}" else "RAM —"
                        val rootDisk = m.disks.firstOrNull { it.mount == "/" } ?: m.disks.firstOrNull()
                        val disk = rootDisk?.let { "${it.mount} %.0f%%".format(it.usedPercent) } ?: "Disk —"
                        val load = m.load1?.let { "Load %.2f".format(it) } ?: ""
                        Text(cpu, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        Text(ram, style = MaterialTheme.typography.labelSmall)
                        Text(disk, style = MaterialTheme.typography.labelSmall)
                        if (load.isNotEmpty()) Text(load, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(
                            stringResource(if (expanded) R.string.ops_monitor_less else R.string.ops_monitor_details),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Outlined.Close, stringResource(R.string.common_close), Modifier.size(16.dp))
                }
            }
            if (expanded && metrics != null) {
                val m = metrics!!
                HorizontalDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    m.disks.forEach { d ->
                        Text(
                            "${d.mount}: ${formatBytes(d.usedBytes)} / ${formatBytes(d.totalBytes)} (%.0f%%)".format(d.usedPercent),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    m.topProcesses.take(5).forEach { p ->
                        Text(
                            "%.1f%% CPU  %.1f%% MEM  %s (%s)".format(p.cpuPercent, p.memPercent, p.command, p.user),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

/**
 * Bottom sheet for agentless Docker / Podman containers, systemd services, and
 * filtered live log viewer (`tail -f`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HostOpsSheet(
    handle: AccountHandle,
    hostId: String,
    title: String,
    onExecCommand: (String) -> Unit,
    onOpenTunnels: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val api = remember(handle) { HostOpsApi(handle) }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) } // 0=Ports, 1=Docker, 2=systemd, 3=Firewall, 4=Cron, 5=Tail
    var snapshot by remember { mutableStateOf<HostOpsSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var logText by remember { mutableStateOf<String?>(null) }
    var logFilter by remember { mutableStateOf("") }
    var portQuery by remember { mutableStateOf("") }
    var portLocalOnly by remember { mutableStateOf(false) }
    var sdQuery by remember { mutableStateOf("") }
    var sdFailedOnly by remember { mutableStateOf(false) }
    var sdSudo by remember { mutableStateOf(false) }
    var cronQuery by remember { mutableStateOf("") }
    var tailPath by remember { mutableStateOf("/var/log/syslog") }
    var tailFollow by remember { mutableStateOf(false) }

    fun reload() {
        loading = true
        error = null
        scope.launch {
            runCatching { api.ops(hostId) }
                .onSuccess { snapshot = it }
                .onFailure { error = it.message }
            loading = false
        }
    }

    LaunchedEffect(hostId) { reload() }

    LaunchedEffect(tab, tailFollow, tailPath) {
        if (tab == 5 && tailFollow && tailPath.isNotBlank()) {
            while (true) {
                runCatching { api.tailFile(hostId, tailPath.trim(), 200) }
                    .onSuccess { logText = it }
                    .onFailure { error = it.message }
                delay(2500)
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${stringResource(R.string.ops_short)} · $title", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { reload() }) { Icon(Icons.Outlined.Refresh, stringResource(R.string.ops_refresh)) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = tab == 0, onClick = { tab = 0; logText = null }, label = { Text(stringResource(R.string.ops_tab_ports)) })
                FilterChip(selected = tab == 1, onClick = { tab = 1; logText = null }, label = { Text("Docker") })
                FilterChip(selected = tab == 2, onClick = { tab = 2; logText = null }, label = { Text("systemd") })
                FilterChip(selected = tab == 3, onClick = { tab = 3; logText = null }, label = { Text(stringResource(R.string.ops_tab_firewall)) })
                FilterChip(selected = tab == 4, onClick = { tab = 4; logText = null }, label = { Text(stringResource(R.string.ops_tab_cron)) })
                FilterChip(selected = tab == 5, onClick = { tab = 5 }, label = { Text(stringResource(R.string.ops_tab_tail)) })
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

            when (tab) {
                0 -> {
                    val s = snapshot
                    if (loading && s == null) CircularProgressIndicator()
                    else if (s == null || !s.portsAvailable) Text(stringResource(R.string.ops_ports_unavailable), style = MaterialTheme.typography.bodySmall)
                    else if (s.ports.isEmpty()) Text(stringResource(R.string.ops_ports_empty), style = MaterialTheme.typography.bodySmall)
                    else {
                        OutlinedTextField(portQuery, { portQuery = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(stringResource(R.string.ops_ports_search)) })
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Checkbox(portLocalOnly, { portLocalOnly = it })
                            Text(stringResource(R.string.ops_ports_local_only), style = MaterialTheme.typography.bodySmall)
                        }
                        val filtered = s.ports.filter { p ->
                            (!portLocalOnly || p.localOnly) &&
                                (portQuery.isBlank() ||
                                    p.port.toString().contains(portQuery, true) ||
                                    p.process.contains(portQuery, true) ||
                                    p.address.contains(portQuery, true) ||
                                    p.proto.contains(portQuery, true))
                        }
                        LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(filtered) { p ->
                                val isTcp = p.proto.startsWith("tcp", ignoreCase = true)
                                Surface(shape = RoundedCornerShape(10.dp), tonalElevation = 1.dp) {
                                    Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(":${p.port} · ${p.proto} · ${if (p.localOnly) stringResource(R.string.ops_ports_local_badge) else stringResource(R.string.ops_ports_exposed_badge)}", style = MaterialTheme.typography.titleSmall)
                                            val proc = listOfNotNull(
                                                "${p.address}:${p.port}",
                                                p.process.takeIf { it.isNotBlank() },
                                                p.pid?.let { "PID $it" },
                                            ).joinToString(" · ")
                                            Text(proc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        if (isTcp && onOpenTunnels != null) {
                                            OutlinedButton(onClick = { onDismiss(); onOpenTunnels() }) {
                                                Text(stringResource(R.string.ops_ports_tunnel))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    val s = snapshot
                    if (loading && s == null) CircularProgressIndicator()
                    else if (s == null || !s.dockerAvailable) Text(stringResource(R.string.ops_docker_unavailable), style = MaterialTheme.typography.bodySmall)
                    else if (s.containers.isEmpty()) Text(stringResource(R.string.ops_docker_empty), style = MaterialTheme.typography.bodySmall)
                    else LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(s.containers, key = { it.id }) { c ->
                            val running = c.state == "running"
                            Surface(shape = RoundedCornerShape(10.dp), tonalElevation = 1.dp) {
                                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("${c.name} (${c.state})", style = MaterialTheme.typography.titleSmall)
                                    Text("${c.image} · ${c.status}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        val act = if (running) "restart" else "start"
                                        OutlinedButton(onClick = { scope.launch { runCatching { api.dockerAction(hostId, c.id, act) }; reload() } }) {
                                            Text(stringResource(if (running) R.string.ops_action_restart else R.string.ops_action_start))
                                        }
                                        if (running) {
                                            OutlinedButton(onClick = { scope.launch { runCatching { api.dockerAction(hostId, c.id, "stop") }; reload() } }) {
                                                Text(stringResource(R.string.ops_action_stop))
                                            }
                                        }
                                        TextButton(onClick = {
                                            scope.launch {
                                                runCatching { api.dockerLogs(hostId, c.id, 200) }
                                                    .onSuccess { logText = it }
                                                    .onFailure { error = it.message }
                                            }
                                        }) { Text(stringResource(R.string.ops_logs_short)) }
                                        if (running) {
                                            Button(onClick = {
                                                onExecCommand("${s.dockerRuntime} exec -it ${c.name} sh\r")
                                                onDismiss()
                                            }) { Text(stringResource(R.string.ops_docker_shell)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                2 -> {
                    val s = snapshot
                    if (loading && s == null) CircularProgressIndicator()
                    else if (s == null || !s.systemdAvailable) Text(stringResource(R.string.ops_systemd_unavailable), style = MaterialTheme.typography.bodySmall)
                    else {
                        OutlinedTextField(sdQuery, { sdQuery = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(stringResource(R.string.ops_systemd_search)) })
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Checkbox(sdFailedOnly, { sdFailedOnly = it })
                            Text(stringResource(R.string.ops_systemd_failed_only), style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.size(8.dp))
                            Checkbox(sdSudo, { sdSudo = it })
                            Text("sudo", style = MaterialTheme.typography.bodySmall)
                        }
                        val filtered = s.units.filter {
                            (!sdFailedOnly || it.activeState == "failed") &&
                                (sdQuery.isBlank() || it.name.contains(sdQuery, true) || it.description.contains(sdQuery, true))
                        }.take(50)
                        LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(filtered, key = { it.name }) { u ->
                                val active = u.activeState == "active"
                                Surface(shape = RoundedCornerShape(10.dp), tonalElevation = 1.dp) {
                                    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("${u.name} (${u.activeState})", style = MaterialTheme.typography.titleSmall)
                                        if (u.description.isNotBlank()) Text(u.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            OutlinedButton(onClick = { scope.launch { runCatching { api.systemdAction(hostId, u.name, "restart", sdSudo) }; reload() } }) {
                                                Text(stringResource(R.string.ops_action_restart))
                                            }
                                            OutlinedButton(onClick = { scope.launch { runCatching { api.systemdAction(hostId, u.name, if (active) "stop" else "start", sdSudo) }; reload() } }) {
                                                Text(stringResource(if (active) R.string.ops_action_stop else R.string.ops_action_start))
                                            }
                                            TextButton(onClick = {
                                                scope.launch {
                                                    runCatching { api.systemdLogs(hostId, u.name, 200) }
                                                        .onSuccess { logText = it }
                                                        .onFailure { error = it.message }
                                                }
                                            }) { Text(stringResource(R.string.ops_logs_short)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                3 -> {
                    val s = snapshot
                    if (loading && s == null) CircularProgressIndicator()
                    else if (s == null || !s.firewallAvailable) Text(stringResource(R.string.ops_firewall_unavailable), style = MaterialTheme.typography.bodySmall)
                    else {
                        Text("${s.firewallBackend ?: "firewall"} · ${s.firewallStatus.ifBlank { if (s.firewallActive) "active" else "inactive" }}", style = MaterialTheme.typography.titleSmall)
                        if (s.firewallRules.isEmpty()) Text(stringResource(R.string.ops_firewall_empty), style = MaterialTheme.typography.bodySmall)
                        else LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(s.firewallRules) { r ->
                                Surface(shape = RoundedCornerShape(10.dp), tonalElevation = 1.dp) {
                                    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("${r.target} · ${r.action}", style = MaterialTheme.typography.titleSmall)
                                        if (r.source.isNotBlank()) Text(r.source, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
                4 -> {
                    val s = snapshot
                    if (loading && s == null) CircularProgressIndicator()
                    else if (s == null || s.cronJobs.isEmpty()) Text(stringResource(R.string.ops_cron_empty), style = MaterialTheme.typography.bodySmall)
                    else {
                        OutlinedTextField(cronQuery, { cronQuery = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(stringResource(R.string.ops_cron_search)) })
                        val filtered = s.cronJobs.filter { j ->
                            cronQuery.isBlank() ||
                                j.command.contains(cronQuery, true) ||
                                j.schedule.contains(cronQuery, true) ||
                                j.human.contains(cronQuery, true) ||
                                j.source.contains(cronQuery, true)
                        }
                        LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(filtered) { j ->
                                Surface(shape = RoundedCornerShape(10.dp), tonalElevation = 1.dp) {
                                    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("${j.human} · ${j.source}", style = MaterialTheme.typography.titleSmall)
                                        Text("${j.schedule}  ${j.command}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    OutlinedTextField(tailPath, { tailPath = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Path") })
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            scope.launch {
                                runCatching { api.tailFile(hostId, tailPath.trim(), 200) }
                                    .onSuccess { logText = it }
                                    .onFailure { error = it.message }
                            }
                        }) { Text(stringResource(R.string.ops_tail_load)) }
                        Checkbox(tailFollow, { tailFollow = it })
                        Text(stringResource(R.string.ops_tail_follow), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            logText?.let { raw ->
                OutlinedTextField(logFilter, { logFilter = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(stringResource(R.string.ops_logs_filter)) })
                val shown = remember(raw, logFilter) {
                    if (logFilter.isBlank()) raw else raw.lines().filter { it.contains(logFilter, true) }.joinToString("\n")
                }
                Text(
                    shown,
                    Modifier.fillMaxWidth().heightIn(max = 220.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(8.dp))
                        .verticalScroll(rememberScrollState()).padding(8.dp),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                )
            }
        }
    }
}

/**
 * Bottom sheet for Cloud & Proxmox VE host sync (Hetzner, DigitalOcean, Proxmox, Vultr).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CloudSyncSheet(
    handle: AccountHandle,
    onSynced: () -> Unit,
    onDismiss: () -> Unit,
) {
    val api = remember(handle) { HostOpsApi(handle) }
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<CloudIntegrationInfo>>(emptyList()) }
    var provider by remember { mutableStateOf("hetzner") }
    var name by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var endpoint by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }

    fun reload() {
        scope.launch {
            runCatching { api.listCloudIntegrations() }
                .onSuccess { list = it }
                .onFailure { status = it.message }
        }
    }

    LaunchedEffect(handle) { reload() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.cloud_title), style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("hetzner" to "Hetzner", "digitalocean" to "DigitalOcean", "proxmox" to "Proxmox", "vultr" to "Vultr").forEach { (k, label) ->
                    FilterChip(selected = provider == k, onClick = { provider = k }, label = { Text(label) })
                }
            }
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.cloud_name)) })
            if (provider == "proxmox") {
                OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.cloud_endpoint)) })
            }
            OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.cloud_token)) })
            Button(
                onClick = {
                    scope.launch {
                        runCatching {
                            api.createCloudIntegration(provider, name, token, endpoint.takeIf { provider == "proxmox" })
                        }.onSuccess {
                            name = ""; token = ""; endpoint = ""
                            reload()
                        }.onFailure { status = it.message }
                    }
                },
                enabled = name.isNotBlank() && token.isNotBlank(),
            ) { Text(stringResource(R.string.cloud_add)) }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            HorizontalDivider()
            list.forEach { item ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("${item.name} (${item.provider})", style = MaterialTheme.typography.titleSmall)
                        Text("•••• ${item.hint} · ${item.lastCount} hosts", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    AssistChip(onClick = {
                        scope.launch {
                            runCatching { api.syncCloudIntegration(item.id) }
                                .onSuccess { r ->
                                    status = "${r.discovered} hosts (+${r.created} / ~${r.updated})"
                                    onSynced()
                                    reload()
                                }
                                .onFailure { status = it.message }
                        }
                    }, label = { Text(stringResource(R.string.cloud_sync_now)) })
                }
            }
        }
    }
}
