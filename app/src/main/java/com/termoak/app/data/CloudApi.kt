package com.termoak.app.data

import com.termoak.ffi.AccountHandle
import com.termoak.ffi.HttpMethod
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** An account of a provider (or a Proxmox VE cluster) whose servers are hosts of a vault. */
data class CloudIntegration(
    val id: String,
    val vaultId: String,
    val provider: String,
    val name: String,
    val endpoint: String? = null,
    val defaultUser: String = "root",
    val tagPrefix: String? = null,
    /** End of its token. */
    val hint: String = "",
    val networkId: String? = null,
    /** The certificate that was accepted (Proxmox). */
    val tlsFingerprint: String? = null,
    /** Minutes between automatic syncs (0: only by hand). */
    val autoSyncMinutes: Int = 0,
    val lastSyncAt: Long? = null,
    val lastCount: Int = 0,
    val lastError: String? = null,
)

data class CloudSyncReport(
    val discovered: Int,
    val created: Int,
    val updated: Int,
    /** Their host was deleted from the vault: not added again. */
    val ignored: Int = 0,
    /** Name and reason (`no_address` or `invalid`). */
    val skipped: List<Pair<String, String>> = emptyList(),
    /** Names of the hosts whose server the provider no longer lists. */
    val missing: List<String> = emptyList(),
) {
    /** Something to read besides the counts. */
    val hasDetails: Boolean get() = ignored > 0 || skipped.isNotEmpty() || missing.isNotEmpty()
}

/** The form of an integration, as typed. */
data class CloudForm(
    val provider: String = "hetzner",
    /** Vault of a new one. */
    val vaultId: String? = null,
    val name: String = "",
    /** Empty keeps the saved one. */
    val token: String = "",
    val endpoint: String = "",
    val networkId: String? = null,
    val defaultUser: String = "root",
    val tagPrefix: String = "",
    val autoSyncMinutes: Int = 0,
) {
    constructor(it: CloudIntegration) : this(
        provider = it.provider, vaultId = it.vaultId, name = it.name, endpoint = it.endpoint.orEmpty(), networkId = it.networkId,
        defaultUser = it.defaultUser, tagPrefix = it.tagPrefix.orEmpty(), autoSyncMinutes = it.autoSyncMinutes,
    )
}

/**
 * Cloud integrations without the interface: what each provider asks for and
 * the bodies of the requests. The web (`cloud-logic.js`) and the desktop
 * (`cloud_model.rs`) have the same rules.
 */
object CloudRules {
    const val PROXMOX = "proxmox"

    data class Provider(val id: String, val label: String, /** Where its tokens are created. */ val tokensUrl: String?)

    val PROVIDERS = listOf(
        Provider("hetzner", "Hetzner Cloud", "https://console.hetzner.cloud/"),
        Provider("digitalocean", "DigitalOcean", "https://cloud.digitalocean.com/account/api/tokens"),
        Provider("vultr", "Vultr", "https://my.vultr.com/settings/#settingsapi"),
        Provider(PROXMOX, "Proxmox VE", null),
    )

    fun label(id: String): String = PROVIDERS.firstOrNull { it.id == id }?.label ?: id

    /** Minutes between syncs that the form offers, with the current value if it was set with the API. */
    fun syncOptions(current: Int): List<Int> = (listOf(0, 60, 360, 1440) + current).filter { it >= 0 }.distinct().sorted()

