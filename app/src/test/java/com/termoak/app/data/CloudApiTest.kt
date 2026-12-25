package com.termoak.app.data

import android.app.Application
import com.termoak.ffi.TermoakException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Cloud integrations: what the form accepts and sends, and what the server answers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CloudApiTest {
    private val saved = CloudIntegration(
        "i1", "v1", "proxmox", "Rack", "https://pve.lan:8006", "root", "pve", "9999", networkId = "n1", tlsFingerprint = "ab12", autoSyncMinutes = 60,
    )

    @Test
    fun proxmoxAddress() {
        assertEquals("https://pve.lan:8006", CloudRules.proxmoxUrl(" pve.lan "))
        assertEquals("https://pve.lan:443", CloudRules.proxmoxUrl("https://PVE.lan:443/"))
        assertEquals("https://10.0.0.5:8006", CloudRules.proxmoxUrl("10.0.0.5:8006"))
        assertEquals("https://[fd00::1]:8006", CloudRules.proxmoxUrl("https://[fd00::1]"))
        listOf("", "http://pve.lan", "https://user:pw@pve.lan", "https://", "a b").forEach { assertNull(it, CloudRules.proxmoxUrl(it)) }
    }

    @Test
    fun problems() {
        assertEquals(CloudRules.Problem.REQUIRED, CloudRules.problem(CloudForm(name = "a"), creating = true))
        assertNull(CloudRules.problem(CloudForm(name = "a"), creating = false))
        assertEquals(CloudRules.Problem.REQUIRED, CloudRules.problem(CloudForm(name = " ", token = "t"), creating = true))
        assertEquals(CloudRules.Problem.ENDPOINT, CloudRules.problem(CloudForm("proxmox", name = "a", token = "t"), creating = true))
        assertNull(CloudRules.problem(CloudForm("proxmox", name = "a", token = "t", endpoint = "pve"), creating = true))
    }

    private fun JSONObject.fields(): Map<String, Any> = keys().asSequence().associateWith { get(it) }

    @Test
    fun bodies() {
        val new = CloudForm("hetzner", "v1", " Prod ", " tok ", endpoint = "ignored", defaultUser = "", autoSyncMinutes = 0)
        assertEquals(
            mapOf("provider" to "hetzner", "vault_id" to "v1", "name" to "Prod", "token" to "tok", "default_user" to "root", "auto_sync_minutes" to 0),
            CloudRules.body(new, null).fields(),
        )
        // Only what changed, and nothing when nothing did.
        assertEquals(0, CloudRules.body(CloudForm(saved), saved).length())
        val renamed = CloudRules.body(CloudForm(saved).copy(name = "Rack 2", tagPrefix = ""), saved)
        assertEquals(mapOf("name" to "Rack 2", "tag_prefix" to ""), renamed.fields())
        assertFalse(CloudRules.reconnects(renamed))
        // Another server forgets the certificate of the old one; leaving the network sends null.
        val moved = CloudRules.body(CloudForm(saved).copy(endpoint = "pve2.lan", networkId = null, token = "new"), saved)
        assertEquals("https://pve2.lan:8006", moved.getString("endpoint"))
        assertEquals("", moved.getString("tls_fingerprint"))
        assertTrue(moved.has("network_id") && moved.isNull("network_id"))
        assertEquals("new", moved.getString("token"))
        assertTrue(CloudRules.reconnects(moved))
    }

    @Test
    fun certificate() {
        FakeApiErrors.install()
        assertEquals("AB:12:0F", CloudRules.fingerprintText("ab120f"))
        val e = TermoakException.Server(FakeApiErrors.with(502, "cloud_tls_untrusted", "own certificate", """{"fingerprint":"ab12"}"""))
        assertEquals("ab12", CloudRules.untrustedFingerprint(e))
        assertNull(CloudRules.untrustedFingerprint(TermoakException.Server(FakeApiErrors.with(502, "cloud_unauthorized", "no"))))
        assertEquals(listOf(0, 15, 60, 360, 1440), CloudRules.syncOptions(15))
        assertEquals(listOf(0, 60, 360, 1440), CloudRules.syncOptions(60))
    }

    @Test
    fun requests() = runBlocking {
        val asked = mutableListOf<String>()
        val one = """{"id":"i1","vault_id":"v1","provider":"vultr","name":"Lab","endpoint":null,"default_user":"admin","hint":"9999","auto_sync_minutes":60,"last_sync_at":5,"last_count":3,"last_error":"token rejected"}"""
        val api = CloudApi { method, path, body ->
            asked += listOfNotNull(method.name, path.removePrefix("/api/v1/cloud/integrations"), body).joinToString(" ")
            when {
                path.endsWith("/sync") ->
                    """{"discovered":4,"created":1,"updated":2,"ignored":1,"skipped":[{"label":"db","reason":"no_address"}],"missing":[{"id":"h","label":"old"}]}"""
                method.name == "GET" -> """{"integrations":[$one]}"""
                else -> one
            }
        }
        val item = api.list().single()
        assertEquals(CloudIntegration("i1", "v1", "vultr", "Lab", null, "admin", null, "9999", null, null, 60, 5, 3, "token rejected"), item)
        val r = api.sync("i1")
        assertEquals(CloudSyncReport(4, 1, 2, 1, listOf("db" to "no_address"), listOf("old")), r)
        assertTrue(r.hasDetails)
        assertFalse(CloudSyncReport(4, 1, 2).hasDetails)
        api.trust("i1", "ab12")
        api.delete("i1")
        assertEquals(listOf("GET ", "POST /i1/sync {}", """PATCH /i1 {"tls_fingerprint":"ab12"}""", "DELETE /i1"), asked)
    }
}
