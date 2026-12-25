package com.termoak.app.data

import com.termoak.ffi.TermoakException

/**
 * Monitor and operations of a host without the interface: the log buffer,
 * what is worth reading again, which services keep you connected and the
 * command the sheet writes. The web (`ops-logic.js`) and the desktop
 * (`ops_model.rs`) have the same rules.
 */
object OpsRules {
    /** Lines a log keeps. */
    const val MAX_LOG_LINES = 5000

    /** Services drawn at a time (a host has hundreds). */
    const val UNITS_PAGE = 60

    /** Time between two readings of a followed log. */
    const val FOLLOW_MS = 2500L

    /** Whether an answer of the server will be the same next time. */
    fun isFinal(status: Int, code: String?): Boolean =
        status in setOf(400, 401, 403, 404, 409) || code.orEmpty().let {
            it.startsWith("e2ee_") || it.startsWith("access_") || it in setOf("auth_failed", "host_key_changed", "host_key_unknown")
        }

    fun isFinal(e: Throwable): Boolean {
        if (e is TermoakException.NotLoggedIn || e is TermoakException.SessionExpired) return true
        val info = ApiErrors.of(e) ?: return false
        return isFinal(info.status.toInt(), info.code)
    }

    /** Time to the next reading after [failures] errors in a row. */
    fun pollDelayMs(failures: Int): Long = (5_000L shl failures.coerceIn(0, 4)).coerceAtMost(60_000L)

    /** Bytes per second received and sent between two readings (`null`: unknown, e.g. the host restarted). */
    fun netRate(before: HostMetrics?, now: HostMetrics): Pair<Double, Double>? {
        val ms = now.collectedAtMs - (before ?: return null).collectedAtMs
        val rx = (now.netRxBytes ?: return null) - (before.netRxBytes ?: return null)
        val tx = (now.netTxBytes ?: return null) - (before.netTxBytes ?: return null)
        if (ms <= 0 || rx < 0 || tx < 0) return null
        return rx * 1000.0 / ms to tx * 1000.0 / ms
    }

    private val escapes = Regex("\u001B(?:\\[[^@-~]*(?:[@-~]|$)|\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\?|$)|[^\\[\\]]|$)")

    /** Text without terminal escape sequences (colours, titles) and carriage returns. */
    fun stripAnsi(text: String): String = (if ('\u001B' in text) escapes.replace(text, "") else text).replace("\r", "")

    /** Whether the unit is at work. */
    fun isActive(unit: SystemdUnit): Boolean = unit.activeState in setOf("active", "activating", "reloading")

    /** Units that match the filters: the failed ones, the active ones and the rest. */
    fun filterUnits(units: List<SystemdUnit>, query: String, failedOnly: Boolean): List<SystemdUnit> {
        val q = query.trim()
        return units
            .filter { !failedOnly || it.activeState == "failed" }
            .filter { q.isEmpty() || it.name.contains(q, true) || it.description.contains(q, true) }
            .sortedWith(compareBy({ if (it.activeState == "failed") 0 else if (isActive(it)) 1 else 2 }, { it.name }))
    }

    private val lifelines = setOf(
        "ssh", "sshd", "dropbear", "network", "networking", "NetworkManager", "systemd-networkd", "systemd-resolved", "dhcpcd",
        "wpa_supplicant", "wg-quick", "tailscaled", "headscale", "zerotier-one", "ufw", "firewalld", "nftables", "iptables",
        "ip6tables", "netfilter-persistent",
    )
    private val lifelinePrefixes = listOf("netplan", "wireguard", "openvpn", "strongswan", "cloudflared", "netbird")

    /** Whether the connection to the host may depend on a service: stopping it can leave you without a way in. */
    fun isLifeline(unit: String): Boolean {
        val name = listOf(".service", ".socket").firstOrNull { unit.endsWith(it) }?.let { unit.removeSuffix(it) } ?: return false
        val base = name.substringBefore('@')
        return base in lifelines || lifelinePrefixes.any { base.startsWith(it) }
    }

