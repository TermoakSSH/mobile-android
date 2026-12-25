package com.termoak.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.termoak.app.R
import com.termoak.app.UiText
import com.termoak.app.asString
import com.termoak.app.data.CronSummary
import com.termoak.app.data.DockerContainer
import com.termoak.app.data.DockerSummary
import com.termoak.app.data.FirewallSummary
import com.termoak.app.data.HostOpsApi
import com.termoak.app.data.HostOpsSnapshot
import com.termoak.app.data.ListeningPort
import com.termoak.app.data.LogBuffer
import com.termoak.app.data.OpsActionResult
import com.termoak.app.data.OpsLog
import com.termoak.app.data.OpsRules
import com.termoak.app.data.PortsSummary
import com.termoak.app.data.SystemdSummary
import com.termoak.app.data.SystemdUnit
import com.termoak.app.toUiText
import com.termoak.app.uiText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class OpsTab(@StringRes val label: Int) {
    PORTS(R.string.ops_tab_ports),
    DOCKER(R.string.ops_tab_docker),
    SYSTEMD(R.string.ops_tab_systemd),
    FIREWALL(R.string.ops_tab_firewall),
    CRON(R.string.ops_tab_cron),
    FILE(R.string.ops_tab_tail),
}

internal enum class OpsAction(val id: String, @StringRes val label: Int, @StringRes val done: Int) {
    START("start", R.string.ops_action_start, R.string.ops_done_start),
    STOP("stop", R.string.ops_action_stop, R.string.ops_done_stop),
    RESTART("restart", R.string.ops_action_restart, R.string.ops_done_restart),
    UNPAUSE("unpause", R.string.ops_action_unpause, R.string.ops_done_unpause),
}

/** A log that can be read: of a container, a service or a file. */
internal sealed interface LogTarget {
    val name: String

    data class Container(val id: String, override val name: String) : LogTarget
    data class Service(override val name: String) : LogTarget
    data class File(val path: String) : LogTarget {
        override val name: String get() = path
    }
}

private suspend fun HostOpsApi.read(target: LogTarget, from: Long?): OpsLog = when (target) {
    is LogTarget.Container -> dockerLogs(target.id)
    is LogTarget.Service -> systemdLogs(target.name)
    is LogTarget.File -> tailFile(target.path, from)
}

/** An action waiting for a yes. */
private data class OpsAsk(val key: String, val name: String, val action: OpsAction, val lifeline: Boolean, val run: suspend () -> OpsActionResult)

/** The outcome of an action. */
private data class OpsNotice(val text: UiText, val error: Boolean)

