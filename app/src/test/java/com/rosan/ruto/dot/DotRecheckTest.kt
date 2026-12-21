package com.rosan.ruto.dot

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DotRecheckTest {
    private val testDisplay = DotScreen(4, "sample", "test")
    private val seen = DotObservation(testDisplay, 576, 1280, 1080, 2400, DotWindow(8, "app.test"))
    private val image = DotImageReference.compare(null, DotImageQuery(), seen, byteArrayOf(42), 0)
    private val query = DotImageQuery(ifImageId = image.id)
    private val pixels = ByteArray(32) { it.toByte() }
    private var now = 0L

    private fun runSession(block: suspend DotShareState.() -> Unit) = runBlocking {
        val state = DotShareState(testDisplay, false, { true }, { now })
        try {
            state.submit { state.block() }
        } finally { state.close() }
    }

    private fun DotShareState.issue() = record(seen, true, true, true, image, pixels)!!

    private fun DotShareState.reject(token: String, reason: DotReason = DotReason.FRAME_INVALID) {
        try {
            consume(token)
            error("Unexpected action credential")
        } catch (e: DotFailure) {
            assertEquals(reason, e.reason)
        }
    }

    private fun DotShareState.checkAgain() {
        assertSame(image, beginRemoteRead(query))
        assertNull(record(seen, true, false, true, image, pixels.copyOf()))
    }

    @Test fun recheckKeepsOneUseButCannotRestoreSpentFrame() = runSession {
        val token = issue()
        repeat(3) { checkAgain() }
        assertTrue(canRecheck())
        assertSame(seen, consume(token))
        checkAgain()
        assertFalse(canRecheck())
        reject(token)
    }

    @Test fun noSlidingLifetime() = runSession {
        val token = issue()
        now = 29_999
        checkAgain()
        assertTrue(canRecheck())
        now++
        assertFalse(canRecheck())
        reject(token, DotReason.FRAME_EXPIRED)
    }

    @Test fun sameJpegAloneIsInsufficient() = runSession {
        val ordinary = record(seen, true, true, true, image)!!
        checkAgain()
        reject(ordinary)
        for (different in listOf(null, pixels.copyOf().apply { this[lastIndex] = 40 })) {
            val token = issue()
            beginRemoteRead(query)
            record(seen, true, false, true, image, different)
            assertFalse(canRecheck())
            checkAgain()
            reject(token)
        }
        val unknown = seen.copy(window = null)
        val token = record(unknown, true, true, true, image, pixels)!!
        assertFalse(canRecheck())
        beginRemoteRead(query)
        record(unknown, true, false, true, image, pixels)
        reject(token)
    }

    @Test fun changedScreenOrWindowAlwaysRevokes() = runSession {
        for (other in listOf(seen.copy(window = DotWindow(9, "app.test")),
            seen.copy(screen = testDisplay.copy()), seen.copy(sourceWidth = 1000))) {
            val token = issue()
            beginRemoteRead(query)
            record(other, true, false, true, image, pixels)
            reject(token)
        }
        val token = issue()
        beginRemoteRead(query)
        val changed = DotImageReference.compare(image, query, seen, byteArrayOf(43), 1)
        record(seen, true, false, true, changed, pixels)
        reject(token)
    }

    @Test fun interruptedReadOrConnectionCannotRestoreAuthority() = runSession {
        val interrupted = issue()
        beginRemoteRead(query)
        assertFalse(canRecheck())
        reject(interrupted)
        for (other in listOf(null, DotImageQuery(), DotImageQuery(true, image.id))) {
            val token = issue()
            beginRemoteRead(other)
            record(seen, true, false, true, image, pixels)
            reject(token)
        }
        val token = issue()
        requestHelp(testDisplay, DotHelpReason.DECISION)
        assertFalse(canRecheck())
        reject(token, DotReason.OBSERVE_REQUIRED)
    }

    @Test fun disconnectDuringCaptureCannotPublishAnOldImageOrIssueANewToken() = runSession {
        for (control in listOf(false, true)) {
            val token = issue()
            val current = deliveryCheck()
            beginRemoteRead(if (control) DotImageQuery() else query)
            disconnected()
            try {
                record(seen, true, control, true, image, pixels, current)
                error("Read crossed a disconnect")
            } catch (e: DotFailure) {
                assertEquals(DotReason.SESSION_CHANGED, e.reason)
            }
            assertFalse(current())
            assertFalse(canRecheck())
            assertNull(beginRemoteRead(query))
            reject(token, if (control) DotReason.FRAME_INVALID else DotReason.SESSION_CHANGED)
        }
    }

    @Test fun delayedReplyMustCheckTheOriginalFrameAgainWithoutEndingTheShare() = runSession {
        val token = issue()
        val current = deliveryCheck()
        val previous = beginRemoteRead(query)
        assertTrue(canRecheck(previous))
        record(seen, true, false, true, image, pixels, current)
        now = 29_999
        assertTrue(canRecheck(image))
        now++
        assertFalse(canRecheck(image))
        assertTrue(current())
        reject(token, DotReason.FRAME_EXPIRED)
        assertSame(seen, consume(issue()))
    }

    @Test fun fullPixelCoverageAndStripeCleanup() {
        val w = 576
        val h = 1280
        fun fingerprint(changed: Int): ByteArray {
            var scratch: IntArray? = null
            val result = DotPixelDigest.compute(w, h) { stripe, y, rows ->
                assertTrue(stripe.size <= 8192)
                scratch = stripe
                stripe.fill(0xff112233.toInt())
                val i = changed - y * w
                if (i in 0 until rows * w) stripe[i] = stripe[i] xor 1
            }
            assertTrue(scratch!!.all { it == 0 })
            return result
        }
        val original = fingerprint(-1)
        assertArrayEquals(original, fingerprint(-1))
        for (index in listOf(0, w * 14 - 1, w * 14, w * h - 1))
            assertFalse(original.contentEquals(fingerprint(index)))
    }
}
