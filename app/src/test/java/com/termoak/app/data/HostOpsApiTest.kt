package com.termoak.app.data

import android.app.Application
import com.termoak.app.files.SyntaxHighlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HostOpsApiTest {
    @Test
    fun parsesMetricsOpsAndCloudJson() {
        val m = HostOpsApi.parseMetrics(
            """{"collected_at_ms":1000,"hostname":"web1","os":"Ubuntu","uptime_secs":3600,"cpu_percent":42.5,"load_1":0.8,"mem_total_bytes":1000,"mem_used_bytes":500,"disks":[{"mount":"/","total_bytes":100,"used_bytes":40,"used_percent":40.0}],"top_processes":[{"pid":1,"user":"root","cpu_percent":12.0,"mem_percent":2.0,"command":"nginx"}]}""",
        )
        assertEquals("web1", m.hostname)
        assertEquals(42.5f, m.cpuPercent)
        assertEquals(1, m.disks.size)
        assertEquals("nginx", m.topProcesses[0].command)

        val ops = HostOpsApi.parseOps(
            """{"docker":{"available":true,"runtime":"docker","containers":[{"id":"c1","name":"api","image":"api:1","state":"running","status":"Up","ports":""}]},"systemd":{"available":true,"units":[{"name":"nginx.service","active_state":"active","sub_state":"running","description":"Web"}]},"ports":{"available":true,"tool":"ss","ports":[{"proto":"tcp","address":"127.0.0.1","port":5432,"process":"postgres","pid":912,"local_only":true}]},"firewall":{"available":true,"backend":"ufw","active":true,"status_text":"active","rules":[{"target":"22/tcp","action":"ALLOW","source":"Anywhere"}]},"cron":{"available":true,"jobs":[{"source":"crontab","schedule":"30 3 * * *","human":"Daily at 03:30","command":"/usr/local/bin/backup.sh"}]}}""",
        )
        assertTrue(ops.dockerAvailable)
        assertEquals("api", ops.containers[0].name)
        assertEquals("nginx.service", ops.units[0].name)
        assertTrue(ops.portsAvailable)
        assertEquals(5432, ops.ports[0].port)
        assertTrue(ops.ports[0].localOnly)
        assertTrue(ops.firewallActive)
        assertEquals("22/tcp", ops.firewallRules[0].target)
        assertEquals("Daily at 03:30", ops.cronJobs[0].human)

        val cloud = HostOpsApi.parseCloudList(
            """{"integrations":[{"id":"i1","vault_id":"v1","provider":"hetzner","name":"Prod","hint":"9999","last_count":5}]}""",
        )
        assertEquals(1, cloud.size)
        assertEquals("hetzner", cloud[0].provider)
    }

    @Test
    fun highlightsJsonAndShell() {
        val json = SyntaxHighlight.tokenizeLine(""""port": 8080, "ok": true""", SyntaxHighlight.Lang.JSON)
        assertTrue(json.any { it.first == "\"port\"" && it.second == SyntaxHighlight.Kind.KEY })
        assertTrue(json.any { it.first == "8080" && it.second == SyntaxHighlight.Kind.NUMBER })
        assertTrue(json.any { it.first == "true" && it.second == SyntaxHighlight.Kind.KEYWORD })
        assertEquals(SyntaxHighlight.Lang.SHELL_CONF, SyntaxHighlight.languageOf("nginx.conf"))
    }
}
