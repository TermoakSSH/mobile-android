package com.termoak.app.data

import com.termoak.ffi.AccountHandle
import com.termoak.ffi.HttpMethod
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class DiskMetric(val mount: String, val totalBytes: Long, val usedBytes: Long, val usedPercent: Float)

data class ProcessMetric(val pid: Int, val user: String, val cpuPercent: Float, val memPercent: Float, val command: String)

data class HostMetrics(
    val collectedAtMs: Long,
    val hostname: String,
    val os: String,
    val uptimeSecs: Long?,
    val cpuPercent: Float?,
    val load1: Float?,
    val memTotalBytes: Long?,
    val memUsedBytes: Long?,
    val netRxBytes: Long?,
    val netTxBytes: Long?,
    val disks: List<DiskMetric>,
    val topProcesses: List<ProcessMetric>,
)

data class DockerContainer(
    val id: String,
    val name: String,
    val image: String,
    val state: String,
    val status: String,
    val ports: String,
)

data class DockerSummary(
    val available: Boolean = false,
    /** `docker` or `podman`. */
    val runtime: String? = null,
    /** Read with `sudo -n`: the user is not in the docker group. */
    val sudo: Boolean = false,
    val error: String? = null,
    val containers: List<DockerContainer> = emptyList(),
)

data class SystemdUnit(val name: String, val activeState: String, val subState: String, val description: String)

data class SystemdSummary(val available: Boolean = false, val error: String? = null, val units: List<SystemdUnit> = emptyList())

data class ListeningPort(
    val proto: String,
    val address: String,
    val port: Int,
    val process: String,
    val pid: Int?,
    val localOnly: Boolean,
)

data class PortsSummary(val available: Boolean = false, val error: String? = null, val ports: List<ListeningPort> = emptyList())

data class FirewallRule(val target: String, val action: String, val source: String)

data class FirewallSummary(
    val available: Boolean = false,
    val backend: String? = null,
    val active: Boolean = false,
    /** There is a firewall, but only root can read its rules. */
    val needsRoot: Boolean = false,
    val error: String? = null,
    val rules: List<FirewallRule> = emptyList(),
)

data class CronJob(
    val source: String,
    val schedule: String,
    val human: String,
    val command: String,
    val nextRun: String?,
    val lastRun: String?,
)

data class CronSummary(val available: Boolean = false, val error: String? = null, val jobs: List<CronJob> = emptyList())

data class HostOpsSnapshot(
    val docker: DockerSummary = DockerSummary(),
    val systemd: SystemdSummary = SystemdSummary(),
    val ports: PortsSummary = PortsSummary(),
    val firewall: FirewallSummary = FirewallSummary(),
    val cron: CronSummary = CronSummary(),
)

data class OpsActionResult(
    val ok: Boolean,
    /** The server stopped waiting: the action may still finish on the host. */
    val timedOut: Boolean = false,
    val exitCode: Int = 0,
    val stdout: String = "",
    val stderr: String = "",
)

/** A piece of a log. */
data class OpsLog(
    val lines: String,
    /** Files: byte to continue from. */
    val nextOffset: Long? = null,
    /** The file started again (rotated or emptied): [lines] is all there is. */
    val reset: Boolean = false,
    val error: String? = null,
)

/**
 * Monitor and operations of a host over the server's REST API (0.8: check
 * [E2eeBook.ops] first). [request] is the handle's `apiRequest` (tests give
 * a stand-in).
 */
class HostOpsApi(private val hostId: String, private val request: suspend (HttpMethod, String, String?) -> String) {
    constructor(handle: AccountHandle, hostId: String) : this(hostId, { method, path, body -> handle.apiRequest(method, path, body) })

    private val base = "/api/v1/hosts/$hostId"

    suspend fun metrics(): HostMetrics = parseMetrics(get("metrics"))

    suspend fun ops(): HostOpsSnapshot = parseOps(get("ops"))

    suspend fun dockerAction(container: String, action: String): OpsActionResult =
        parseAction(request(HttpMethod.POST, "$base/ops/docker/${segment(container)}/$action", "{}"))

    suspend fun dockerLogs(container: String, tail: Int = LOG_LINES): OpsLog =
        parseLog(get("ops/docker/${segment(container)}/logs?tail=$tail"))

    suspend fun systemdAction(unit: String, action: String, sudo: Boolean): OpsActionResult =
        parseAction(request(HttpMethod.POST, "$base/ops/systemd/${segment(unit)}/$action", JSONObject().put("sudo", sudo).toString()))

    suspend fun systemdLogs(unit: String, tail: Int = LOG_LINES): OpsLog =
        parseLog(get("ops/systemd/${segment(unit)}/logs?tail=$tail"))

