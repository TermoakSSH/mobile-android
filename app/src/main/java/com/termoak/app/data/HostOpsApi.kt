package com.termoak.app.data

import com.termoak.ffi.AccountHandle
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class DiskMetric(
    val mount: String,
    val totalBytes: Long,
    val usedBytes: Long,
    val usedPercent: Float,
)

data class ProcessMetric(
    val pid: Int,
    val user: String,
    val cpuPercent: Float,
    val memPercent: Float,
    val command: String,
)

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

data class DockerContainerInfo(
    val id: String,
    val name: String,
    val image: String,
    val state: String,
    val status: String,
    val ports: String,
)

data class SystemdUnitInfo(
    val name: String,
    val activeState: String,
    val subState: String,
    val description: String,
)

data class ListeningPortInfo(
    val proto: String,
    val address: String,
    val port: Int,
    val process: String,
    val pid: Int?,
    val localOnly: Boolean,
)

data class FirewallRuleInfo(
    val target: String,
    val action: String,
    val source: String,
)

data class CronJobInfo(
    val source: String,
    val schedule: String,
    val human: String,
    val command: String,
)

data class HostOpsSnapshot(
    val dockerAvailable: Boolean,
    val dockerRuntime: String,
    val containers: List<DockerContainerInfo>,
    val systemdAvailable: Boolean,
    val units: List<SystemdUnitInfo>,
    val portsAvailable: Boolean = false,
    val portsTool: String? = null,
    val ports: List<ListeningPortInfo> = emptyList(),
    val firewallAvailable: Boolean = false,
    val firewallBackend: String? = null,
    val firewallActive: Boolean = false,
    val firewallStatus: String = "",
    val firewallRules: List<FirewallRuleInfo> = emptyList(),
    val cronJobs: List<CronJobInfo> = emptyList(),
)

data class CloudIntegrationInfo(
    val id: String,
    val vaultId: String,
    val provider: String,
    val name: String,
    val endpoint: String?,
    val hint: String,
    val lastSyncAt: Long?,
    val lastCount: Long,
    val lastError: String?,
)

data class CloudSyncResult(
    val discovered: Int,
    val created: Int,
    val updated: Int,
)

/**
 * Agentless host monitoring, Docker/systemd/tail operations, and Cloud/Proxmox
 * sync over the server's REST API (server 0.8+; no UniFFI changes needed).
 */
class HostOpsApi(private val handle: AccountHandle) {
    suspend fun metrics(hostId: String): HostMetrics =
        parseMetrics(handle.apiGet("/api/v1/hosts/$hostId/metrics"))

    suspend fun ops(hostId: String): HostOpsSnapshot =
        parseOps(handle.apiGet("/api/v1/hosts/$hostId/ops"))

    suspend fun dockerAction(hostId: String, containerId: String, action: String): Boolean {
        val o = JSONObject(handle.apiPost("/api/v1/hosts/$hostId/ops/docker/$containerId/$action", "{}"))
        return o.optBoolean("ok", false)
    }

    suspend fun dockerLogs(hostId: String, containerId: String, tail: Int = 200): String {
        val o = JSONObject(handle.apiGet("/api/v1/hosts/$hostId/ops/docker/$containerId/logs?tail=$tail"))
        return o.optString("lines")
    }

    suspend fun systemdAction(hostId: String, unit: String, action: String, sudo: Boolean = false): Boolean {
        val body = JSONObject().put("sudo", sudo).toString()
        val o = JSONObject(handle.apiPost("/api/v1/hosts/$hostId/ops/systemd/$unit/$action", body))
        return o.optBoolean("ok", false)
    }

    suspend fun systemdLogs(hostId: String, unit: String, tail: Int = 200): String {
        val o = JSONObject(handle.apiGet("/api/v1/hosts/$hostId/ops/systemd/$unit/logs?tail=$tail"))
        return o.optString("lines")
    }

    suspend fun tailFile(hostId: String, path: String, lines: Int = 200): String {
        val enc = URLEncoder.encode(path, "UTF-8")
        val o = JSONObject(handle.apiGet("/api/v1/hosts/$hostId/logs/tail?path=$enc&lines=$lines"))
        return o.optString("lines")
    }