    /** Whether a firewall rule lets traffic in (`null`: neither yes nor no). */
    fun ruleAllows(action: String): Boolean? {
        val a = action.uppercase()
        return when {
            listOf("ALLOW", "ACCEPT", "LIMIT").any { it in a } -> true
            listOf("DENY", "DROP", "REJECT").any { it in a } -> false
            else -> null
        }
    }

    private fun bareAddress(address: String): String = address.substringBefore('%').removePrefix("[").removeSuffix("]")

    /** The port listens on every interface of the host. */
    fun isWildcard(address: String): Boolean = bareAddress(address) in setOf("", "*", "0.0.0.0", "::")

    /** Where a tunnel reaches a listening port, from the host itself. */
    fun tunnelDest(address: String): String = when (val a = bareAddress(address)) {
        "", "*", "0.0.0.0" -> "127.0.0.1"
        "::" -> "localhost"
        else -> a
    }

    /** Local port to ask for: apps can't open the ones below 1024. */
    fun localPort(port: Int): Int = if (port < 1024) port + 8000 else port

    /** A word safe to paste in a POSIX shell. */
    fun shellQuote(s: String): String =
        if (s.isNotEmpty() && s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_@%+=:,./-" }) s
        else "'" + s.replace("'", "'\\''") + "'"

    /** Command that opens a shell in a container. */
    fun containerShell(docker: DockerSummary, id: String): String =
        (if (docker.sudo) "sudo " else "") + (if (docker.runtime == "podman") "podman" else "docker") + " exec -it ${shellQuote(id)} sh"

    fun uptime(secs: Long): String {
        val d = secs / 86400
        val h = secs % 86400 / 3600
        val m = secs % 3600 / 60
        return if (d > 0) "${d}d ${h}h" else if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    fun bytes(count: Double?): String {
        if (count == null || count < 0) return "—"
        val units = listOf("B", "KB", "MB", "GB", "TB")
        var v = count
        var u = 0
        while (v >= 1024 && u < units.lastIndex) {
            v /= 1024
            u++
        }
        return (if (v >= 100 || u == 0) "%.0f %s" else "%.1f %s").format(v, units[u])
    }

    fun bytes(count: Long?): String = bytes(count?.toDouble())

    /** Why an action failed, in the host's words. */
    fun failure(r: OpsActionResult): String =
        r.stderr.trim().ifEmpty { r.stdout.trim() }.ifEmpty { "exit ${r.exitCode}" }.let { stripAnsi(it) }.take(500)
}

/** What a log view has read so far. */
class LogBuffer {
    var lines: List<String> = emptyList()
        private set

    /** The last line has no line break yet: more of it may come. */
    private var partial = false

    /** Byte to continue from (files). */
    var offset: Long? = null
        private set

    /**
     * Adds an answer, or replaces what there was if it is not the
     * continuation. An answer that is only an error (its text also comes in
     * `lines`, for older apps) keeps what was read. Returns whether the
     * lines changed.
     */
    fun apply(log: OpsLog): Boolean {
        if (log.error != null && log.error.trim() == log.lines.trim()) return false
        val more = offset != null && !log.reset
        offset = log.nextOffset
        if (more && log.lines.isEmpty()) return false
        val before = lines
        val text = OpsRules.stripAnsi(log.lines)
        val added = if (text.isEmpty()) mutableListOf() else text.split('\n').toMutableList()
        // `a\n` is one line, not one and an empty one.
        if (text.endsWith('\n')) added.removeAt(added.lastIndex)
        val kept = if (more) lines.toMutableList() else mutableListOf()
        if (more && partial && kept.isNotEmpty() && text.isNotEmpty()) {
            val rest = if (added.isEmpty()) "" else added.removeAt(0)
            kept[kept.lastIndex] = kept.last() + rest
        }
        lines = (kept + added).takeLast(OpsRules.MAX_LOG_LINES)
        partial = text.isNotEmpty() && !text.endsWith('\n')
        return lines != before
    }

    fun filtered(query: String): List<String> = query.trim().let { q -> if (q.isEmpty()) lines else lines.filter { it.contains(q, true) } }
}
