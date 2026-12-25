package com.termoak.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.termoak.app.R
import com.termoak.app.TermoakApp
import com.termoak.app.data.AccessRules
import com.termoak.app.data.AccessTexts
import com.termoak.app.data.HostCa
import com.termoak.app.data.HostCaApi
import com.termoak.app.data.HostCaRules
import com.termoak.app.data.HostCert
import com.termoak.app.data.HostCertInfo
import com.termoak.app.data.SignHow
import com.termoak.app.data.SignedHost
import com.termoak.app.userMessage
import com.termoak.ffi.SshHost
import com.termoak.ffi.TermoakException
import kotlinx.coroutines.launch

/**
 * The authority that vouches for hosts, of a team or (with [teamId] `null`)
 * yours, under the one for people ([CaPanel]): create it, its fingerprint,
 * the `known_hosts` line for other clients, rotate, disable, the hosts it
 * signed and revocation. A host is signed from its menu.
 */
@Composable
fun HostCaPanel(app: TermoakApp, accountId: String, teamId: String?, teamName: String?) {
    val res = LocalResources.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val api = remember(accountId) { app.accounts.handle(accountId)?.let(::HostCaApi) } ?: return
    var ca by remember { mutableStateOf<HostCa?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var rotating by remember { mutableStateOf(false) }
    var disabling by remember { mutableStateOf(false) }
    var certsOpen by remember { mutableStateOf(false) }
    var revokingKey by remember { mutableStateOf(false) }
    suspend fun load() {
        try {
            ca = api.authority(teamId)
            error = null
        } catch (e: TermoakException) {
            error = e.userMessage(res, R.string.team_security_load_failed)
        }
    }
    LaunchedEffect(accountId, teamId) { load() }
    fun act(done: Int, block: suspend (HostCaApi) -> Unit) {
        scope.launch {
            busy = true
            try {
                block(api)
                load()
                // The vaults say whose certificates to trust.
                app.accounts.sync(accountId)
                snackbar.showSnackbar(res.getString(done))
            } catch (e: TermoakException) {
                snackbar.showSnackbar(e.userMessage(res, R.string.team_security_load_failed))
            } finally {
                busy = false
            }
        }
    }
    HostCaContent(
        ca, error, busy,
        onCreate = { algorithm -> act(R.string.host_ca_created) { it.create(teamId, algorithm) } },
        onRotate = { rotating = true }, onDisable = { disabling = true },
        onCertificates = { certsOpen = true }, onRevokeKey = { revokingKey = true },
    )
    if (rotating) {
        var hours by remember { mutableStateOf("720") }
        val valid = HostCaRules.overlapHours(hours)
        AlertDialog(
            onDismissRequest = { rotating = false },
            title = { Text(stringResource(R.string.host_ca_rotate_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.host_ca_rotate_message))
                    OutlinedTextField(
                        hours, { hours = it.filter(Char::isDigit).take(4) }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.ca_rotate_overlap)) }, isError = valid == null,
                        supportingText = { Text(stringResource(if (valid == null) R.string.host_ca_rotate_overlap_error else R.string.host_ca_rotate_overlap_hint)) },
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = valid != null, onClick = {
                    rotating = false
                    act(R.string.host_ca_rotated) { it.rotate(teamId, valid!!) }
                }) { Text(stringResource(R.string.ca_rotate_ok)) }
            },
            dismissButton = { TextButton(onClick = { rotating = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
    if (disabling) {
        val word = if (teamId == null) "personal" else teamName.orEmpty().trim()
        var typed by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { disabling = false },
            title = { Text(stringResource(R.string.host_ca_disable_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.host_ca_disable_message))
                    Text(stringResource(R.string.ca_disable_type, word), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(word) })
                }
            },
            confirmButton = {
                TextButton(enabled = typed.trim() == word, onClick = {
                    disabling = false
                    act(R.string.host_ca_disabled) { it.disable(teamId, word) }
                }) { Text(stringResource(R.string.ca_disable_ok), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { disabling = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
    if (revokingKey) {
        var key by remember { mutableStateOf("") }
        val ok = HostCaRules.hostKeyOk(key)
        AlertDialog(
            onDismissRequest = { revokingKey = false },
            title = { Text(stringResource(R.string.host_ca_revoke_key_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.host_ca_revoke_key_message))
                    HostKeyField(key, ok) { key = it }
                }
            },
            confirmButton = {
                TextButton(enabled = ok, onClick = {
                    revokingKey = false
                    act(R.string.host_ca_revoked) { it.revokeKey(teamId, key) }
                }) { Text(stringResource(R.string.ca_revoke_key_ok), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { revokingKey = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
    if (certsOpen) HostCertificatesDialog(api, teamId, hostName = { id -> app.hostLabel(id, accountId) }) { certsOpen = false }
}

/** The label of a host of an account (`null`: not synced here). */
private fun TermoakApp.hostLabel(id: String, accountId: String): String? =
    runCatching { core.getHost(id, accountId).label }.getOrNull()?.ifBlank { null }

@Composable
private fun HostKeyField(key: String, ok: Boolean, onChange: (String) -> Unit) {
    val wrong = key.isNotBlank() && !ok
    OutlinedTextField(
        key, onChange, Modifier.fillMaxWidth().testTag("host-key"), label = { Text(stringResource(R.string.host_ca_sign_key)) },
        minLines = 2, isError = wrong, placeholder = { Text("ssh-ed25519 AAAA…") },
        supportingText = { Text(stringResource(if (wrong) R.string.ca_revoke_key_invalid else R.string.host_ca_sign_key_hint)) },
    )
}

/** The panel's content (the screenshot tests draw it with data). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HostCaContent(
    ca: HostCa?,
    error: String?,
    busy: Boolean,
    onCreate: (String) -> Unit,
    onRotate: () -> Unit,
    onDisable: () -> Unit,
    onCertificates: () -> Unit,
    onRevokeKey: () -> Unit,
) {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    FormSection(stringResource(R.string.host_ca_title)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.host_ca_hint), style = MaterialTheme.typography.bodySmall, color = muted)
            when {
                error != null -> Text(error, color = MaterialTheme.colorScheme.error)
                ca == null -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                !ca.exists -> {
                    Text(stringResource(R.string.host_ca_none))
                    if (ca.canManage) {
                        var algorithm by remember { mutableStateOf("ed25519") }
                        Picker(
                            stringResource(R.string.ca_algorithm_label),
                            stringResource(if (algorithm == "ed25519") R.string.ca_algorithm_ed25519 else R.string.ca_algorithm_ecdsa), null,
                            listOf("ed25519" to stringResource(R.string.ca_algorithm_ed25519), "ecdsa-p256" to stringResource(R.string.ca_algorithm_ecdsa)),
                        ) { algorithm = it }
                        Button(onClick = { onCreate(algorithm) }, enabled = !busy, modifier = Modifier.testTag("host-ca-create")) {
                            Text(stringResource(R.string.host_ca_create))
                        }
                    }
                }
                else -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Pill(stringResource(R.string.ca_status_active), Brand.Green)
                        Text(
                            listOf(
                                ca.algorithm.orEmpty(), stringResource(R.string.ca_created_at, AccessTexts.date(ca.createdAt)),
                                pluralStringResource(R.plurals.host_ca_signed, ca.certificates, ca.certificates),
                            ).joinToString(" · "),
                            Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall, color = muted,
                        )
                    }
                    CopyBlock(stringResource(R.string.ca_fingerprint), ca.fingerprint, stringResource(R.string.ca_copy_fingerprint)) {
                        copyText(context, "fingerprint", ca.fingerprint)
                        scope.launch { snackbar.showSnackbar(res.getString(R.string.ca_copied_fingerprint)) }
                    }
                    ca.previous.forEach { (fingerprint, until) ->
                        Text(
                            stringResource(R.string.host_ca_retiring, fingerprint, until?.let { AccessTexts.dateTime(it) }.orEmpty()),
                            style = MaterialTheme.typography.bodySmall, color = Brand.Amber,
                        )
                    }
                    Text(stringResource(R.string.host_ca_how), style = MaterialTheme.typography.bodyMedium)
                    val lines = ca.knownHosts.joinToString("\n")
                    CopyBlock(stringResource(R.string.host_ca_known_hosts), lines, stringResource(R.string.ca_copy_lines)) {
                        copyText(context, "known_hosts", lines)
                        scope.launch { snackbar.showSnackbar(res.getString(R.string.host_ca_copied_known_hosts)) }
                    }
                    Text(stringResource(R.string.host_ca_known_hosts_hint), style = MaterialTheme.typography.bodySmall, color = muted)
                    if (ca.canManage) {
                        HorizontalDivider()
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = onCertificates, modifier = Modifier.testTag("host-ca-certs")) { Text(stringResource(R.string.host_ca_certs_title)) }
                            TextButton(onClick = onRevokeKey) { Text(stringResource(R.string.host_ca_revoke_key_button)) }
                            TextButton(onClick = onRotate, enabled = !busy) { Text(stringResource(R.string.ca_rotate_button)) }
                            TextButton(onClick = onDisable, enabled = !busy) { Text(stringResource(R.string.ca_disable_button), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun certStateText(c: HostCert, now: Long): Pair<String, androidx.compose.ui.graphics.Color> = when (c.state(now)) {
    HostCert.State.VALID -> stringResource(R.string.ca_cert_until, AccessTexts.dateTime(c.validBefore)) to Brand.Green
    HostCert.State.SOON -> stringResource(R.string.host_ca_cert_soon, AccessTexts.dateTime(c.validBefore)) to Brand.Amber
    HostCert.State.EXPIRED -> stringResource(R.string.ca_cert_expired) to MaterialTheme.colorScheme.error
    HostCert.State.REVOKED -> stringResource(R.string.ca_cert_revoked) to MaterialTheme.colorScheme.error
}

/** A certificate: its state, names and the host's key. */
@Composable
private fun CertSummary(c: HostCert, title: String? = null) {
    val (text, color) = certStateText(c, System.currentTimeMillis())
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        title?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
        Text(c.principals.joinToString(", "), style = MaterialTheme.typography.bodySmall)
        Text(c.keyFingerprint, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The hosts the authority signed, and revoking one. */
@Composable
private fun HostCertificatesDialog(api: HostCaApi, teamId: String?, hostName: (String) -> String?, onDismiss: () -> Unit) {
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<HostCert>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var revoking by remember { mutableStateOf<HostCert?>(null) }
    suspend fun load() {
        try {
            list = api.certificates(teamId)
            error = null
        } catch (e: TermoakException) {
            error = e.userMessage(res, R.string.team_security_load_failed)
        }
    }
    fun nameOf(c: HostCert): String = c.hostId?.let(hostName) ?: c.principals.firstOrNull().orEmpty()
    LaunchedEffect(Unit) { load() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.host_ca_certs_title)) },
        text = {
            val l = list
            Column {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                when {
                    l == null -> if (error == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    l.isEmpty() -> Text(stringResource(R.string.host_ca_certs_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(l, key = { it.serial }) { c ->
                            Column(Modifier.padding(vertical = 8.dp)) {
                                CertSummary(c, "#${c.serial} · ${nameOf(c)}")
                                if (c.state(System.currentTimeMillis()).let { it == HostCert.State.VALID || it == HostCert.State.SOON }) {
                                    TextButton(onClick = { revoking = c }) { Text(stringResource(R.string.ca_revoke_serial), color = MaterialTheme.colorScheme.error) }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
    )
    revoking?.let { c ->
        ConfirmDialog(
            stringResource(R.string.ca_cert_revoke_confirm, c.serial.toString()), stringResource(R.string.host_ca_revoke_message, nameOf(c)),
            stringResource(R.string.ca_revoke_key_ok), destructive = true, onDismiss = { revoking = null },
        ) {
            scope.launch {
                try {
                    api.revoke(teamId, c.serial)
                    load()
                } catch (e: TermoakException) {
                    error = e.userMessage(res, R.string.team_security_load_failed)
                }
            }
        }
    }
}

/** "Host certificate…" of a host's menu: the one it has, and signing its key. */
@Composable
fun HostCertificateDialog(app: TermoakApp, host: SshHost, onDismiss: () -> Unit) {
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    val api = remember(host.id) { host.accountId?.let { app.accounts.handle(it) }?.let(::HostCaApi) } ?: return
    var info by remember { mutableStateOf<HostCertInfo?>(null) }
    var signed by remember { mutableStateOf<SignedHost?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(host.id) {
        try {
            info = api.ofHost(host.id)
        } catch (e: TermoakException) {
            error = e.userMessage(res, R.string.team_security_load_failed)
        }
    }
    HostCertificateForm(host.label, host.address, info, signed, error, busy, onDismiss = onDismiss) { how, names, days, key ->
        scope.launch {
            busy = true
            error = null
            try {
                signed = api.sign(host.id, HostCaRules.signBody(how, host.address, names, days, key))
            } catch (e: TermoakException) {
                error = e.userMessage(res, R.string.team_security_load_failed)
            } finally {
                busy = false
            }
        }
    }
}

/** The dialog with its data (the screenshot tests draw it [inline]). */
@Composable
fun HostCertificateForm(
    label: String,
    address: String,
    info: HostCertInfo?,
    signed: SignedHost?,
    error: String?,
    busy: Boolean,
    inline: Boolean = false,
    onDismiss: () -> Unit,
    onSign: (SignHow, String, Int, String) -> Unit,
) {
    val current = info?.certificate
    var how by remember { mutableStateOf(SignHow.INSTALL) }
    var names by remember(current) { mutableStateOf(HostCaRules.extraNames(address, current?.principals.orEmpty().joinToString(",")).joinToString(", ")) }
    var days by remember { mutableIntStateOf(365) }
    var key by remember { mutableStateOf("") }
    val canSign = info?.canSign == true && signed == null
    MaybeInlineDialog(
        inline = inline,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.host_ca_sign_title, label)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                when {
                    signed != null -> SignedHostContent(signed)
                    info == null -> if (error == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    else -> {
                        if (canSign) Text(stringResource(R.string.host_ca_sign_hint))
                        if (current != null) CertSummary(current)
                        else Text(stringResource(R.string.host_ca_cert_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!canSign) {
                            Text(stringResource(if (info.available) R.string.host_ca_sign_managers_only else R.string.host_ca_sign_no_ca))
                        } else {
                            OutlinedTextField(
                                names, { names = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.host_ca_sign_names)) },
                                placeholder = { Text("web-1, web-1.example.com") },
                                supportingText = { Text(stringResource(R.string.host_ca_sign_names_hint, address)) },
                            )
                            Picker(stringResource(R.string.host_ca_sign_days), daysText(days), null, HostCaRules.DAYS.map { it to daysText(it) }) { days = it }
                            Picker(
                                stringResource(R.string.host_ca_sign_how), stringResource(howText(how).first), null,
                                SignHow.entries.map { it to stringResource(howText(it).first) },
                            ) { how = it }
                            Text(stringResource(howText(how).second), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (how == SignHow.KEY) HostKeyField(key, HostCaRules.hostKeyOk(key)) { key = it }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (canSign) {
                TextButton(
                    enabled = !busy && (how != SignHow.KEY || HostCaRules.hostKeyOk(key)), modifier = Modifier.testTag("host-sign"),
                    onClick = { onSign(how, names, days, key) },
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(stringResource(if (current != null) R.string.host_ca_sign_renew else R.string.host_ca_sign_ok))
                }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
            }
        },
        dismissButton = { if (canSign) TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

private fun howText(how: SignHow): Pair<Int, Int> = when (how) {
    SignHow.INSTALL -> R.string.host_ca_sign_how_install to R.string.host_ca_sign_how_install_hint
    SignHow.SCRIPT -> R.string.host_ca_sign_how_script to R.string.host_ca_sign_how_script_hint
    SignHow.KEY -> R.string.host_ca_sign_how_key to R.string.host_ca_sign_how_key_hint
}

@Composable
private fun daysText(days: Int): String =
    if (days % 365 == 0) pluralStringResource(R.plurals.host_ca_sign_years, days / 365, days / 365)
    else pluralStringResource(R.plurals.access_duration_days, days, days)

/** Installed, or the command to run on the host. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SignedHostContent(s: SignedHost) {
    val context = LocalContext.current
    val res = LocalResources.current
    Text(stringResource(if (s.installed) R.string.host_ca_sign_installed else R.string.host_ca_sign_done))
    s.installError?.let { Text(stringResource(R.string.host_ca_sign_install_failed, it), color = Brand.Amber) }
    CertSummary(s.certificate)
    if (!s.installed) {
        val command = AccessRules.installCommand(s.script)
        var copied by remember { mutableStateOf(false) }
        Text(stringResource(R.string.host_ca_sign_script_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer {
            Text(command, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 5)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { copyText(context, "install", command); copied = true }) {
                Icon(Icons.Outlined.ContentCopy, null, Modifier.size(16.dp))
                Text(stringResource(R.string.ca_install_copy), Modifier.padding(start = 6.dp))
            }
            OutlinedButton(onClick = { shareText(context, res.getString(R.string.ca_install_title), command) }) {
                Icon(Icons.Outlined.Share, null, Modifier.size(16.dp))
                Text(stringResource(R.string.ca_install_share), Modifier.padding(start = 6.dp))
            }
        }
        if (copied) Text(stringResource(R.string.ca_copied_install), style = MaterialTheme.typography.bodySmall, color = Brand.Green)
    }
}