/**
 * Ports, containers, services, firewall, scheduled jobs and logs of a host,
 * read by the server over SSH. [onType] writes a command in the terminal
 * (never with Enter) and [onTunnel] opens a tunnel to a port; without them
 * those buttons are not there. [file]: a log to open at once.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HostOpsSheet(
    api: HostOpsApi,
    title: String,
    onType: ((String) -> Unit)? = null,
    onTunnel: ((ListeningPort) -> Unit)? = null,
    file: String? = null,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        HostOpsPanel(
            api, title, Modifier.fillMaxHeight(0.95f),
            onType = onType?.let { type -> { onDismiss(); type(it) } },
            onTunnel = onTunnel?.let { open -> { onDismiss(); open(it) } },
            file = file,
        )
    }
}

/** What [HostOpsSheet] shows (also drawn alone by the tests). */
@Composable
internal fun HostOpsPanel(
    api: HostOpsApi,
    title: String,
    modifier: Modifier = Modifier,
    onType: ((String) -> Unit)? = null,
    onTunnel: ((ListeningPort) -> Unit)? = null,
    file: String? = null,
) {
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(if (file != null) OpsTab.FILE else OpsTab.PORTS) }
    var snapshot by remember(api) { mutableStateOf<HostOpsSnapshot?>(null) }
    var loading by remember(api) { mutableStateOf(false) }
    var error by remember(api) { mutableStateOf<UiText?>(null) }
    var notice by remember(api) { mutableStateOf<OpsNotice?>(null) }
    var busy by remember(api) { mutableStateOf(emptySet<String>()) }
    var ask by remember(api) { mutableStateOf<OpsAsk?>(null) }
    /** Log of a container or a service, over the list. */
    var log by remember(api) { mutableStateOf<LogTarget?>(null) }

    suspend fun reload() {
        loading = true
        attempt { api.ops() }.onSuccess { snapshot = it; error = null }.onFailure { error = it.toUiText(R.string.ops_load_failed) }
        loading = false
    }

    fun run(a: OpsAsk) {
        if (a.key in busy) return
        busy = busy + a.key
        notice = null
        scope.launch {
            val result = attempt { a.run() }
            notice = result.fold(
                { r ->
                    when {
                        r.ok -> OpsNotice(uiText(a.action.done, a.name), error = false)
                        r.timedOut -> OpsNotice(uiText(R.string.ops_timed_out, a.name), error = true)
                        else -> OpsNotice(uiText(R.string.ops_failed, a.name, OpsRules.failure(r)), error = true)
                    }
                },
                { OpsNotice(uiText(R.string.ops_failed, a.name, it.toUiText(R.string.ops_load_failed)), error = true) },
            )
            reload()
            busy = busy - a.key
        }
    }

    /** Stopping and restarting cut whoever is using it: they ask first. */
    fun act(a: OpsAsk) = if (a.action == OpsAction.STOP || a.action == OpsAction.RESTART) ask = a else run(a)

    // The file log needs nothing of the rest.
    LaunchedEffect(api, tab == OpsTab.FILE) { if (tab != OpsTab.FILE && snapshot == null) reload() }

    Column(modifier.fillMaxWidth().testTag("host-ops"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val opened = log
        if (opened != null) {
            BackHandler { log = null }
            LogView(api, opened, Modifier.weight(1f), onBack = { log = null })
            return@Column
        }
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ops_title, title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (tab != OpsTab.FILE) {
                IconButton(onClick = { scope.launch { reload() } }, enabled = !loading) {
                    if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Outlined.Refresh, stringResource(R.string.common_refresh))
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OpsTab.entries.forEach { t -> FilterChip(tab == t, { tab = t }, { Text(stringResource(t.label)) }) }
        }
        notice?.let { n -> NoticeLine(n) { notice = null } }
        if (tab == OpsTab.FILE) {
            FileLog(api, file, Modifier.weight(1f))
            return@Column
        }
        error?.let {
            Text(it.asString(), Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        val s = snapshot
        if (s == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (loading) CircularProgressIndicator()
                else if (error != null) TextButton(onClick = { scope.launch { reload() } }) { Text(stringResource(R.string.activity_retry)) }
            }
            return@Column
        }
        when (tab) {
            OpsTab.PORTS -> PortList(s.ports, Modifier.weight(1f), onTunnel)
            OpsTab.DOCKER -> ContainerList(
                s.docker, Modifier.weight(1f), busy, onType,
                onLogs = { log = LogTarget.Container(it.id, it.name) },
                onAction = { c, action -> act(OpsAsk("d:${c.id}", c.name, action, lifeline = false) { api.dockerAction(c.id, action.id) }) },
            )
            OpsTab.SYSTEMD -> UnitList(
                s.systemd, Modifier.weight(1f), busy,
                onLogs = { log = LogTarget.Service(it.name) },
                onAction = { u, action, sudo ->
                    act(OpsAsk("s:${u.name}", u.name, action, OpsRules.isLifeline(u.name)) { api.systemdAction(u.name, action.id, sudo) })
                },
            )
            OpsTab.FIREWALL -> FirewallList(s.firewall, Modifier.weight(1f))
            OpsTab.CRON -> CronList(s.cron, Modifier.weight(1f))
            OpsTab.FILE -> Unit
        }
    }

    ask?.let { a ->
        val stop = a.action == OpsAction.STOP
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(stringResource(if (stop) R.string.ops_confirm_stop_title else R.string.ops_confirm_restart_title, a.name)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(if (stop) R.string.ops_confirm_stop_text else R.string.ops_confirm_restart_text))
                    if (a.lifeline) Text(stringResource(R.string.ops_confirm_lifeline), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(onClick = { ask = null; run(a) }) {
                    Text(stringResource(a.action.label), color = if (stop || a.lifeline) MaterialTheme.colorScheme.error else Color.Unspecified)
                }
            },
            dismissButton = { TextButton(onClick = { ask = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

@Composable
private fun NoticeLine(notice: OpsNotice, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp), RoundedCornerShape(10.dp),
        color = if (notice.error) colors.errorContainer else colors.secondaryContainer,
    ) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                notice.text.asString(), Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                maxLines = 6, overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, stringResource(R.string.common_close), Modifier.size(18.dp)) }
        }
    }
}

// ----- Lists -----

@Composable
private fun OpsList(modifier: Modifier, content: LazyListScope.() -> Unit) {
    LazyColumn(
        modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content,
    )
}

