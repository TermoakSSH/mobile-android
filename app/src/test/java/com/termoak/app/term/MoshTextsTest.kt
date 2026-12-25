package com.termoak.app.term

import com.termoak.app.R
import com.termoak.app.UiText
import com.termoak.app.uiText
import com.termoak.ffi.MoshProblem
import org.junit.Assert.assertEquals
import org.junit.Test

class MoshTextsTest {
    @Test
    fun saysWhyItIsSsh() {
        fun text(code: String, port: UInt? = null, detail: String? = null): UiText =
            MoshTexts.unavailable("web1", MoshProblem(code, port, detail))
        assertEquals(uiText(R.string.mosh_not_installed, "web1"), text("not_installed"))
        assertEquals(uiText(R.string.mosh_route, "web1"), text("route"))
        assertEquals(uiText(R.string.mosh_no_udp, "web1", "60001"), text("no_udp", port = 60001u))
        assertEquals(uiText(R.string.mosh_failed, "web1", "no locale"), text("failed", detail = "no locale"))
        // One of a later engine: at least that it did not work.
        assertEquals(uiText(R.string.mosh_failed, "web1", ""), text("other"))
    }

    @Test
    fun countsInMinutesWhenItIsLong() {
        assertEquals(uiText(R.string.mosh_silent, "12"), MoshTexts.silence(12))
        assertEquals(uiText(R.string.mosh_silent, "119"), MoshTexts.silence(119))
        assertEquals(uiText(R.string.mosh_silent_minutes, "2"), MoshTexts.silence(120))
    }
}
