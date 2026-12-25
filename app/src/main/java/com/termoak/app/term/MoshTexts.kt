package com.termoak.app.term

import com.termoak.app.R
import com.termoak.app.UiText
import com.termoak.app.uiText
import com.termoak.ffi.MoshProblem

/** Texts of Mosh terminals (0.8). Pure (JVM tests). */
object MoshTexts {
    /** Why the terminal of [host], set to use Mosh, was opened over SSH. */
    fun unavailable(host: String, why: MoshProblem): UiText = when (why.code) {
        "not_installed" -> uiText(R.string.mosh_not_installed, host)
        "route" -> uiText(R.string.mosh_route, host)
        "no_udp" -> uiText(R.string.mosh_no_udp, host, why.port?.toString().orEmpty())
        else -> uiText(R.string.mosh_failed, host, why.detail.orEmpty())
    }

    /** "No answer for 12 s"; in minutes from two on. */
    fun silence(secs: Int): UiText =
        if (secs < 120) uiText(R.string.mosh_silent, secs.toString()) else uiText(R.string.mosh_silent_minutes, (secs / 60).toString())
}
