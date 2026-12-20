package com.termoak.app.data

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ZerotierNetworksTest {
    @Test
    fun `zerotier problem validates network id, central url and api token`() {
        assertNull(Networks.zerotierProblem("8056c2e21c000001", null, null))
        assertNull(Networks.zerotierProblem("8056C2E21C000001", "https://zt.example.com/controller", "tok-123"))
        assertEquals(ZtProblem.NETWORK_ID, Networks.zerotierProblem("short", null, null))
        assertEquals(ZtProblem.NETWORK_ID, Networks.zerotierProblem("8056c2e21c00000g", null, null))
        assertEquals(ZtProblem.CENTRAL_URL, Networks.zerotierProblem("8056c2e21c000001", "ftp://zt.local", null))
        assertEquals(ZtProblem.CENTRAL_URL, Networks.zerotierProblem("8056c2e21c000001", "https://u:p@zt.local", null))
        assertEquals(ZtProblem.API_TOKEN, Networks.zerotierProblem("8056c2e21c000001", null, "token with space"))
    }

    @Test
    fun `zerotier body builds create, keep, set and clear secret payloads`() {
        val created = JSONObject(
            Networks.zerotierBody(
                base = null,
                vaultId = "v1",
                name = "Office ZT",
                description = "Lab",
                zt = ZtConfig("8056C2E21C000001", "https://zt.example.com/"),
                secret = SecretChange.Set("my-tok"),
            ),
        )
        assertEquals("zerotier", created.getString("kind"))
        assertEquals("v1", created.getString("vault_id"))
        assertEquals("8056c2e21c000001", created.getJSONObject("zerotier").getString("network_id"))
        assertEquals("https://zt.example.com", created.getJSONObject("zerotier").getString("central_url"))
        assertEquals("my-tok", created.getJSONObject("secret").getString("api_token"))

        val cleared = JSONObject(
            Networks.zerotierBody(
                base = created.toString(),
                vaultId = null,
                name = "Office ZT",
                description = "",
                zt = ZtConfig("8056c2e21c000001", null),
                secret = SecretChange.Clear,
            ),
        )
        assertTrue(cleared.isNull("secret"))
    }

    @Test
    fun `zerotier item parsing and summary work`() {
        val json = """
            {"id":"n1","name":"Corp","kind":"zerotier","description":"","vault_id":"v1","has_secret":true,
             "zerotier":{"network_id":"8056c2e21c000001","central_url":"https://zt.example.com"}}
        """.trimIndent()
        val item = Networks.network(JSONObject(json))
        assertTrue(item.isZerotier)
        assertEquals("8056c2e21c000001", item.zerotier?.networkId)
        assertEquals("https://zt.example.com", item.zerotier?.centralUrl)

        val st = NetStatus(state = "up", tailnet = "CorpZT", nodeAddresses = listOf("10.147.20.5/24"), nodeId = "a1b2c3d4e5")
        assertEquals(NetState.UP, Networks.state(st, Networks.ZEROTIER))
        assertEquals("CorpZT · 10.147.20.5/24", Networks.zerotierSummary(st))
        assertNotNull(Networks.zerotierErrorText("network_dial_failed", """{"netd_code":"needs_auth"}""", "", "Corp"))
    }
}
