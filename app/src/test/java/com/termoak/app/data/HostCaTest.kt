package com.termoak.app.data

import android.app.Application
import com.termoak.ffi.HttpMethod
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Host certificates and approvals by several people (0.8) without the interface. */
@RunWith(RobolectricTestRunner::class) // org.json is Android's.
@Config(sdk = [34], application = Application::class)
class HostCaTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val hostKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJ8g0fY0b8Zc6v3n1m2k4j5h6g7f8d9s0aPQRSTUVWXY root@web-1"

    private fun cert(before: Long, revoked: Boolean = false) = HostCert(7, "h1", listOf("web-1"), "SHA256:x", before, 0, revoked)

    @Test
    fun certificatesSayWhenToRenew() {
        assertEquals(HostCert.State.VALID, cert(now + 200 * day).state(now))
        assertEquals(HostCert.State.SOON, cert(now + 10 * day).state(now))
        assertEquals(HostCert.State.EXPIRED, cert(now).state(now))
        assertEquals(HostCert.State.REVOKED, cert(now + 200 * day, revoked = true).state(now))
    }

    @Test
    fun signingAsksWhatTheFormSays() {
        val b = HostCaRules.signBody(SignHow.INSTALL, "Web-1.example.com", "web-1 WEB-1.example.com, 10.0.0.5,web-1", 365, "ignored")
        assertEquals("""["web-1","10.0.0.5"]""", b.getJSONArray("principals").toString())
        assertTrue(b.getBoolean("install"))
        assertFalse(b.has("public_key"))
        val k = HostCaRules.signBody(SignHow.KEY, "h", "", 90, " $hostKey ")
        assertEquals(hostKey, k.getString("public_key"))
        assertFalse(k.getBoolean("install"))
        assertTrue(HostCaRules.hostKeyOk(hostKey))
        assertFalse(HostCaRules.hostKeyOk("nope"))
        assertEquals(2160, HostCaRules.overlapHours("2160"))
        assertNull(HostCaRules.overlapHours("2161"))
    }

    @Test
    fun theApiSpeaksToTheTeamOrToYou() = runTest {
        val calls = mutableListOf<String>()
        val api = HostCaApi { method, path, body ->
            calls += "$method $path ${body.orEmpty()}".trim()
            when {
                path.endsWith("/host-certificate") && method == HttpMethod.POST ->
                    """{"certificate":{"serial":9,"principals":["h"],"key_fingerprint":"SHA256:k","valid_before":5,"created_at":1},"script":"#!/bin/sh","installed":false,"install_error":"sudo: a password is required"}"""
                path.endsWith("/host-certificate") -> """{"available":true,"can_sign":false,"certificate":null}"""
                path.contains("/certificates") -> "[]"
                method == HttpMethod.DELETE -> "{}"
                else -> """{"ca":{"algorithm":"ssh-ed25519","fingerprint":"SHA256:ca","created_at":3},"previous":[{"status":"retiring","fingerprint":"SHA256:old","retire_at":8},{"status":"retired","fingerprint":"x"}],"known_hosts":["@cert-authority * ssh-ed25519 AAAA"],"certificates":2,"can_manage":true}"""
            }
        }
        val ca = api.authority("t1")
        assertTrue(ca.exists && ca.canManage)
        assertEquals(listOf("SHA256:old" to 8L), ca.previous)
        assertEquals(2, ca.certificates)
        api.rotate(null, 720)
        api.disable("t1", "Ops & co")
        api.certificates(null)
        val info = api.ofHost("h1")
        assertTrue(info.available && !info.canSign && info.certificate == null)
        val signed = api.sign("h1", JSONObject().put("install", true))
        assertEquals("sudo: a password is required", signed.installError)
        assertEquals(
            listOf(
                "GET /api/v1/teams/t1/ca/host", """POST /api/v1/me/ca/host/rotate {"overlap_hours":720}""",
                "DELETE /api/v1/teams/t1/ca/host?confirm=Ops+%26+co", "GET /api/v1/me/ca/host/certificates?limit=200",
                "GET /api/v1/hosts/h1/host-certificate", """POST /api/v1/hosts/h1/host-certificate {"install":true}""",
            ),
            calls,
        )
        assertFalse(HostCaApi.parseCa("""{"ca":null,"can_manage":true}""").exists)
    }

    @Test
    fun severalPeopleApprove() {
        val json = JSONObject(
            """{"type":"access_request","event":"updated","request":{"id":"r1","requester_id":"me","status":"pending","approvals_needed":2,
               "approvals":[{"user_id":"u2","name":"Ana","minutes":30,"created_at":1}]}}""",
        )
        val ev = AccessRules.eventOf(json)!!
        assertEquals(1, AccessRules.missingApprovals(ev.request))
        assertEquals("Ana", ev.request.approvals.single().name)
        assertEquals(AccessRules.Notice.UPDATED, AccessRules.noticeOf("me", ev))
        assertNull(AccessRules.noticeOf("someone-else", ev))
        // A server from before says nothing about it: one is enough.
        val old = AccessRules.requestOf(JSONObject("""{"id":"r2"}"""))!!
        assertEquals(1u, old.approvalsNeeded)

        assertNull(AccessRules.neededProblem("2", 0))
        assertNull(AccessRules.neededProblem("2", 2))
        assertEquals(AccessRules.NeededProblem.FEW_APPROVERS, AccessRules.neededProblem("3", 2))
        assertEquals(AccessRules.NeededProblem.NUMBER, AccessRules.neededProblem("11", 0))
        assertEquals(AccessRules.NeededProblem.NUMBER, AccessRules.neededProblem("", 0))
    }

    @Test
    fun featuresOfTheServer() {
        val info = """{"features":{"teams_security":{"roles_v2":true,"host_ca":true,"multi_approval":false,"policies":{}}}}"""
        assertEquals(setOf("roles_v2", "host_ca"), AccessBook.extrasOf(info))
        assertEquals(emptySet<String>(), AccessBook.extrasOf("""{"features":{}}"""))
    }
}
