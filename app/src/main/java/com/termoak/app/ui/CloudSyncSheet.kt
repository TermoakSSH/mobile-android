package com.termoak.app.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudQueue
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.termoak.app.R
import com.termoak.app.TermoakApp
import com.termoak.app.UiText
import com.termoak.app.asString
import com.termoak.app.data.Accounts
import com.termoak.app.data.CloudApi
import com.termoak.app.data.CloudForm
import com.termoak.app.data.CloudIntegration
import com.termoak.app.data.CloudRules
import com.termoak.app.data.CloudSyncReport
import com.termoak.app.data.canEdit
import com.termoak.app.data.displayName
import com.termoak.app.toUiText
import com.termoak.app.uiText
import com.termoak.ffi.AccountInfo
import com.termoak.ffi.ItemFilter
import kotlinx.coroutines.launch

/** A private network a Proxmox can be reached through. */
internal data class CloudNetwork(val id: String, val vaultId: String, val name: String)

/** [CloudSyncSheet] of the current account or, if its server has no integrations, of the first of [accounts] (you choose with several). */
@Composable
internal fun CloudAccountsSheet(app: TermoakApp, accounts: List<AccountInfo>, onSynced: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val vaults by app.accounts.vaults.collectAsState()
    var chosen by rememberSaveable { mutableStateOf(app.accounts.current.value?.id) }
    val account = (accounts.firstOrNull { it.id == chosen } ?: accounts.firstOrNull())?.id
    val api = remember(account) { account?.let { app.accounts.handle(it) }?.let { CloudApi(it) } }
    if (account == null || api == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val editable = vaults.filter { it.accountId == account && it.role.canEdit() }.map { it.id to Accounts.vaultLabel(context, it) }
    val networks = remember(account) {
        runCatching { app.core.listNetworks(ItemFilter(accountIds = listOf(account), vaultIds = null, includeDevice = false)) }.getOrDefault(emptyList())
            .map { CloudNetwork(it.id, it.vaultId.orEmpty(), it.name) }
    }
    CloudSyncSheet(
        api, editable, networks, onSynced, onDismiss,
        accounts = if (accounts.size > 1) accounts.map { it.id to it.displayName } else emptyList(), account = account,
    ) { chosen = it }
}

/**
 * The cloud integrations of an account: Hetzner Cloud, DigitalOcean, Vultr
 * and Proxmox VE accounts whose servers are kept as hosts of a vault.
 * [vaults]: the ones you can edit (id and name). [onSynced]: hosts changed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CloudSyncSheet(
    api: CloudApi,
    vaults: List<Pair<String, String>>,
    networks: List<CloudNetwork>,
    onSynced: () -> Unit,
    onDismiss: () -> Unit,
    accounts: List<Pair<String, String>> = emptyList(),
    account: String? = null,
    onAccount: (String) -> Unit = {},
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        if (accounts.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                accounts.forEach { (id, name) -> FilterChip(id == account, { onAccount(id) }, { Text(name) }) }
            }
        }
        CloudSyncPanel(api, vaults, networks, Modifier.fillMaxHeight(0.95f), onSynced)
    }
}

/** What [CloudSyncSheet] shows (also drawn alone by the tests). */
@Composable
internal fun CloudSyncPanel(
    api: CloudApi,
    vaults: List<Pair<String, String>>,
    networks: List<CloudNetwork>,
    modifier: Modifier = Modifier,
    onSynced: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var list by remember(api) { mutableStateOf<List<CloudIntegration>?>(null) }
    var error by remember(api) { mutableStateOf<UiText?>(null) }
    var notice by remember(api) { mutableStateOf<UiText?>(null) }
    var busy by remember(api) { mutableStateOf(emptySet<String>()) }
    /** The form: of a new one (`editing` is `null`) or of a saved one. */
    var formOpen by remember(api) { mutableStateOf(false) }
    var editing by remember(api) { mutableStateOf<CloudIntegration?>(null) }
    var deleting by remember(api) { mutableStateOf<CloudIntegration?>(null) }
    var trusting by remember(api) { mutableStateOf<Pair<CloudIntegration, String>?>(null) }
    var report by remember(api) { mutableStateOf<Pair<CloudIntegration, CloudSyncReport>?>(null) }

    suspend fun reload() {
        // The error of what was just done stays.
        attempt { api.list() }.onSuccess { list = it }.onFailure { error = it.toUiText(R.string.cloud_load_failed) }
    }

    /** Only one thing at a time with each integration. */
    fun work(id: String, block: suspend () -> Unit) {
        if (id in busy) return
        busy = busy + id
        scope.launch {
            block()
            reload()
            busy = busy - id
        }
    }

    suspend fun sync(it: CloudIntegration) {
        attempt { api.sync(it.id) }.onSuccess { r ->
            notice = uiText(R.string.cloud_sync_done, r.discovered, r.created, r.updated)
            error = null
            if (r.hasDetails) report = it to r
            onSynced()
        }.onFailure { e ->
            notice = null
            // A Proxmox with its own certificate (as it comes) asks to trust it.
            val fingerprint = CloudRules.untrustedFingerprint(e)
            if (fingerprint != null) trusting = it to fingerprint else error = e.toUiText(R.string.cloud_load_failed)
        }
    }

    LaunchedEffect(api) { reload() }

    if (formOpen) {
        BackHandler { formOpen = false }
        CloudFormPage(editing, vaults, networks, modifier, onBack = { formOpen = false }) { form ->
            val current = editing
            val body = CloudRules.body(form, current)
            attempt { if (current == null) api.create(body) else if (body.length() == 0) current else api.update(current.id, body) }.fold(
                { saved ->
                    formOpen = false
                    notice = uiText(if (current == null) R.string.cloud_saved else R.string.cloud_updated)
                    if (current == null || CloudRules.reconnects(body)) work(saved.id) { sync(saved) } else scope.launch { reload() }
                    null
                },
                { it.toUiText(R.string.error_save_failed) },
            )
        }
        return
    }

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp).testTag("cloud-sync"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.cloud_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (!list.isNullOrEmpty() && vaults.isNotEmpty()) {
                TextButton(onClick = { editing = null; formOpen = true }) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                    Text(stringResource(R.string.cloud_add), Modifier.padding(start = 6.dp))
                }
            }
        }
        val small = MaterialTheme.typography.bodyMedium
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        notice?.let { Text(it.asString(), style = small, color = MaterialTheme.colorScheme.primary) }
        error?.let { Text(it.asString(), style = small, color = MaterialTheme.colorScheme.error) }
        val items = list
        when {
            items == null && error == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            items == null -> TextButton(onClick = { error = null; scope.launch { reload() } }) { Text(stringResource(R.string.activity_retry)) }
            items.isEmpty() -> Column(
                Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Outlined.CloudQueue, null, Modifier.size(40.dp), tint = muted)
                Text(stringResource(R.string.cloud_empty_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.cloud_subtitle), style = small, color = muted)
                if (vaults.isEmpty()) Text(stringResource(R.string.cloud_no_vault), style = small, color = muted)
                else Button(onClick = { editing = null; formOpen = true }) { Text(stringResource(R.string.cloud_add_title)) }
            }
            else -> items.forEach { it ->
                IntegrationCard(
                    it, vaults.firstOrNull { v -> v.first == it.vaultId }?.second, it.id in busy,
                    onSync = { notice = null; error = null; work(it.id) { sync(it) } },
                    onEdit = { editing = it; formOpen = true },
                    onDelete = { deleting = it },
                )
            }
        }
    }

    deleting?.let { it ->
        ConfirmDialog(
            stringResource(R.string.cloud_delete_title), stringResource(R.string.cloud_delete_text, it.name),
            stringResource(R.string.cloud_delete), destructive = true, onDismiss = { deleting = null },
        ) {
            work(it.id) { attempt { api.delete(it.id) }.onFailure { e -> error = e.toUiText(R.string.error_save_failed) } }
        }
    }
    trusting?.let { (it, fingerprint) ->
        val changed = it.tlsFingerprint != null
        AlertDialog(
            onDismissRequest = { trusting = null },
            title = { Text(stringResource(R.string.cloud_tls_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        stringResource(if (changed) R.string.cloud_tls_changed else R.string.cloud_tls_text),
                        color = if (changed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SelectionContainer { Text(CloudRules.fingerprintText(fingerprint), fontFamily = FontFamily.Monospace) }
                    Text(stringResource(R.string.cloud_tls_where), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    trusting = null
                    work(it.id) {
                        attempt { api.trust(it.id, fingerprint) }.onSuccess { saved -> sync(saved) }
                            .onFailure { e -> error = e.toUiText(R.string.error_save_failed) }
                    }
                }) { Text(stringResource(R.string.cloud_tls_accept), color = if (changed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
            },
            dismissButton = { TextButton(onClick = { trusting = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
    report?.let { (it, r) -> ReportDialog(it.name, r) { report = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IntegrationCard(
    it: CloudIntegration,
    /** `null`: a vault you can no longer open. */
    vault: String?,
    busy: Boolean,
    onSync: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(it.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (it.lastError != null) Pill(stringResource(R.string.cloud_failing), MaterialTheme.colorScheme.error)
            }
            Text(
                "${CloudRules.label(it.provider)} · ${vault ?: stringResource(R.string.cloud_vault_gone)} · ${everyText(it.autoSyncMinutes)}",
                style = MaterialTheme.typography.bodySmall, color = muted,
            )
            Text(
                if (it.lastSyncAt == null) stringResource(R.string.cloud_never_synced)
                else pluralStringResource(R.plurals.cloud_last_sync, it.lastCount, it.lastCount, relativeTime(it.lastSyncAt)),
                style = MaterialTheme.typography.bodySmall, color = muted,
            )
            it.lastError?.let { e -> Text(e, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            FlowRow {
                val padding = PaddingValues(horizontal = 10.dp)
                TextButton(onSync, enabled = !busy, contentPadding = padding) { Text(stringResource(R.string.cloud_sync_now)) }
                TextButton(onEdit, enabled = !busy, contentPadding = padding) { Text(stringResource(R.string.common_edit)) }
                TextButton(onDelete, enabled = !busy, contentPadding = padding) {
                    Text(stringResource(R.string.cloud_delete), color = if (busy) muted else MaterialTheme.colorScheme.error)
                }
                if (busy) Box(Modifier.padding(horizontal = 8.dp, vertical = 14.dp)) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
            }
        }
    }
}

@Composable
private fun everyText(minutes: Int): String = when {
    minutes <= 0 -> stringResource(R.string.cloud_every_off)
    minutes % 1440 == 0 -> (minutes / 1440).let { pluralStringResource(R.plurals.cloud_every_days, it, it) }
    minutes % 60 == 0 -> (minutes / 60).let { pluralStringResource(R.plurals.cloud_every_hours, it, it) }
    else -> pluralStringResource(R.plurals.cloud_every_minutes, minutes, minutes)
}

/** The form of an integration. [onSave] returns the error to show, or `null` when it was saved. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudFormPage(
    editing: CloudIntegration?,
    vaults: List<Pair<String, String>>,
    networks: List<CloudNetwork>,
    modifier: Modifier,
    onBack: () -> Unit,
    onSave: suspend (CloudForm) -> UiText?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var form by remember { mutableStateOf(editing?.let { CloudForm(it) } ?: CloudForm(vaultId = vaults.firstOrNull()?.first)) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<UiText?>(null) }
    val proxmox = form.provider == CloudRules.PROXMOX
    val bodySmall = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val plain = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false)

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp).testTag("cloud-form"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
            Text(
                editing?.let { stringResource(R.string.cloud_edit_title, it.name) } ?: stringResource(R.string.cloud_add_title),
                style = MaterialTheme.typography.titleLarge,
            )
        }
        if (editing == null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CloudRules.PROVIDERS.forEach { p -> FilterChip(form.provider == p.id, { form = form.copy(provider = p.id) }, { Text(p.label) }) }
            }
            Picker(stringResource(R.string.cloud_vault), vaults.firstOrNull { it.first == form.vaultId }?.second, null, vaults) {
                // A network belongs to its vault.
                form = form.copy(vaultId = it, networkId = null)
            }
        }
        OutlinedTextField(
            form.name, { form = form.copy(name = it) }, Modifier.fillMaxWidth().testTag("cloud-name"), singleLine = true,
            label = { Text(stringResource(R.string.cloud_name)) }, placeholder = { Text(stringResource(R.string.cloud_name_placeholder)) },
        )
        if (proxmox) {
            OutlinedTextField(
                form.endpoint, { form = form.copy(endpoint = it) }, Modifier.fillMaxWidth().testTag("cloud-endpoint"), singleLine = true,
                label = { Text(stringResource(R.string.cloud_endpoint)) }, placeholder = { Text("pve.example.com") },
                supportingText = { Text(stringResource(R.string.cloud_endpoint_hint)) },
                keyboardOptions = plain.copy(keyboardType = KeyboardType.Uri),
            )
            val usable = networks.filter { it.vaultId == form.vaultId }
            if (usable.isNotEmpty() || form.networkId != null) {
                val none = stringResource(R.string.cloud_network_none)
                Picker(
                    stringResource(R.string.cloud_network), usable.firstOrNull { it.id == form.networkId }?.name ?: none, null,
                    listOf<Pair<String?, String>>(null to none) + usable.map { it.id to it.name },
                ) { form = form.copy(networkId = it) }
                Text(stringResource(R.string.cloud_network_hint), style = bodySmall, color = muted)
            }
        }
        OutlinedTextField(
            form.token, { form = form.copy(token = it) }, Modifier.fillMaxWidth().testTag("cloud-token"), singleLine = true,
            label = { Text(stringResource(R.string.cloud_token)) },
            supportingText = {
                val help = when (form.provider) {
                    "hetzner" -> R.string.cloud_token_help_hetzner
                    "digitalocean" -> R.string.cloud_token_help_digitalocean
                    "vultr" -> R.string.cloud_token_help_vultr
                    CloudRules.PROXMOX -> R.string.cloud_token_help_proxmox
                    else -> null
                }
                Column {
                    if (editing != null) Text(stringResource(R.string.cloud_token_keep, editing.hint))
                    help?.let { Text(stringResource(it)) }
                }
            },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = plain.copy(keyboardType = KeyboardType.Password),
        )
        CloudRules.PROVIDERS.firstOrNull { it.id == form.provider }?.tokensUrl?.let { url ->
            TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) } }) {
                Text(stringResource(R.string.cloud_token_open))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                form.defaultUser, { form = form.copy(defaultUser = it) }, Modifier.weight(1f), singleLine = true,
                label = { Text(stringResource(R.string.cloud_default_user)) }, keyboardOptions = plain,
            )
            OutlinedTextField(
                form.tagPrefix, { form = form.copy(tagPrefix = it) }, Modifier.weight(1f), singleLine = true,
                label = { Text(stringResource(R.string.cloud_tag_prefix)) }, placeholder = { Text(form.provider) }, keyboardOptions = plain,
            )
        }
        Picker(
            stringResource(R.string.cloud_every), everyText(form.autoSyncMinutes), null,
            CloudRules.syncOptions(editing?.autoSyncMinutes ?: 0).map { it to everyText(it) },
        ) { form = form.copy(autoSyncMinutes = it) }
        Text(stringResource(R.string.cloud_add_sub), style = bodySmall, color = muted)
        error?.let { Text(it.asString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        Button(
            onClick = {
                error = when (CloudRules.problem(form, creating = editing == null)) {
                    CloudRules.Problem.REQUIRED -> uiText(R.string.cloud_required)
                    CloudRules.Problem.ENDPOINT -> uiText(R.string.cloud_endpoint_invalid)
                    null -> null
                }
                if (error == null) {
                    saving = true
                    scope.launch {
                        error = onSave(form)
                        saving = false
                    }
                }
            },
            Modifier.fillMaxWidth(), enabled = !saving,
        ) { Text(stringResource(if (editing == null) R.string.cloud_add else R.string.common_save)) }
    }
}

/** What a sync left out, and the hosts whose server is gone. */
@Composable
private fun ReportDialog(name: String, r: CloudSyncReport, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cloud_report_title, name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.cloud_sync_done, r.discovered, r.created, r.updated))
                if (r.skipped.isNotEmpty()) {
                    Text(stringResource(R.string.cloud_report_skipped), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                    r.skipped.forEach { (label, reason) ->
                        val why = when (reason) {
                            "no_address" -> stringResource(R.string.cloud_report_no_address)
                            "invalid" -> stringResource(R.string.cloud_report_invalid)
                            else -> reason
                        }
                        Text("$label: $why")
                    }
                }
                if (r.missing.isNotEmpty()) {
                    Text(stringResource(R.string.cloud_report_missing), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.cloud_report_missing_text))
                    Text(r.missing.joinToString(", "))
                }
                if (r.ignored > 0) Text(pluralStringResource(R.plurals.cloud_report_ignored, r.ignored, r.ignored), Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_ok)) } },
    )
}