private fun LazyListScope.message(text: String) = item {
    Text(
        text, Modifier.fillMaxWidth().padding(vertical = 16.dp, horizontal = 4.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SearchBox(value: String, @StringRes hint: Int, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(stringResource(hint)) },
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = if (value.isEmpty()) null else ({
            IconButton(onClick = { onChange("") }) { Icon(Icons.Outlined.Close, stringResource(R.string.common_close)) }
        }),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Search),
        textStyle = MaterialTheme.typography.bodyMedium,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpsCard(
    title: String,
    badge: Pair<String, Color>? = null,
    details: List<String> = emptyList(),
    command: String? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = if (actions == null) 10.dp else 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                badge?.let { (text, color) -> Pill(text, color) }
            }
            details.filter { it.isNotBlank() }.forEach {
                Text(
                    it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
            }
            command?.let {
                Text(
                    it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
            }
            if (actions != null) FlowRow { actions() }
        }
    }
}

@Composable
private fun CardAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 10.dp)) { Text(text) }
}

@Composable
private fun PortList(ports: PortsSummary, modifier: Modifier, onTunnel: ((ListeningPort) -> Unit)?) {
    var query by rememberSaveable { mutableStateOf("") }
    var localOnly by rememberSaveable { mutableStateOf(false) }
    val shown = remember(ports, query, localOnly) {
        val q = query.trim()
        ports.ports.filter { p ->
            (!localOnly || p.localOnly) &&
                (q.isEmpty() || listOf(p.port.toString(), p.process, p.address, p.proto).any { it.contains(q, true) })
        }
    }
    val unavailable = ports.error ?: stringResource(R.string.ops_ports_unavailable)
    val empty = stringResource(R.string.ops_ports_empty)
    val only = stringResource(R.string.ops_ports_local_badge)
    val every = stringResource(R.string.ops_ports_exposed_badge)
    OpsList(modifier) {
        if (!ports.available) return@OpsList message(unavailable)
        item {
            Column {
                SearchBox(query, R.string.ops_ports_search) { query = it }
                FilterChip(localOnly, { localOnly = !localOnly }, { Text(stringResource(R.string.ops_ports_local_only)) })
            }
        }
        if (shown.isEmpty()) message(empty)
        items(shown) { p ->
            val badge = if (p.localOnly) only to Brand.Green else if (OpsRules.isWildcard(p.address)) every to Brand.Amber else null
            OpsCard(
                "${p.port} · ${p.process.ifBlank { p.proto }}", badge,
                listOf(listOfNotNull("${p.address}:${p.port}", p.proto, p.pid?.let { "PID $it" }).joinToString(" · ")),
                actions = if (onTunnel == null || !p.proto.startsWith("tcp", true)) null else ({
                    CardAction(stringResource(R.string.ops_ports_tunnel)) { onTunnel(p) }
                }),
            )
        }
    }
}

