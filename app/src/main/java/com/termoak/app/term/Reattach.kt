package com.termoak.app.term

import com.termoak.app.data.ApiErrors
import com.termoak.ffi.TermoakException

/** When to attach again to a session of the server whose connection was lost. */
object Reattach {
    private val waits = listOf(800L, 1_500L, 3_000L, 5_000L, 8_000L, 12_000L)

    /** Wait before the attempt number [attempt] (from 1); `null`: enough, the person decides. */
    fun delayMs(attempt: Int): Long? = waits.getOrNull(attempt - 1)

    /** Whether the same attempt can work in a while: no network or a server that is starting, not a "no". */
    fun worthRetrying(e: Throwable): Boolean {
        val status = ApiErrors.of(e)?.status?.toInt() ?: 0
        if (status != 0) return status == 429 || status >= 500
        return e is TermoakException.Network || e is TermoakException.Connection || e is TermoakException.Io
    }
}