    suspend fun listCloudIntegrations(): List<CloudIntegrationInfo> =
        parseCloudList(handle.apiGet("/api/v1/cloud/integrations"))

    suspend fun createCloudIntegration(
        provider: String,
        name: String,
        token: String,
        endpoint: String? = null,
        defaultUser: String = "root",
        tagPrefix: String? = null,
    ): CloudIntegrationInfo {
        val body = JSONObject().apply {
            put("provider", provider)
            put("name", name.trim())
            put("token", token.trim())
            put("default_user", defaultUser.trim().ifEmpty { "root" })
            endpoint?.trim()?.takeIf { it.isNotEmpty() }?.let { put("endpoint", it) }
            tagPrefix?.trim()?.takeIf { it.isNotEmpty() }?.let { put("tag_prefix", it) }
        }.toString()
        return parseCloudItem(JSONObject(handle.apiPost("/api/v1/cloud/integrations", body)))
    }

    suspend fun syncCloudIntegration(id: String): CloudSyncResult {
        val o = JSONObject(handle.apiPost("/api/v1/cloud/integrations/$id/sync", "{}"))
        return CloudSyncResult(
            discovered = o.optInt("discovered"),
            created = o.optInt("created"),
            updated = o.optInt("updated"),
        )
    }

    suspend fun deleteCloudIntegration(id: String) {
        handle.apiDelete("/api/v1/cloud/integrations/$id")
    }