@Composable
private fun ContainerList(
    docker: DockerSummary,
    modifier: Modifier,
    busy: Set<String>,
    onType: ((String) -> Unit)?,
    onLogs: (DockerContainer) -> Unit,
    onAction: (DockerContainer, OpsAction) -> Unit,
) {
    val unavailable = docker.error ?: stringResource(R.string.ops_docker_unavailable)
    val empty = docker.error ?: stringResource(R.string.ops_docker_empty)
    val sudo = stringResource(R.string.ops_docker_sudo)
    OpsList(modifier) {
        if (!docker.available) return@OpsList message(unavailable)
        if (docker.sudo) message(sudo)
        if (docker.containers.isEmpty()) message(empty)
        items(docker.containers, key = { it.id }) { c ->
            val running = c.state == "running"
            val paused = c.state == "paused"
            val free = "d:${c.id}" !in busy
            val color = when {
                running -> Brand.Green
                paused || c.state == "restarting" -> Brand.Amber
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            OpsCard(c.name.ifBlank { c.id.take(12) }, c.state to color, listOf(c.image, c.status, c.ports)) {
                if (paused) CardAction(stringResource(R.string.ops_action_unpause), free) { onAction(c, OpsAction.UNPAUSE) }
                if (!running && !paused) CardAction(stringResource(R.string.ops_action_start), free) { onAction(c, OpsAction.START) }
                if (running) CardAction(stringResource(R.string.ops_action_restart), free) { onAction(c, OpsAction.RESTART) }
                if (running || paused) CardAction(stringResource(R.string.ops_action_stop), free) { onAction(c, OpsAction.STOP) }
                CardAction(stringResource(R.string.ops_logs_short)) { onLogs(c) }
                if (running && onType != null) {
                    CardAction(stringResource(R.string.ops_docker_shell)) { onType(OpsRules.containerShell(docker, c.name.ifBlank { c.id })) }
                }
                if (!free) Busy()
            }
        }
    }
}

@Composable
private fun Busy() {
    Box(Modifier.padding(horizontal = 8.dp, vertical = 14.dp)) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
}

@Composable
private fun UnitList(
    systemd: SystemdSummary,
    modifier: Modifier,
    busy: Set<String>,
    onLogs: (SystemdUnit) -> Unit,
    onAction: (SystemdUnit, OpsAction, sudo: Boolean) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var failedOnly by rememberSaveable { mutableStateOf(false) }
    var sudo by rememberSaveable { mutableStateOf(false) }
    var limit by remember(query, failedOnly) { mutableIntStateOf(OpsRules.UNITS_PAGE) }
    val shown = remember(systemd, query, failedOnly) { OpsRules.filterUnits(systemd.units, query, failedOnly) }
    val unavailable = systemd.error ?: stringResource(R.string.ops_systemd_unavailable)
    val empty = stringResource(R.string.ops_systemd_empty)
    OpsList(modifier) {
        if (!systemd.available) return@OpsList message(unavailable)
        item {
            Column {
                SearchBox(query, R.string.ops_systemd_search) { query = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(failedOnly, { failedOnly = !failedOnly }, { Text(stringResource(R.string.ops_systemd_failed_only)) })
                    FilterChip(sudo, { sudo = !sudo }, { Text(stringResource(R.string.ops_systemd_sudo)) })
                }
            }
        }
        if (shown.isEmpty()) message(empty)
        items(shown.take(limit), key = { it.name }) { u ->
            val active = OpsRules.isActive(u)
            val free = "s:${u.name}" !in busy
            val color = when {
                u.activeState == "failed" -> MaterialTheme.colorScheme.error
                active -> Brand.Green
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            OpsCard(u.name, u.subState.ifBlank { u.activeState } to color, listOf(u.description)) {
                if (active) {
                    CardAction(stringResource(R.string.ops_action_restart), free) { onAction(u, OpsAction.RESTART, sudo) }
                    CardAction(stringResource(R.string.ops_action_stop), free) { onAction(u, OpsAction.STOP, sudo) }
                } else {
                    CardAction(stringResource(R.string.ops_action_start), free) { onAction(u, OpsAction.START, sudo) }
                }
                CardAction(stringResource(R.string.ops_logs_short)) { onLogs(u) }
                if (!free) Busy()
            }
        }
        val rest = shown.size - limit
        if (rest > 0) item {
            TextButton(onClick = { limit += OpsRules.UNITS_PAGE * 4 }, Modifier.fillMaxWidth()) {
                Text(pluralStringResource(R.plurals.ops_show_more, rest, rest))
            }
        }
    }
}

@Composable
private fun FirewallList(firewall: FirewallSummary, modifier: Modifier) {
    val unavailable = firewall.error ?: stringResource(R.string.ops_firewall_unavailable)
    val needsRoot = stringResource(R.string.ops_firewall_needs_root)
    val empty = stringResource(R.string.ops_firewall_empty)
    OpsList(modifier) {
        if (firewall.needsRoot) return@OpsList message(needsRoot)
        if (!firewall.available) return@OpsList message(unavailable)
        item {
            OpsCard(
                firewall.backend.orEmpty(),
                if (firewall.active) stringResource(R.string.ops_firewall_active) to Brand.Green
                else stringResource(R.string.ops_firewall_inactive) to Brand.Amber,
            )
        }
        if (firewall.rules.isEmpty()) message(empty)
        items(firewall.rules) { r ->
            val color = when (OpsRules.ruleAllows(r.action)) {
                true -> Brand.Green
                false -> MaterialTheme.colorScheme.error
                null -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            val from = if (r.source.isBlank()) emptyList() else listOf(stringResource(R.string.ops_firewall_from, r.source))
            OpsCard(r.target, r.action.ifBlank { null }?.let { it to color }, from)
        }
    }
}

@Composable
private fun CronList(cron: CronSummary, modifier: Modifier) {
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(cron, query) {
        val q = query.trim()
        cron.jobs.filter { j -> q.isEmpty() || listOf(j.command, j.schedule, j.human, j.source).any { it.contains(q, true) } }
    }
    val empty = cron.error ?: stringResource(R.string.ops_cron_empty)
    OpsList(modifier) {
        if (cron.jobs.isEmpty()) return@OpsList message(empty)
        item { SearchBox(query, R.string.ops_cron_search) { query = it } }
        items(shown) { j ->
            OpsCard(
                j.human.ifBlank { j.schedule }, j.source to MaterialTheme.colorScheme.onSurfaceVariant,
                listOfNotNull(
                    j.schedule.takeIf { it != j.human },
                    j.nextRun?.let { stringResource(R.string.ops_cron_next, it) },
                    j.lastRun?.let { stringResource(R.string.ops_cron_last, it) },
                ),
                command = j.command,
            )
        }
    }
}

// ----- Logs -----

/** "Log file": the path of a file and its end, followed if asked. */
@Composable
private fun FileLog(api: HostOpsApi, file: String?, modifier: Modifier) {
    var path by rememberSaveable { mutableStateOf(file ?: "/var/log/syslog") }
    var opened by rememberSaveable { mutableStateOf(file) }
    // Opened with the button, not while its path is being typed.
    fun open() {
        opened = path.trim().ifEmpty { null }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                path, { path = it }, Modifier.weight(1f).testTag("log-path"), singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { open() }),
            )
            Button(onClick = { open() }, enabled = path.isNotBlank()) { Text(stringResource(R.string.ops_tail_load)) }
        }
        val target = opened
        if (target == null) {
            Text(
                stringResource(R.string.ops_tail_hint), Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LogView(api, LogTarget.File(target), Modifier.weight(1f), following = file != null)
        }
    }
}

/**
 * The end of a log: its lines (filtered, copied), read again on demand or
 * every few seconds while "Follow" is on and the app is on screen.
 */
@Composable
private fun LogView(api: HostOpsApi, target: LogTarget, modifier: Modifier, following: Boolean = false, onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val buffer = remember(api, target) { LogBuffer() }
    var lines by remember(api, target) { mutableStateOf(emptyList<String>()) }
    var error by remember(api, target) { mutableStateOf<UiText?>(null) }
    var loaded by remember(api, target) { mutableStateOf(false) }
    var follow by rememberSaveable(target.name) { mutableStateOf(following) }
    var reads by remember(api, target) { mutableIntStateOf(0) }
    var query by rememberSaveable(target.name) { mutableStateOf("") }

    LaunchedEffect(api, target, follow, reads) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var failures = 0
            while (true) {
                attempt { api.read(target, buffer.offset) }.onSuccess {
                    if (buffer.apply(it)) lines = buffer.lines
                    error = it.error?.let { e -> UiText.Raw(e) }
                    failures = 0
                }.onFailure {
                    error = it.toUiText(R.string.ops_load_failed)
                    loaded = true
                    if (OpsRules.isFinal(it)) return@repeatOnLifecycle
                    failures++
                }
                loaded = true
                if (!follow) return@repeatOnLifecycle
                delay(if (failures == 0) OpsRules.FOLLOW_MS else OpsRules.pollDelayMs(failures))
            }
        }
    }

    val shown = remember(lines, query) { query.trim().let { q -> if (q.isEmpty()) lines else lines.filter { it.contains(q, true) } } }
    val list = rememberLazyListState()
    // At the end, it stays at the end as lines arrive; scrolled up, it stays where you are reading.
    var stick by remember(target) { mutableStateOf(true) }
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.collect { moving -> if (!moving && lines.isNotEmpty()) stick = !list.canScrollForward } }
    LaunchedEffect(shown) { if (stick && shown.isNotEmpty()) list.scrollToItem(shown.lastIndex) }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (onBack != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
                Text(target.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        SearchBox(query, R.string.ops_logs_filter, Modifier.padding(horizontal = 16.dp)) { query = it }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(follow, { follow = !follow }, { Text(stringResource(R.string.ops_tail_follow)) })
            Box(Modifier.weight(1f))
            IconButton(
                onClick = {
                    val text = shown.joinToString("\n")
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(target.name, text))
                },
                enabled = shown.isNotEmpty(),
            ) { Icon(Icons.Outlined.ContentCopy, stringResource(R.string.ops_logs_copy)) }
            IconButton(onClick = { reads++ }) { Icon(Icons.Outlined.Refresh, stringResource(R.string.common_refresh)) }
        }
        error?.let {
            Text(it.asString(), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp).background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(10.dp))) {
            when {
                !loaded -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                shown.isEmpty() -> Text(
                    stringResource(R.string.ops_logs_empty), Modifier.align(Alignment.Center),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(10.dp)) {
                    items(shown.size) { i ->
                        Text(shown[i], Modifier.fillMaxWidth(), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
                    }
                }
            }
        }
    }
}
