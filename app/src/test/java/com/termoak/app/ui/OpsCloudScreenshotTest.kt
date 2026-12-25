package com.termoak.app.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.termoak.app.R
import com.termoak.app.data.CloudApi
import com.termoak.app.data.FakeApiErrors
import com.termoak.app.data.HostOpsApi
import com.termoak.app.data.ListeningPort
import com.termoak.app.uiText
import com.termoak.ffi.AiPermissionMode
import com.termoak.ffi.AiProfile
import com.termoak.ffi.TermoakException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Operations on a host, cloud providers and AI profiles, used and drawn on
 * the JVM against a stand-in server. The PNGs are left in
 * app/build/screenshots/ops-cloud/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// The plain Application: TermoakApp loads the engine (a native library for Android only).
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp-port-xxhdpi")
class OpsCloudScreenshotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() = FakeApiErrors.install()

    private fun string(id: Int, vararg args: Any) = rule.activity.getString(id, *args)
    private fun plural(id: Int, n: Int, vararg args: Any) = rule.activity.resources.getQuantityString(id, n, *args)

    private fun save(name: String) {
        rule.waitForIdle()
        // With a dialog open, the dialog.
        val dialog = rule.onAllNodes(isRoot()).fetchSemanticsNodes().size > 1
        val node = if (dialog) rule.onNode(isDialog()) else rule.onRoot()
        val bitmap = node.captureToImage().asAndroidBitmap()
        File("build/screenshots/ops-cloud/$name.png").apply { parentFile!!.mkdirs() }
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val requests = mutableListOf<String>()

    private val ops = """{"docker":{"available":true,"runtime":"docker","sudo":true,"containers":[
          {"id":"c1","name":"api","image":"example/api:1.4","state":"running","status":"Up 3 days","ports":"0.0.0.0:8080->8080/tcp"},
          {"id":"c2","name":"worker","image":"example/worker:1.4","state":"exited","status":"Exited (1) 2 hours ago","ports":""},
          {"id":"c3","name":"cache","image":"redis:7","state":"paused","status":"Up 3 days (Paused)","ports":"6379/tcp"}]},
        "systemd":{"available":true,"units":[
          {"name":"ssh.service","active_state":"active","sub_state":"running","description":"OpenBSD Secure Shell server"},
          {"name":"nginx.service","active_state":"active","sub_state":"running","description":"A high performance web server"},
          {"name":"backup.service","active_state":"failed","sub_state":"failed","description":"Nightly backup"}]},
        "ports":{"available":true,"ports":[
          {"proto":"tcp","address":"0.0.0.0","port":22,"process":"sshd","pid":801,"local_only":false},
          {"proto":"tcp","address":"127.0.0.1","port":5432,"process":"postgres","pid":912,"local_only":true}]},
        "firewall":{"available":true,"backend":"ufw","active":true,"rules":[
          {"target":"22/tcp","action":"ALLOW IN","source":"Anywhere"},{"target":"23/tcp","action":"DENY IN","source":"Anywhere"}]},
        "cron":{"available":true,"jobs":[{"source":"crontab","schedule":"30 3 * * *","human":"Daily at 03:30","command":"/usr/local/bin/backup.sh"}]}}"""

    private fun opsApi(action: () -> String = { """{"ok":true}""" }) = HostOpsApi("h1") { method, path, body ->
        val what = path.removePrefix("/api/v1/hosts/h1/")
        if (method.name == "POST") requests += "$what ${body.orEmpty()}"
        when {
            method.name == "POST" -> action()
            what == "ops" -> ops
            what.startsWith("logs/tail") ->
                if ("from=" in what) """{"lines":"","next_offset":60}"""
                else """{"lines":"10:00 started\n10:01 GET / 200\n10:02 GET /old 404\n","next_offset":60}"""
            else -> """{"lines":"listening on :8080\nready\n"}"""
        }
    }

    private fun panel(api: HostOpsApi, dark: Boolean = false, file: String? = null, onType: (String) -> Unit = {}, onTunnel: (ListeningPort) -> Unit = {}) =
        rule.setContent {
            MaterialTheme(if (dark) darkColorScheme() else MaterialTheme.colorScheme) {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    HostOpsPanel(api, "web-1", Modifier.weight(1f), onType, onTunnel, file)
                }
            }
        }

    private fun tab(id: Int) = rule.onNodeWithText(string(id)).performScrollTo().performClick()

    @Test
    fun portsAndTunnel() {
        var asked: ListeningPort? = null
        panel(opsApi(), onTunnel = { asked = it })
        rule.waitUntil { rule.onAllNodesWithText("5432 · postgres").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(string(R.string.ops_ports_exposed_badge)).assertExists()
        save("ports")
        rule.onNodeWithText(string(R.string.ops_ports_local_only)).performClick()
        rule.onNodeWithText("22 · sshd").assertDoesNotExist()
        rule.onNodeWithText(string(R.string.ops_ports_tunnel)).performClick()
        assertEquals(5432, asked?.port)
        tab(R.string.ops_tab_firewall)
        rule.onNodeWithText("DENY IN").assertExists()
        save("firewall")
        tab(R.string.ops_tab_cron)
        rule.onNodeWithText("/usr/local/bin/backup.sh").assertExists()
        save("cron")
    }

    @Test
    fun stoppingAsksFirst() {
        panel(opsApi(), dark = true)
        tab(R.string.ops_tab_systemd)
        rule.waitUntil { rule.onAllNodesWithText("ssh.service").fetchSemanticsNodes().isNotEmpty() }
        save("services")
        rule.onNodeWithText(string(R.string.ops_systemd_sudo)).performClick()
        // The failed one goes first and only offers to start; then nginx and ssh.
        rule.onAllNodesWithText(string(R.string.ops_action_stop)).onLast().performClick()
        rule.onNodeWithText(string(R.string.ops_confirm_stop_title, "ssh.service")).assertExists()
        rule.onNodeWithText(string(R.string.ops_confirm_lifeline)).assertExists()
        save("confirm-lifeline")
        rule.onNodeWithText(string(R.string.common_cancel)).performClick()
        assertTrue(requests.isEmpty())
        rule.onAllNodesWithText(string(R.string.ops_action_restart)).onFirst().performClick()
        rule.onNodeWithText(string(R.string.ops_confirm_restart_title, "nginx.service")).assertExists()
        rule.onNodeWithText(string(R.string.ops_confirm_lifeline)).assertDoesNotExist()
        rule.onAllNodesWithText(string(R.string.ops_action_restart)).onLast().performClick()
        rule.waitUntil { rule.onAllNodesWithText(string(R.string.ops_done_restart, "nginx.service")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("""ops/systemd/nginx.service/restart {"sudo":true}"""), requests)
    }

    @Test
    fun failuresAreShown() {
        var answer = """{"ok":false,"exit_code":1,"stdout":"","stderr":"permission denied\n"}"""
        var typed = ""
        panel(opsApi { answer }, onType = { typed = it })
        tab(R.string.ops_tab_docker)
        rule.waitUntil { rule.onAllNodesWithText("worker").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(string(R.string.ops_docker_sudo)).assertExists()
        rule.onNodeWithText(string(R.string.ops_action_start)).performClick()
        rule.waitUntil { rule.onAllNodesWithText(string(R.string.ops_failed, "worker", "permission denied")).fetchSemanticsNodes().isNotEmpty() }
        save("containers-failure")
        answer = """{"ok":false,"timed_out":true}"""
        rule.onNodeWithText(string(R.string.ops_action_unpause)).performClick()
        rule.waitUntil { rule.onAllNodesWithText(string(R.string.ops_timed_out, "cache")).fetchSemanticsNodes().isNotEmpty() }
        // The shell is written in the terminal, not run by the sheet.
        rule.onNodeWithText(string(R.string.ops_docker_shell)).performClick()
        assertEquals("sudo docker exec -it api sh", typed)
        assertEquals(listOf("ops/docker/c2/start {}", "ops/docker/c3/unpause {}"), requests)
        rule.onAllNodesWithText(string(R.string.ops_logs_short)).onFirst().performClick()
        rule.waitUntil { rule.onAllNodesWithText("listening on :8080").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun fileLog() {
        panel(opsApi(), file = "/var/log/app.log")
        rule.mainClock.autoAdvance = false
        rule.waitUntil { rule.mainClock.advanceTimeByFrame(); rule.onAllNodesWithText("10:01 GET / 200").fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(500)
        rule.onNode(hasText(string(R.string.ops_logs_filter)) and hasSetTextAction()).performTextInput("404")
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("10:01 GET / 200").assertDoesNotExist()
        rule.onNodeWithText("10:02 GET /old 404").assertExists()
    }

    @Test
    fun noAnswer() {
        panel(HostOpsApi("h1") { _, _, _ -> throw TermoakException.Server(FakeApiErrors.with(502, "host_unreachable", "connection refused")) })
        rule.waitUntil { rule.onAllNodesWithText(string(R.string.activity_retry)).fetchSemanticsNodes().isNotEmpty() }
        save("no-answer")
    }

    @Test
    fun monitor() {
        val m = HostOpsApi.parseMetrics(
            """{"collected_at_ms":1000,"hostname":"web-1","os":"Debian 13","uptime_secs":262800,"cpu_percent":42.5,"load_1":0.8,"mem_total_bytes":8589934592,
               "mem_used_bytes":7087185920,"disks":[{"mount":"/","total_bytes":107374182400,"used_bytes":101374182400,"used_percent":94.4}],
               "top_processes":[{"pid":912,"user":"postgres","cpu_percent":12.0,"mem_percent":2.0,"command":"postgres"}]}""",
        )
        rule.setContent {
            MaterialTheme(darkColorScheme()) {
                Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
                    MonitorStrip(null, null, null, expanded = false, onExpand = {}, onClose = {})
                    MonitorStrip(m, 1200.0 to 340.0, null, expanded = true, onExpand = {}, onClose = {})
                    MonitorStrip(m, null, uiText(R.string.ops_load_failed), expanded = false, onExpand = {}, onClose = {})
                }
            }
        }
        rule.onNodeWithText(string(R.string.ops_monitor_loading)).assertExists()
        rule.onNodeWithText(string(R.string.ops_monitor_stale)).assertExists()
        assertEquals(2, rule.onAllNodesWithText("CPU 43 %").fetchSemanticsNodes().size)
        save("monitor")
    }

    // ----- Cloud -----

    private var syncs = 0

    private fun cloudApi(items: String, sync: () -> String) = CloudApi { method, path, body ->
        val what = path.removePrefix("/api/v1/cloud/integrations")
        if (method.name != "GET") requests += "${method.name} $what ${body.orEmpty()}".trim()
        when {
            method.name == "GET" -> """{"integrations":[$items]}"""
            what.endsWith("/sync") -> { syncs++; sync() }
            what == "/i1" -> rack
            else -> """{"id":"i9","vault_id":"v1","provider":"hetzner","name":"Production"}"""
        }
    }

    private fun cloud(api: CloudApi, vaults: List<Pair<String, String>> = listOf("v1" to "Personal", "v2" to "Ops")) = rule.setContent {
        MaterialTheme {
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                CloudSyncPanel(api, vaults, listOf(CloudNetwork("n1", "v1", "Rack")), Modifier.weight(1f))
            }
        }
    }

    private val rack = """{"id":"i1","vault_id":"v1","provider":"proxmox","name":"Rack","endpoint":"https://pve.lan:8006","hint":"9999","auto_sync_minutes":60,"last_sync_at":1000,"last_count":3}"""

    @Test
    fun connectAProvider() {
        cloud(cloudApi("") { """{"discovered":4,"created":4,"updated":0}""" })
        rule.waitUntil { rule.onAllNodesWithText(string(R.string.cloud_add_title)).fetchSemanticsNodes().isNotEmpty() }
        save("cloud-empty")
        rule.onNodeWithText(string(R.string.cloud_add_title)).performClick()
        rule.onNodeWithText(string(R.string.cloud_add)).performScrollTo().performClick()
        rule.onNodeWithText(string(R.string.cloud_required)).assertExists()
        rule.onNodeWithText("Proxmox VE").performClick()
        rule.onNodeWithTag("cloud-endpoint").assertExists()
        rule.onNodeWithText(string(R.string.cloud_network)).assertExists()
        save("cloud-form")
        rule.onNodeWithText("Hetzner Cloud").performScrollTo().performClick()
        rule.onNodeWithTag("cloud-endpoint").assertDoesNotExist()
        rule.onNodeWithTag("cloud-name").performTextInput("Production")
        rule.onNodeWithTag("cloud-token").performTextInput("tok")
        rule.onNodeWithText(string(R.string.cloud_add)).performScrollTo().performClick()
        rule.waitUntil { rule.onAllNodesWithText(string(R.string.cloud_sync_done, 4, 4, 0)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, syncs)
        assertTrue(requests[0], requests[0].startsWith("POST ") && "\"provider\":\"hetzner\"" in requests[0] && "\"vault_id\":\"v1\"" in requests[0])
    }

    @Test
    fun aCertificateIsAccepted() {
        var trusted = false
        val api = cloudApi(rack) {
            if (!trusted) {
                trusted = true
                throw TermoakException.Server(FakeApiErrors.with(502, "cloud_tls_untrusted", "own certificate", """{"fingerprint":"ab120f"}"""))
            }
            """{"discovered":3,"created":0,"updated":1,"ignored":1,"skipped":[{"label":"vm-7","reason":"no_address"}],"missing":[{"id":"x","label":"old-db"}]}"""
        }
        cloud(api)
        rule.waitUntil { rule.onAllNodesWithText("Rack").fetchSemanticsNodes().isNotEmpty() }
        save("cloud-list")
        rule.onNodeWithText(string(R.string.cloud_sync_now)).performClick()
        rule.waitUntil { rule.onAllNodesWithText("AB:12:0F").fetchSemanticsNodes().isNotEmpty() }
        save("cloud-certificate")
        rule.onNodeWithText(string(R.string.cloud_tls_accept)).performClick()
        rule.waitUntil { rule.onAllNodesWithText("old-db").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(plural(R.plurals.cloud_report_ignored, 1, 1)).assertExists()
        save("cloud-report")
        assertEquals(listOf("POST /i1/sync {}", """PATCH /i1 {"tls_fingerprint":"ab120f"}""", "POST /i1/sync {}"), requests)
    }

    @Test
    fun aFailedSyncSaysWhy() {
        cloud(cloudApi(rack) { throw TermoakException.Server(FakeApiErrors.with(502, "cloud_unauthorized", "The provider rejected the token")) })
        rule.waitUntil { rule.onAllNodesWithText("Rack").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(string(R.string.cloud_sync_now)).performClick()
        rule.waitUntil { requests.isNotEmpty() }
        rule.waitForIdle()
        // Reading the list again does not hide it.
        rule.onNodeWithText("rejected the token", substring = true).assertExists()
        rule.onNodeWithText(string(R.string.cloud_delete)).performClick()
        rule.onNodeWithText(string(R.string.cloud_delete_title)).assertExists()
        assertTrue(requests.none { it.startsWith("DELETE") })
    }

    // ----- AI profiles -----

    @Test
    fun aiProfiles() {
        val list = listOf(
            AiProfile("web_logs", "Logs", "Server text", "Server question", AiPermissionMode.READ_ONLY),
            AiProfile("new_one", "From a newer server", "What it does", "Its question", AiPermissionMode.AUTO),
        )
        var got: Triple<String?, String, List<String>>? = null
        rule.setContent { MaterialTheme { AiProfileChips(list, "new_one") { p, prompt, all -> got = Triple(p?.id, prompt, all) } } }
        rule.onNodeWithText("What it does").assertExists()
        rule.onNodeWithText(string(R.string.ai_profile_web_logs)).performClick()
        val question = string(R.string.ai_profile_web_logs_prompt)
        assertEquals(Triple("web_logs", question, listOf(question, "Its question")), got)
        // Tapping the chosen one leaves it.
        rule.onNodeWithText("From a newer server").performClick()
        assertEquals(null, got?.first)
    }
}
