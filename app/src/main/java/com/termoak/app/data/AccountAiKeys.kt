package com.termoak.app.data

import com.termoak.ffi.AccountHandle
import com.termoak.ffi.AiKeyInfo
import com.termoak.ffi.AiKeyTestResult
import com.termoak.ffi.AiTask
import com.termoak.ffi.TermoakException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A saved AI key along with its optional custom endpoint URL (`custom` provider). */
data class SavedAiKey(val info: AiKeyInfo, val baseUrl: String? = null)

/**
 * Your own AI API keys on **one account** (the one picked in the AI section),
 * not only the current one: `TermoakCore.listAiKeys` and friends work on the
 * current account, so these go through the account's handle and the same
 * endpoints (`/api/v1/me/ai/keys…`) the engine uses.
 */
class AccountAiKeys(private val handle: AccountHandle) {
    suspend fun list(): List<AiKeyInfo> = parsed { parseSavedKeys(handle.apiGet(PATH)).map { it.info } }

    suspend fun listSaved(): List<SavedAiKey> = parsed { parseSavedKeys(handle.apiGet(PATH)) }

    /** Saves the key (`null`: only model/url change), model (empty: default) and optional custom base URL. */
    suspend fun set(provider: String, key: String?, model: String?, baseUrl: String? = null): AiKeyInfo =
        parsed { parseKey(JSONObject(handle.apiPut(path(provider), setBody(key, model, baseUrl)))) }

    /** `false` if there was no key. */
    suspend fun delete(provider: String): Boolean {
        val reply = handle.apiDelete(path(provider))
        return runCatching { JSONObject(reply).optBoolean("deleted", true) }.getOrDefault(true)
    }

    /** Checks [key] (or the saved one when `null`) and optional [baseUrl] with its provider. */
    suspend fun test(provider: String, key: String?, baseUrl: String? = null): AiKeyTestResult =
        parsed { parseTest(handle.apiPost("${path(provider)}/test", testBody(key, baseUrl))) }

    /** Discovers available chat models from an OpenAI-compatible provider/key/URL. */
    suspend fun discoverModels(provider: String, key: String?, baseUrl: String? = null): List<String> =
        parsed {
            val o = JSONObject(handle.apiPost("${path(provider)}/models", testBody(key, baseUrl)))
            val arr = o.optJSONArray("models") ?: JSONArray()
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
        }

    /** A reply that isn't the JSON expected is a server error, like in the engine. */
    private inline fun <T> parsed(block: () -> T): T = try {
        block()
    } catch (e: JSONException) {
        throw TermoakException.Server(e.message ?: "invalid response")
    }

    companion object {
        const val PATH = "/api/v1/me/ai/keys"
        const val CUSTOM_PROVIDER = "custom"

        /** The provider as a path segment (the engine's rule): letters, digits, `-`, `_` and `.`. */
        fun path(provider: String): String {
            val p = provider.trim()
            if (p.isEmpty() || p.length > 64 || !p.all { it.isLetterOrDigit() && it.code < 128 || it in "-_." }) {
                throw TermoakException.Invalid("invalid AI provider \"${p.take(64)}\"")
            }
            return "$PATH/$p"
        }

        fun setBody(key: String?, model: String?, baseUrl: String? = null): String = JSONObject().apply {
            put("model", model?.trim()?.takeIf { it.isNotEmpty() } ?: JSONObject.NULL)
            key?.let { put("key", it.trim()) }
            baseUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { put("base_url", it) }
        }.toString()

        fun testBody(key: String?, baseUrl: String? = null): String = JSONObject().apply {
            put("key", key?.trim()?.takeIf { it.isNotEmpty() } ?: JSONObject.NULL)
            baseUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { put("base_url", it) }
        }.toString()

        fun messageBody(text: String, provider: String?, effort: String?): String = JSONObject().apply {
            put("text", text)
            put("provider", provider.orEmpty())
            put("effort", effort.orEmpty())
        }.toString()

        /**
         * Sends a message on an existing AI task while switching its provider/model
         * and/or effort on the fly (server 0.8+; older servers ignore extra fields).
         */
        suspend fun sendMessageWithOptions(
            handle: AccountHandle,
            taskId: String,
            text: String,
            provider: String?,
            effort: String?,
        ): AiTask {
            handle.apiPost("/api/v1/ai/tasks/$taskId/messages", messageBody(text, provider, effort))
            return handle.getAiTask(taskId)
        }

        fun retryBody(provider: String?, effort: String?): String = JSONObject().apply {
            put("provider", provider.orEmpty())
            put("effort", effort.orEmpty())
        }.toString()

        /**
         * Rewinds the last assistant turn of a finished task and retries it
         * with the chosen provider/model and effort (server 0.8+).
         */
        suspend fun retryTask(
            handle: AccountHandle,
            taskId: String,
            provider: String?,
            effort: String?,
        ): AiTask {
            handle.apiPost("/api/v1/ai/tasks/$taskId/retry", retryBody(provider, effort))
            return handle.getAiTask(taskId)
        }

        fun parseKeys(json: String): List<AiKeyInfo> = parseSavedKeys(json).map { it.info }

        fun parseSavedKeys(json: String): List<SavedAiKey> {
            val trimmed = json.trim()
            // An array; tolerate `{"keys": [...]}` too.
            val array = if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed).optJSONArray("keys") ?: JSONArray()
            return (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.let { o ->
                    SavedAiKey(
                        info = parseKey(o),
                        baseUrl = o.optString("base_url").takeIf { !o.isNull("base_url") && it.isNotEmpty() },
                    )
                }
            }
        }

        fun parseKey(o: JSONObject): AiKeyInfo = AiKeyInfo(
            provider = o.optString("provider"),
            label = o.optString("label"),
            model = o.optString("model").takeIf { !o.isNull("model") && it.isNotEmpty() },
            hint = o.optString("hint"),
            createdAt = o.optLong("created_at"),
            updatedAt = o.optLong("updated_at"),
        )

        fun parseTest(json: String): AiKeyTestResult {
            val o = JSONObject(json)
            return AiKeyTestResult(
                ok = o.optBoolean("ok"),
                error = o.optString("error").takeIf { !o.isNull("error") && it.isNotEmpty() },
                status = if (o.has("status") && !o.isNull("status")) o.optInt("status").toUShort() else null,
            )
        }
    }
}
