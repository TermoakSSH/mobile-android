package com.termoak.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.termoak.app.R

/**
 * "Mosh" of a host or group (0.8): its group's (`null`), when possible, or
 * SSH only; and its UDP ports, once it applies ([inherited]: what the group
 * gives) or they have a value.
 */
@Composable
internal fun MoshFields(
    mosh: Boolean?,
    onMosh: (Boolean?) -> Unit,
    ports: String,
    onPorts: (String) -> Unit,
    inherited: Boolean,
    inheritedPorts: String?,
    /** A host's form card; else, the outlined fields of the group's dialog. */
    card: Boolean,
    /** The host is reached through a jump host, a proxy or a private network. */
    indirect: Boolean = false,
    error: String? = null,
) {
    val on = mosh ?: inherited
    val options = listOf<Pair<Boolean?, String>>(
        null to stringResource(if (card) R.string.mosh_inherit else R.string.group_defaults_not_set),
        true to stringResource(R.string.mosh_on),
        false to stringResource(R.string.mosh_off),
    )
    val chosen = options.first { it.first == mosh }.second
    val hint = stringResource(
        when {
            on && mosh == null -> R.string.mosh_inherited_hint
            on -> R.string.mosh_on_hint
            else -> R.string.mosh_off_hint
        },
    )
    val portsHint = stringResource(R.string.mosh_ports_hint)
    val portsPlaceholder = inheritedPorts?.let { stringResource(R.string.editor_from_group, it) } ?: "60001:60999"
    val showPorts = on || ports.isNotBlank()
    val inset = Modifier.padding(horizontal = if (card) 16.dp else 0.dp, vertical = if (card) 4.dp else 0.dp)
    if (card) FormPicker(stringResource(R.string.mosh_label), chosen, options, onMosh)
    else Picker(stringResource(R.string.mosh_label), chosen, null, options, onMosh)
    Text(hint, inset, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (on && indirect) {
        Text(stringResource(R.string.mosh_route_hint), inset.testTag("mosh-route"), style = MaterialTheme.typography.bodySmall, color = Brand.Amber)
    }
    if (!showPorts) return
    if (card) {
        FormDivider()
        FormField(
            stringResource(R.string.mosh_ports), ports, { onPorts(it.trim()) }, placeholder = portsPlaceholder,
            // Digits and ":" or "-": the plain keyboard has them all.
            keyboard = KeyboardType.Ascii, error = error ?: portsHint, isError = error != null, imeAction = ImeAction.Done,
        )
    } else {
        OutlinedTextField(
            ports, { onPorts(it.trim()) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.mosh_ports)) },
            placeholder = { Text(portsPlaceholder) }, singleLine = true, isError = error != null,
            supportingText = { Text(error ?: portsHint) },
        )
    }
}