    companion object {
        fun parseMetrics(json: String): HostMetrics {
            val o = JSONObject(json)
            val disksArr = o.optJSONArray("disks") ?: JSONArray()
            val disks = (0 until disksArr.length()).mapNotNull { i ->
                disksArr.optJSONObject(i)?.let { d ->
                    DiskMetric(
                        mount = d.optString("mount"),
                        totalBytes = d.optLong("total_bytes"),
                        usedBytes = d.optLong("used_bytes"),
                        usedPercent = d.optDouble("used_percent", 0.0).toFloat(),
                    )
                }
            }
            val psArr = o.optJSONArray("top_processes") ?: JSONArray()
            val procs = (0 until psArr.length()).mapNotNull { i ->
                psArr.optJSONObject(i)?.let { p ->
                    ProcessMetric(
                        pid = p.optInt("pid"),
                        user = p.optString("user"),
                        cpuPercent = p.optDouble("cpu_percent", 0.0).toFloat(),
                        memPercent = p.optDouble("mem_percent", 0.0).toFloat(),
                        command = p.optString("command"),
                    )
                }
            }
            return HostMetrics(
                collectedAtMs = o.optLong("collected_at_ms"),
                hostname = o.optString("hostname"),
                os = o.optString("os"),
                uptimeSecs = if (o.has("uptime_secs") && !o.isNull("uptime_secs")) o.optLong("uptime_secs") else null,
                cpuPercent = if (o.has("cpu_percent") && !o.isNull("cpu_percent")) o.optDouble("cpu_percent").toFloat() else null,
                load1 = if (o.has("load_1") && !o.isNull("load_1")) o.optDouble("load_1").toFloat() else null,
                memTotalBytes = if (o.has("mem_total_bytes") && !o.isNull("mem_total_bytes")) o.optLong("mem_total_bytes") else null,
                memUsedBytes = if (o.has("mem_used_bytes") && !o.isNull("mem_used_bytes")) o.optLong("mem_used_bytes") else null,
                netRxBytes = if (o.has("net_rx_bytes") && !o.isNull("net_rx_bytes")) o.optLong("net_rx_bytes") else null,
                netTxBytes = if (o.has("net_tx_bytes") && !o.isNull("net_tx_bytes")) o.optLong("net_tx_bytes") else null,
                disks = disks,
                topProcesses = procs,
            )
        }

        fun parseOps(json: String): HostOpsSnapshot {
            val o = JSONObject(json)
            val dk = o.optJSONObject("docker") ?: JSONObject()
            val cArr = dk.optJSONArray("containers") ?: JSONArray()
            val containers = (0 until cArr.length()).mapNotNull { i ->
                cArr.optJSONObject(i)?.let { c ->
                    DockerContainerInfo(
                        id = c.optString("id"),
                        name = c.optString("name"),
                        image = c.optString("image"),
                        state = c.optString("state"),
                        status = c.optString("status"),
                        ports = c.optString("ports"),
                    )
                }
            }
            val sd = o.optJSONObject("systemd") ?: JSONObject()
            val uArr = sd.optJSONArray("units") ?: JSONArray()
            val units = (0 until uArr.length()).mapNotNull { i ->
                uArr.optJSONObject(i)?.let { u ->
                    SystemdUnitInfo(
                        name = u.optString("name"),
                        activeState = u.optString("active_state"),
                        subState = u.optString("sub_state"),
                        description = u.optString("description"),
                    )
                }
            }
            val pt = o.optJSONObject("ports") ?: JSONObject()
            val pArr = pt.optJSONArray("ports") ?: JSONArray()
            val ports = (0 until pArr.length()).mapNotNull { i ->
                pArr.optJSONObject(i)?.let { p ->
                    ListeningPortInfo(
                        proto = p.optString("proto"),
                        address = p.optString("address"),
                        port = p.optInt("port"),
                        process = p.optString("process"),
                        pid = if (p.has("pid") && !p.isNull("pid")) p.optInt("pid") else null,
                        localOnly = p.optBoolean("local_only"),
                    )
                }
            }
            val fw = o.optJSONObject("firewall") ?: JSONObject()
            val rArr = fw.optJSONArray("rules") ?: JSONArray()
            val rules = (0 until rArr.length()).mapNotNull { i ->
                rArr.optJSONObject(i)?.let { r ->
                    FirewallRuleInfo(
                        target = r.optString("target"),
                        action = r.optString("action"),
                        source = r.optString("source"),
                    )
                }
            }
            val cr = o.optJSONObject("cron") ?: JSONObject()
            val jArr = cr.optJSONArray("jobs") ?: JSONArray()
            val cronJobs = (0 until jArr.length()).mapNotNull { i ->
                jArr.optJSONObject(i)?.let { j ->
                    CronJobInfo(
                        source = j.optString("source"),
                        schedule = j.optString("schedule"),
                        human = j.optString("human"),
                        command = j.optString("command"),
                    )
                }
            }
            return HostOpsSnapshot(
                dockerAvailable = dk.optBoolean("available"),
                dockerRuntime = dk.optString("runtime", "docker").ifBlank { "docker" },
                containers = containers,
                systemdAvailable = sd.optBoolean("available"),
                units = units,
                portsAvailable = pt.optBoolean("available"),
                portsTool = pt.optString("tool").takeIf { !pt.isNull("tool") && it.isNotEmpty() },
                ports = ports,
                firewallAvailable = fw.optBoolean("available"),
                firewallBackend = fw.optString("backend").takeIf { !fw.isNull("backend") && it.isNotEmpty() },
                firewallActive = fw.optBoolean("active"),
                firewallStatus = fw.optString("status_text"),
                firewallRules = rules,
                cronJobs = cronJobs,
            )
        }

        fun parseCloudList(json: String): List<CloudIntegrationInfo> {
            val o = JSONObject(json)
            val arr = o.optJSONArray("integrations") ?: JSONArray()
            return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::parseCloudItem) }
        }

        fun parseCloudItem(o: JSONObject): CloudIntegrationInfo = CloudIntegrationInfo(
            id = o.optString("id"),
            vaultId = o.optString("vault_id"),
            provider = o.optString("provider"),
            name = o.optString("name"),
            endpoint = o.optString("endpoint").takeIf { !o.isNull("endpoint") && it.isNotEmpty() },
            hint = o.optString("hint"),
            lastSyncAt = if (o.has("last_sync_at") && !o.isNull("last_sync_at")) o.optLong("last_sync_at") else null,
            lastCount = o.optLong("last_count"),
            lastError = o.optString("last_error").takeIf { !o.isNull("last_error") && it.isNotEmpty() },
        )
    }
}
