package com.termoak.app.data

import android.app.Application
import com.termoak.ffi.TermoakException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Monitor and operations of a host: the requests, the answers and the rules. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HostOpsApiTest {
    private val asked = mutableListOf<String>()

    private fun api(answer: String) = HostOpsApi("h1") { method, path, body ->
        asked += listOfNotNull(method.name, path, body).joinToString(" ")
        answer
    }

    @Test
    fun parsesMetrics() {
        val m = HostOpsApi.parseMetrics(
            """{"collected_at_ms":1000,"hostname":"web1","os":"Ubuntu","uptime_secs":3600,"cpu_percent":42.5,"load_1":0.8,"mem_total_bytes":1000,
               "mem_used_bytes":500,"net_rx_bytes":10,"net_tx_bytes":null,"disks":[{"mount":"/","total_bytes":100,"used_bytes":40,"used_percent":40.0}],
               "top_processes":[{"pid":1,"user":"root","cpu_percent":12.0,"mem_percent":2.0,"command":"nginx"}]}""",
        )
        assertEquals("web1", m.hostname)
        assertEquals(42.5f, m.cpuPercent)
        assertEquals(10L, m.netRxBytes)
        assertNull(m.netTxBytes)
        assertEquals(DiskMetric("/", 100, 40, 40f), m.disks.single())
        assertEquals("nginx", m.topProcesses[0].command)
        // A host that says little: unknown, not zero.
        val bare = HostOpsApi.parseMetrics("""{"collected_at_ms":1,"cpu_percent":null}""")
        assertNull(bare.cpuPercent)
        assertNull(bare.memTotalBytes)
        assertTrue(bare.disks.isEmpty())
    }

    @Test
    fun parsesOps() {
        val ops = HostOpsApi.parseOps(
            """{"docker":{"available":true,"runtime":"podman","sudo":true,"containers":[{"id":"c1","name":"api","image":"api:1","state":"running","status":"Up","ports":""}]},
               "systemd":{"available":true,"units":[{"name":"nginx.service","active_state":"active","sub_state":"running","description":"Web"}]},
               "ports":{"available":true,"tool":"ss","ports":[{"proto":"tcp","address":"127.0.0.1","port":5432,"process":"postgres","pid":912,"local_only":true},
                 {"proto":"udp","address":"*","port":53,"process":"","pid":null,"local_only":false}]},
               "firewall":{"available":true,"backend":"ufw","active":false,"needs_root":true,"error":"root only","rules":[{"target":"22/tcp","action":"ALLOW","source":"Anywhere"}]},
               "cron":{"available":true,"jobs":[{"source":"crontab","schedule":"30 3 * * *","human":"Daily at 03:30","command":"/usr/local/bin/backup.sh","next_run":"2026-12-26 03:30","last_run":null}]}}""",
        )
        assertEquals("podman", ops.docker.runtime)
        assertTrue(ops.docker.sudo)
        assertEquals("api", ops.docker.containers.single().name)
        assertEquals("nginx.service", ops.systemd.units.single().name)
        assertEquals(912, ops.ports.ports[0].pid)
        assertTrue(ops.ports.ports[0].localOnly)
        assertNull(ops.ports.ports[1].pid)
        assertTrue(ops.firewall.needsRoot)
        assertEquals("root only", ops.firewall.error)
        assertEquals(FirewallRule("22/tcp", "ALLOW", "Anywhere"), ops.firewall.rules.single())
        assertEquals("2026-12-26 03:30", ops.cron.jobs[0].nextRun)
        assertNull(ops.cron.jobs[0].lastRun)
        // A section the server left out is not available.
        assertEquals(HostOpsSnapshot(), HostOpsApi.parseOps("{}"))
    }

    @Test
    fun requests() = runBlocking {
        val done = api("""{"ok":false,"timed_out":true,"exit_code":124,"stdout":"","stderr":"slow"}""")
        val r = done.systemdAction("getty@tty1.service", "restart", sudo = true)
        assertTrue(r.timedOut)
        assertFalse(r.ok)
        done.dockerAction("c 1/2", "stop")
        val log = api("""{"lines":"a\n","next_offset":2,"reset":true,"error":null}""")
        assertEquals(OpsLog("a\n", 2, reset = true), log.tailFile("/var/log/my app.log", from = 7))
        log.dockerLogs("c1")
        log.systemdLogs("""dev-disk\x2dby.device""", 50)
        assertEquals(
            listOf(
                """POST /api/v1/hosts/h1/ops/systemd/getty%40tty1.service/restart {"sudo":true}""",
                "POST /api/v1/hosts/h1/ops/docker/c%201%2F2/stop {}",
                "GET /api/v1/hosts/h1/logs/tail?path=%2Fvar%2Flog%2Fmy%20app.log&lines=300&from=7",
                "GET /api/v1/hosts/h1/ops/docker/c1/logs?tail=300",
                "GET /api/v1/hosts/h1/ops/systemd/dev-disk%5Cx2dby.device/logs?tail=50",
            ),
            asked,
        )
    }

    // ----- Rules -----

    private fun metrics(ms: Long, rx: Long?, tx: Long?) = HostMetrics(ms, "", "", null, null, null, null, null, rx, tx, emptyList(), emptyList())

    @Test
    fun polling() {
        FakeApiErrors.install()
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L), (0..5).map(OpsRules::pollDelayMs))
        fun server(status: Int, code: String) = TermoakException.Server(FakeApiErrors.with(status, code, "no"))
        assertTrue(OpsRules.isFinal(server(403, "forbidden")))
        assertTrue(OpsRules.isFinal(server(502, "auth_failed")))
        assertTrue(OpsRules.isFinal(server(502, "e2ee_host")))
        assertFalse(OpsRules.isFinal(server(502, "host_unreachable")))
        assertFalse(OpsRules.isFinal(server(429, "rate_limited")))
        assertTrue(OpsRules.isFinal(TermoakException.NotLoggedIn("")))
        assertFalse(OpsRules.isFinal(TermoakException.Network("no route")))
    }

    @Test
    fun networkRate() {
        assertEquals(500.0 to 100.0, OpsRules.netRate(metrics(0, 1000, 100), metrics(2000, 2000, 300)))
        assertNull(OpsRules.netRate(null, metrics(1, 1, 1)))
        assertNull(OpsRules.netRate(metrics(0, null, 1), metrics(1000, 5, 5)))
        // The host restarted: its counters went back.
        assertNull(OpsRules.netRate(metrics(0, 1000, 100), metrics(2000, 10, 1)))
        assertNull(OpsRules.netRate(metrics(5, 1, 1), metrics(5, 2, 2)))
    }

    @Test
    fun services() {
        fun unit(name: String, state: String, about: String = "") = SystemdUnit("$name.service", state, "", about)
        val all = listOf(unit("b", "inactive"), unit("c", "active", "Web server"), unit("a", "active"), unit("z", "failed"))
        assertEquals("z a c b", OpsRules.filterUnits(all, "", false).joinToString(" ") { it.name.removeSuffix(".service") })
        assertEquals(listOf("z.service"), OpsRules.filterUnits(all, "", true).map { it.name })
        assertEquals(listOf("c.service"), OpsRules.filterUnits(all, " WEB ", false).map { it.name })
        listOf("ssh.service", "sshd.socket", "sshd@1.service", "wg-quick@wg0.service", "tailscaled.service", "netplan-ovs.service")
            .forEach { assertTrue(it, OpsRules.isLifeline(it)) }
        listOf("nginx.service", "sshguard.service", "ssh.timer", "ssh").forEach { assertFalse(it, OpsRules.isLifeline(it)) }
    }

    @Test
    fun portsAndCommands() {
        assertEquals("127.0.0.1", OpsRules.tunnelDest("0.0.0.0"))
        assertEquals("127.0.0.1", OpsRules.tunnelDest("*"))
        assertEquals("localhost", OpsRules.tunnelDest("[::]"))
        assertEquals("127.0.0.53", OpsRules.tunnelDest("127.0.0.53%lo"))
        assertEquals("::1", OpsRules.tunnelDest("[::1]"))
        assertTrue(OpsRules.isWildcard("[::]"))
        assertFalse(OpsRules.isWildcard("10.0.0.4"))
        assertEquals(8080, OpsRules.localPort(80))
        assertEquals(5432, OpsRules.localPort(5432))
        assertEquals("docker exec -it api-1 sh", OpsRules.containerShell(DockerSummary(runtime = "docker"), "api-1"))
        assertEquals("sudo podman exec -it 'a b' sh", OpsRules.containerShell(DockerSummary(runtime = "podman", sudo = true), "a b"))
        assertEquals("'a'\\''; rm -rf /'", OpsRules.shellQuote("a'; rm -rf /"))
        assertEquals("''", OpsRules.shellQuote(""))
        assertEquals(true, OpsRules.ruleAllows("allow in"))
        assertEquals(false, OpsRules.ruleAllows("DROP"))
        assertNull(OpsRules.ruleAllows("log"))
    }

    @Test
    fun texts() {
        assertEquals("5m", OpsRules.uptime(300))
        assertEquals("2h 5m", OpsRules.uptime(7500))
        assertEquals("3d 1h", OpsRules.uptime(262_800))
        assertEquals("—", OpsRules.bytes(null as Long?))
        assertEquals("512 B", OpsRules.bytes(512L))
        assertEquals("bold plain", OpsRules.stripAnsi("\u001B[1mbold\u001B[0m \u001B]0;title\u0007plain\r"))
        assertEquals("denied", OpsRules.failure(OpsActionResult(false, stderr = " \u001B[31mdenied\u001B[0m\n")))
        assertEquals("exit 3", OpsRules.failure(OpsActionResult(false, exitCode = 3)))
    }

    // ----- Logs -----

    @Test
    fun followedFile() {
        val b = LogBuffer()
        assertTrue(b.apply(OpsLog("one\ntw", nextOffset = 6)))
        assertEquals(listOf("one", "tw"), b.lines)
        // The rest of a line that was half written.
        assertTrue(b.apply(OpsLog("o\nthree\n", nextOffset = 14)))
        assertEquals(listOf("one", "two", "three"), b.lines)
        assertFalse(b.apply(OpsLog("", nextOffset = 14)))
        assertTrue(b.apply(OpsLog("four\n", nextOffset = 19)))
        assertEquals(listOf("one", "two", "three", "four"), b.lines)
        // An answer that is only an error keeps what was read.
        assertFalse(b.apply(OpsLog("No such file", error = "No such file")))
        assertEquals(19L, b.offset)
        // Rotated: only what the new file has.
        assertTrue(b.apply(OpsLog("new\n", nextOffset = 4, reset = true)))
        assertEquals(listOf("new"), b.lines)
        assertEquals(listOf("new"), b.filtered(" NE "))
        assertTrue(b.filtered("x").isEmpty())
    }

    @Test
    fun logThatComesWhole() {
        // Containers and services have no offset: each answer is all there is.
        val b = LogBuffer()
        b.apply(OpsLog("a\nb\n"))
        assertFalse(b.apply(OpsLog("a\nb\n")))
        assertTrue(b.apply(OpsLog("b\nc\n")))
        assertEquals(listOf("b", "c"), b.lines)
        b.apply(OpsLog((1..6000).joinToString("\n", postfix = "\n")))
        assertEquals(OpsRules.MAX_LOG_LINES, b.lines.size)
        assertEquals("6000", b.lines.last())
    }
}
