package com.termoak.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.termoak.ffi.AiChoice

/**
 * The AI chosen for a conversation (Compose state). Once the conversation
 * exists it shows what it uses, and only what the person changed is sent
 * with the next message or retry: the rest stays as it is on the server.
 */
class AiPick {
    /** `null`: the server's default. */
    var provider by mutableStateOf<String?>(null)
        private set

    /** `null`: the provider's default. */
    var model by mutableStateOf<String?>(null)
        private set
    var effort by mutableStateOf<String?>(null)
        private set
    private var providerChosen = false
    private var effortChosen = false

    /** `provider::model`, for a new conversation. */
    val spec: String? get() = AiTaskForm.provider(provider, model)

    /** What the person changed (`""` goes back to the default), or `null`: nothing. */
    val choice: AiChoice?
        get() = if (!providerChosen && !effortChosen) null
        else AiChoice(provider = if (providerChosen) spec.orEmpty() else null, effort = if (effortChosen) effort.orEmpty() else null)

    fun choose(provider: String?, model: String?, effort: String?) {
        if (provider != this.provider || model != this.model) providerChosen = true
        if (effort != this.effort) effortChosen = true
        this.provider = provider
        this.model = model
        this.effort = effort
    }

    /** What the conversation uses ([spec]: its provider), unless something else is being chosen. */
    fun follow(spec: String?, effort: String?) {
        if (!providerChosen) {
            val parts = spec.orEmpty().takeIf { it != "auto" }.orEmpty().split("::", limit = 2)
            provider = parts[0].ifBlank { null }
            model = parts.getOrNull(1)?.ifBlank { null }
        }
        if (!effortChosen) this.effort = effort?.ifBlank { null }
    }

    /** The server has it: from now on the conversation says what it uses. */
    fun sent() {
        providerChosen = false
        effortChosen = false
    }
}
