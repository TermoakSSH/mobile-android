package com.termoak.app.data

import com.termoak.ffi.AccountHandle
import com.termoak.ffi.HttpMethod
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** The authority that vouches for the hosts of a team or of your own vaults. */
data class HostCa(
    /** `null`: there is none yet. */
    val algorithm: String?,
    val fingerprint: String,
    val createdAt: Long,
    /** Replaced ones that are still trusted: fingerprint and until when. */
    val previous: List<Pair<String, Long?>>,
    /** `@cert-authority` lines for other SSH clients. */
    val knownHosts: List<String>,
    /** Certificates that are valid now. */
    val certificates: Int,
    val canManage: Boolean,
) {
    val exists: Boolean get() = algorithm != null
}

data class HostCert(
    val serial: Long,
    val hostId: String?,
    val principals: List<String>,
    val keyFingerprint: String,
    val validBefore: Long,
    val createdAt: Long,
    val revoked: Boolean,
) {
    enum class State { VALID, /** Ends within 30 days. */ SOON, EXPIRED, REVOKED }

    fun state(now: Long): State = when {
        revoked -> State.REVOKED
        validBefore <= now -> State.EXPIRED
        validBefore - now <= SOON_MS -> State.SOON
        else -> State.VALID
    }

    companion object {
        const val SOON_MS = 30L * 86_400_000
    }
}

/** A host's certificate and whether you may sign it. */
data class HostCertInfo(val available: Boolean, val canSign: Boolean, val certificate: HostCert?)

/** What signing a host gave: installed, or the script to run on it. */
data class SignedHost(val certificate: HostCert, val script: String, val installed: Boolean, val installError: String?)

/** How the certificate gets to the host: the server installs it, it gives you a script, or you paste the host's key. */
enum class SignHow { INSTALL, SCRIPT, KEY }

/**
 * Host certificates (0.8, TEAMS-SECURITY.md §4.10) without the interface.
 * The web (`host-ca.js`) and the desktop (`host_ca.rs`) have the same rules.
 */
object HostCaRules {
    /** Lengths offered for a certificate (days). */
    val DAYS = listOf(90, 180, 365, 730, 1825)

    /** The names besides the host's address, which the server always adds. */
    fun extraNames(address: String, text: String): List<String> {
        val own = address.trim().lowercase()
        return text.split(',', ' ', '\n', '\t').map { it.trim().lowercase() }.filter { it.isNotEmpty() && it != own }.distinct()
    }

    /** Hours the previous authority stays trusted (`null`: not valid). */
    fun overlapHours(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..2160 }

    /** The host key pasted by hand is one that sshd has certificates for. */
    fun hostKeyOk(key: String): Boolean = AccessRules.looksLikePublicKey(key) && !key.trim().startsWith("sk-")

    fun signBody(how: SignHow, address: String, names: String, days: Int, key: String): JSONObject {
        val body = JSONObject()
            .put("principals", JSONArray(extraNames(address, names)))
            .put("days", days)
            .put("install", how == SignHow.INSTALL)
        if (how == SignHow.KEY) body.put("public_key", key.trim())
        return body
    }
}

/** The host CA of a team ([teamId]) or yours (`null`), and the certificate of a host. [request] is the handle's `apiRequest`. */
class HostCaApi(private val request: suspend (HttpMethod, String, String?) -> String) {
    constructor(handle: AccountHandle) : this({ method, path, body -> handle.apiRequest(method, path, body) })

    suspend fun authority(teamId: String?): HostCa = parseCa(request(HttpMethod.GET, base(teamId), null))

    suspend fun create(teamId: String?, algorithm: String): HostCa =
        parseCa(request(HttpMethod.POST, base(teamId), JSONObject().put("algorithm", algorithm).toString()))

    suspend fun rotate(teamId: String?, overlapHours: Int): HostCa =
        parseCa(request(HttpMethod.POST, base(teamId) + "/rotate", JSONObject().put("overlap_hours", overlapHours).toString()))

    /** [confirm]: the team's name, or `personal`. */
    suspend fun disable(teamId: String?, confirm: String) {
        request(HttpMethod.DELETE, base(teamId) + "?confirm=" + URLEncoder.encode(confirm, "UTF-8"), null)
    }

    suspend fun certificates(teamId: String?): List<HostCert> {
        val a = JSONArray(request(HttpMethod.GET, base(teamId) + "/certificates?limit=200", null))
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map(::parseCert)
    }

    suspend fun revoke(teamId: String?, serial: Long) {
        request(HttpMethod.POST, base(teamId) + "/revoke", JSONObject().put("serial", serial).toString())
    }

    /** A host's key: every certificate for it, and it gets no more. */
    suspend fun revokeKey(teamId: String?, publicKey: String) {
        request(HttpMethod.POST, base(teamId) + "/revoke", JSONObject().put("public_key", publicKey.trim()).toString())
    }

    suspend fun ofHost(hostId: String): HostCertInfo {
        val o = JSONObject(request(HttpMethod.GET, "/api/v1/hosts/$hostId/host-certificate", null))
        return HostCertInfo(o.optBoolean("available"), o.optBoolean("can_sign"), o.optJSONObject("certificate")?.let(::parseCert))
    }

    suspend fun sign(hostId: String, body: JSONObject): SignedHost {
        val o = JSONObject(request(HttpMethod.POST, "/api/v1/hosts/$hostId/host-certificate", body.toString()))
        return SignedHost(
            parseCert(o.getJSONObject("certificate")), o.optString("script"), o.optBoolean("installed"),
            if (o.isNull("install_error")) null else o.optString("install_error").ifBlank { null },
        )
    }

    companion object {
        private fun base(teamId: String?): String = if (teamId == null) "/api/v1/me/ca/host" else "/api/v1/teams/$teamId/ca/host"

        private fun strings(a: JSONArray?): List<String> = (0 until (a?.length() ?: 0)).map { a!!.optString(it) }

        fun parseCa(json: String): HostCa {
            val o = JSONObject(json)
            val ca = o.optJSONObject("ca")
            val previous = o.optJSONArray("previous") ?: JSONArray()
            return HostCa(
                algorithm = ca?.optString("algorithm"),
                fingerprint = ca?.optString("fingerprint").orEmpty(),
                createdAt = ca?.optLong("created_at") ?: 0,
                previous = (0 until previous.length()).mapNotNull { previous.optJSONObject(it) }
                    .filter { it.optString("status") == "retiring" }
                    .map { it.optString("fingerprint") to (if (it.isNull("retire_at")) null else it.optLong("retire_at")) },
                knownHosts = strings(o.optJSONArray("known_hosts")),
                certificates = o.optInt("certificates"),
                canManage = o.optBoolean("can_manage"),
            )
        }

        fun parseCert(o: JSONObject): HostCert = HostCert(
            serial = o.optLong("serial"),
            hostId = if (o.isNull("host_id")) null else o.optString("host_id"),
            principals = strings(o.optJSONArray("principals")),
            keyFingerprint = o.optString("key_fingerprint"),
            validBefore = o.optLong("valid_before"),
            createdAt = o.optLong("created_at"),
            revoked = !o.isNull("revoked_at"),
        )
    }
}
