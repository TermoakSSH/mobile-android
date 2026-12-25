package com.termoak.app.term

import android.app.Application
import com.termoak.app.data.FakeApiErrors
import com.termoak.ffi.TermoakException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** When a lost session of the server is attached to again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReattachTest {
    @Before
    fun setUp() = FakeApiErrors.install()

    private fun server(status: Int) = TermoakException.Server(FakeApiErrors.with(status, "x", "y"))

    @Test
    fun waits() {
        val all = generateSequence(1) { it + 1 }.map(Reattach::delayMs).takeWhile { it != null }.map { it!! }.toList()
        assertEquals(all.sorted(), all)
        assertTrue(all.size in 4..10 && all.first() < 1_000)
        assertNull(Reattach.delayMs(all.size + 1))
    }

    @Test
    fun onlyWhenItCanWork() {
        assertTrue(Reattach.worthRetrying(TermoakException.Network("no route")))
        assertTrue(Reattach.worthRetrying(server(503)))
        assertTrue(Reattach.worthRetrying(server(429)))
        // The session ended, or it is not yours any more.
        assertFalse(Reattach.worthRetrying(server(404)))
        assertFalse(Reattach.worthRetrying(server(403)))
        assertFalse(Reattach.worthRetrying(TermoakException.SessionExpired("")))
    }
}