    /** Proxmox address as people type it: `pve.lan` is `https://pve.lan:8006`. `null` if it is not one. */
    fun proxmoxUrl(text: String): String? {
        val raw = text.trim()
        if (raw.isEmpty()) return null
        val uri = runCatching { URI(if ("://" in raw) raw else "https://$raw") }.getOrNull() ?: return null
        val host = uri.host
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null || host.isNullOrEmpty()) return null
        return "https://${host.lowercase()}:${if (uri.port > 0) uri.port else 8006}"
    }

    enum class Problem { REQUIRED, ENDPOINT }

    /** What is missing or wrong in the form. */
    fun problem(form: CloudForm, creating: Boolean): Problem? = when {
        form.name.isBlank() || (creating && form.token.isBlank()) -> Problem.REQUIRED
        form.provider == PROXMOX && proxmoxUrl(form.endpoint) == null -> Problem.ENDPOINT
        else -> null
    }

    /** Body to create an integration, or (with [current]) to change it: only what is different. */
    fun body(form: CloudForm, current: CloudIntegration?): JSONObject {
        val proxmox = form.provider == PROXMOX
        val token = form.token.trim()
        val wanted = buildMap<String, Any?> {
            put("name", form.name.trim())
            put("default_user", form.defaultUser.trim().ifEmpty { "root" })
            put("tag_prefix", form.tagPrefix.trim())
            put("auto_sync_minutes", form.autoSyncMinutes)
            if (proxmox) {
                put("endpoint", proxmoxUrl(form.endpoint).orEmpty())
                put("network_id", form.networkId)
            }
        }
        val out = JSONObject()
        if (current == null) {
            out.put("provider", form.provider).put("token", token)
            form.vaultId?.let { out.put("vault_id", it) }
            wanted.forEach { (k, v) -> if (v != null && v != "") out.put(k, v) }
            return out
        }
        val saved = mapOf(
            "name" to current.name, "default_user" to current.defaultUser, "tag_prefix" to current.tagPrefix.orEmpty(),
            "auto_sync_minutes" to current.autoSyncMinutes, "endpoint" to current.endpoint.orEmpty(), "network_id" to current.networkId,
        )
        wanted.forEach { (k, v) -> if (v != saved[k]) out.put(k, v ?: JSONObject.NULL) }
        // Another server: the certificate that was accepted is not its own.
        if (out.has("endpoint") && current.tlsFingerprint != null) out.put("tls_fingerprint", "")
        if (token.isNotEmpty()) out.put("token", token)
        return out
    }

    /** Whether a change is worth a sync at once. */
    fun reconnects(body: JSONObject): Boolean = listOf("token", "endpoint", "network_id").any { body.has(it) }

    /** `ab12...` as `AB:12:...`, to compare it with what Proxmox shows. */
    fun fingerprintText(hex: String): String = hex.uppercase().chunked(2).joinToString(":")

    /** The certificate a sync asks to trust, or `null` (another error). */
    fun untrustedFingerprint(e: Throwable): String? {
        val info = ApiErrors.of(e)?.takeIf { it.code == "cloud_tls_untrusted" } ?: return null
        return ApiErrors.details(info).optString("fingerprint").takeIf { it.isNotEmpty() }
    }
}

/** The cloud integrations of an account (0.8: check [E2eeBook.cloud] first). */
class CloudApi(private val request: suspend (HttpMethod, String, String?) -> String) {
    constructor(handle: AccountHandle) : this({ method, path, body -> handle.apiRequest(method, path, body) })

    suspend fun list(): List<CloudIntegration> = parseList(request(HttpMethod.GET, PATH, null))

    suspend fun create(body: JSONObject): CloudIntegration = parse(JSONObject(request(HttpMethod.POST, PATH, body.toString())))

    suspend fun update(id: String, body: JSONObject): CloudIntegration =
        parse(JSONObject(request(HttpMethod.PATCH, "$PATH/$id", body.toString())))

    suspend fun trust(id: String, fingerprint: String): CloudIntegration = update(id, JSONObject().put("tls_fingerprint", fingerprint))

    suspend fun delete(id: String) {
        request(HttpMethod.DELETE, "$PATH/$id", null)
    }

    suspend fun sync(id: String): CloudSyncReport = parseReport(request(HttpMethod.POST, "$PATH/$id/sync", "{}"))

    companion object {
        private const val PATH = "/api/v1/cloud/integrations"

        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

        private fun objects(array: JSONArray?): List<JSONObject> =
            (0 until (array?.length() ?: 0)).mapNotNull { array?.optJSONObject(it) }

        fun parseList(json: String): List<CloudIntegration> = objects(JSONObject(json).optJSONArray("integrations")).map(::parse)

        fun parse(o: JSONObject): CloudIntegration = CloudIntegration(
            id = o.optString("id"),
            vaultId = o.optString("vault_id"),
            provider = o.optString("provider"),
            name = o.optString("name"),
            endpoint = o.text("endpoint"),
            defaultUser = o.text("default_user") ?: "root",
            tagPrefix = o.text("tag_prefix"),
            hint = o.optString("hint"),
            networkId = o.text("network_id"),
            tlsFingerprint = o.text("tls_fingerprint"),
            autoSyncMinutes = o.optInt("auto_sync_minutes"),
            lastSyncAt = if (o.isNull("last_sync_at")) null else o.optLong("last_sync_at"),
            lastCount = o.optInt("last_count"),
            lastError = o.text("last_error"),
        )

        fun parseReport(json: String): CloudSyncReport {
            val o = JSONObject(json)
            return CloudSyncReport(
                discovered = o.optInt("discovered"),
                created = o.optInt("created"),
                updated = o.optInt("updated"),
                ignored = o.optInt("ignored"),
                skipped = objects(o.optJSONArray("skipped")).map { it.optString("label") to it.optString("reason") },
                missing = objects(o.optJSONArray("missing")).map { it.optString("label") },
            )
        }
    }
}