    /** The end of a file or, with [from], what was written since. */
    suspend fun tailFile(path: String, from: Long? = null, lines: Int = LOG_LINES): OpsLog =
        parseLog(get("logs/tail?path=${segment(path)}&lines=$lines" + (from?.let { "&from=$it" } ?: "")))

    private suspend fun get(path: String): String = request(HttpMethod.GET, "$base/$path", null)

    companion object {
        const val LOG_LINES = 300

        /** A path segment (or query value): `dev-disk\x2dby.device`, `getty@tty1.service`. */
        internal fun segment(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
        private fun JSONObject.long(key: String): Long? = if (isNull(key)) null else optLong(key)
        private fun JSONObject.float(key: String): Float? =
            if (isNull(key)) null else optDouble(key).takeIf { !it.isNaN() }?.toFloat()

        private fun <T> JSONObject.list(key: String, item: (JSONObject) -> T): List<T> {
            val array = optJSONArray(key) ?: JSONArray()
            return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(item) }
        }

        fun parseMetrics(json: String): HostMetrics {
            val o = JSONObject(json)
            return HostMetrics(
                collectedAtMs = o.optLong("collected_at_ms"),
                hostname = o.optString("hostname"),
                os = o.optString("os"),
                uptimeSecs = o.long("uptime_secs"),
                cpuPercent = o.float("cpu_percent"),
                load1 = o.float("load_1"),
                memTotalBytes = o.long("mem_total_bytes"),
                memUsedBytes = o.long("mem_used_bytes"),
                netRxBytes = o.long("net_rx_bytes"),
                netTxBytes = o.long("net_tx_bytes"),
                disks = o.list("disks") {
                    DiskMetric(it.optString("mount"), it.optLong("total_bytes"), it.optLong("used_bytes"), it.float("used_percent") ?: 0f)
                },
                topProcesses = o.list("top_processes") {
                    ProcessMetric(
                        it.optInt("pid"), it.optString("user"), it.float("cpu_percent") ?: 0f, it.float("mem_percent") ?: 0f,
                        it.optString("command"),
                    )
                },
            )
        }

        fun parseOps(json: String): HostOpsSnapshot {
            val o = JSONObject(json)
            fun section(key: String) = o.optJSONObject(key) ?: JSONObject()
            val docker = section("docker")
            val systemd = section("systemd")
            val ports = section("ports")
            val firewall = section("firewall")
            val cron = section("cron")
            return HostOpsSnapshot(
                docker = DockerSummary(
                    available = docker.optBoolean("available"),
                    runtime = docker.text("runtime"),
                    sudo = docker.optBoolean("sudo"),
                    error = docker.text("error"),
                    containers = docker.list("containers") {
                        DockerContainer(
                            it.optString("id"), it.optString("name"), it.optString("image"), it.optString("state"),
                            it.optString("status"), it.optString("ports"),
                        )
                    },
                ),
                systemd = SystemdSummary(
                    available = systemd.optBoolean("available"),
                    error = systemd.text("error"),
                    units = systemd.list("units") {
                        SystemdUnit(it.optString("name"), it.optString("active_state"), it.optString("sub_state"), it.optString("description"))
                    },
                ),
                ports = PortsSummary(
                    available = ports.optBoolean("available"),
                    error = ports.text("error"),
                    ports = ports.list("ports") {
                        ListeningPort(
                            it.optString("proto"), it.optString("address"), it.optInt("port"), it.optString("process"),
                            it.long("pid")?.toInt(), it.optBoolean("local_only"),
                        )
                    },
                ),
                firewall = FirewallSummary(
                    available = firewall.optBoolean("available"),
                    backend = firewall.text("backend"),
                    active = firewall.optBoolean("active"),
                    needsRoot = firewall.optBoolean("needs_root"),
                    error = firewall.text("error"),
                    rules = firewall.list("rules") { FirewallRule(it.optString("target"), it.optString("action"), it.optString("source")) },
                ),
                cron = CronSummary(
                    available = cron.optBoolean("available"),
                    error = cron.text("error"),
                    jobs = cron.list("jobs") {
                        CronJob(
                            it.optString("source"), it.optString("schedule"), it.optString("human"), it.optString("command"),
                            it.text("next_run"), it.text("last_run"),
                        )
                    },
                ),
            )
        }

        fun parseAction(json: String): OpsActionResult {
            val o = JSONObject(json)
            return OpsActionResult(
                ok = o.optBoolean("ok"),
                timedOut = o.optBoolean("timed_out"),
                exitCode = o.optInt("exit_code"),
                stdout = o.optString("stdout"),
                stderr = o.optString("stderr"),
            )
        }

        fun parseLog(json: String): OpsLog {
            val o = JSONObject(json)
            return OpsLog(o.optString("lines"), o.long("next_offset"), o.optBoolean("reset"), o.text("error"))
        }
    }
}
