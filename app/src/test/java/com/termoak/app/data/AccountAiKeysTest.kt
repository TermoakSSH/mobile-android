package com.termoak.app.data

import android.app.Application
import com.termoak.ffi.TermoakException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The per-account AI keys: paths, bodies and replies, as the engine sends and reads them. */
@RunWith(RobolectricTestRunner::class) // org.json is the Android one.
@Config(sdk = [34], application = Application::class)
class AccountAiKeysTest {
    @Test
    fun paths() {
        assertEquals("/api/v1/me/ai/keys/claude", AccountAiKeys.path(" claude "))
        assertEquals("/api/v1/me/ai/keys/opencode-api", AccountAiKeys.path("opencode-api"))
        listOf("", "a/b", "a b", "ñ", "x".repeat(65)).forEach { bad ->
            assertTrue(runCatching { AccountAiKeys.path(bad) }.exceptionOrNull() is TermoakException.Invalid)
        }
    }

    @Test
    fun bodies() {
        val onlyModel = JSONObject(AccountAiKeys.setBody(null, " gpt-5 "))
        assertEquals("gpt-5", onlyModel.getString("model"))
        assertFalse(onlyModel.has("key"))
        val keyAndDefault = JSONObject(AccountAiKeys.setBody(" sk-1 ", " "))
        assertEquals("sk-1", keyAndDefault.getString("key"))
        assertTrue(keyAndDefault.isNull("model"))
        assertFalse(keyAndDefault.has("base_url"))
        val custom = JSONObject(AccountAiKeys.setBody("", "llama3.3", " https://ollama.example/v1 "))
        assertEquals("", custom.getString("key"))
        assertEquals("llama3.3", custom.getString("model"))
        assertEquals("https://ollama.example/v1", custom.getString("base_url"))
        assertTrue(JSONObject(AccountAiKeys.testBody(" ")).isNull("key"))
        val testCustom = JSONObject(AccountAiKeys.testBody("sk", "https://api.example/v1"))
        assertEquals("sk", testCustom.getString("key"))
        assertEquals("https://api.example/v1", testCustom.getString("base_url"))
        val msg = JSONObject(AccountAiKeys.messageBody("hi", "gemini::gemini-2.5-flash", "high"))
        assertEquals("hi", msg.getString("text"))
        assertEquals("gemini::gemini-2.5-flash", msg.getString("provider"))
        assertEquals("high", msg.getString("effort"))
        val msgReset = JSONObject(AccountAiKeys.messageBody("hi", null, null))
        assertEquals("", msgReset.getString("provider"))
        assertEquals("", msgReset.getString("effort"))
        val retry = JSONObject(AccountAiKeys.retryBody("deepseek::deepseek-reasoner", "high"))
        assertEquals("deepseek::deepseek-reasoner", retry.getString("provider"))
        assertEquals("high", retry.getString("effort"))
    }

    @Test
    fun replies() {
        val saved = AccountAiKeys.parseSavedKeys(
            """[{"provider":"claude","label":"Claude","model":null,"hint":"abcd","created_at":1,"updated_at":2},
               {"provider":"custom","label":"Custom","model":"llama3","hint":"","base_url":"https://ollama.example/v1"}]""",
        )
        assertEquals(listOf("claude", "custom"), saved.map { it.info.provider })
        assertNull(saved[0].info.model)
        assertNull(saved[0].baseUrl)
        assertEquals("llama3", saved[1].info.model)
        assertEquals("https://ollama.example/v1", saved[1].baseUrl)
        assertEquals(2L, saved[0].info.updatedAt)
        assertEquals(1, AccountAiKeys.parseKeys("""{"keys":[{"provider":"claude"}]}""").size)

        val ok = AccountAiKeys.parseTest("""{"ok":true}""")
        assertTrue(ok.ok)
        assertNull(ok.status)
        val rejected = AccountAiKeys.parseTest("""{"ok":false,"error":"bad key","status":401}""")
        assertFalse(rejected.ok)
        assertEquals("bad key", rejected.error)
        assertEquals(401.toUShort(), rejected.status)
    }
}
