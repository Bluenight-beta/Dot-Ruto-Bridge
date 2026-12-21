package com.rosan.ruto.dot

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DotImageReferenceTest {
    private val screen = DotScreen(5, "test-id", "test")
    private val seen = DotObservation(screen, 576, 1280, 1080, 2400, DotWindow(1, "app.test"))
    private val bytes = ByteArray(65_537) { it.toByte() }
    private val first = DotImageReference.compare(null, DotImageQuery(), seen, bytes, 1_000L)
    private val query = DotImageQuery(ifImageId = first.id)
    private fun compare(
        image: ByteArray = bytes, observation: DotObservation = seen, time: Long = 2_000L,
        request: DotImageQuery = query
    ) = DotImageReference.compare(first, request, observation, image, time)

    @Test fun explicitReferenceOnlyWithNoSlidingExpiry() {
        assertSame(first, compare(bytes.copyOf(), time = 30_999))
        assertNotSame(first, compare(time = 31_000))
        assertNotSame(first, compare(time = 999))
        assertNotSame(first, compare(request = DotImageQuery()))
        assertNotSame(first, compare(request = DotImageQuery(ifImageId = "image_" + "0".repeat(32))))
        assertNotSame(first, compare(request = DotImageQuery(true, first.id)))
    }

    @Test fun smallEditsEvenAtEdgesRequireNewImage() {
        for (i in listOf(0, 1, bytes.size / 2, bytes.lastIndex)) {
            val modified = bytes.copyOf()
            modified[i] = (modified[i].toInt() xor 1).toByte()
            assertNotSame(first, compare(modified))
        }
        assertNotSame(first, compare(bytes.copyOf(bytes.size - 1)))
        // No retained JPEG array to mutate.
        val copy = bytes.copyOf()
        bytes.fill(0)
        assertSame(first, compare(copy))
    }

    @Test fun neverMatchAcrossDisplaysSizesOrForeground() {
        for (other in listOf(
            seen.copy(screen = screen.copy()), seen.copy(screen = screen.copy(uniqueId = "replaced")),
            seen.copy(width = 575), seen.copy(height = 1279),
            seen.copy(sourceWidth = 1079), seen.copy(sourceHeight = 2399),
            seen.copy(window = null), seen.copy(window = DotWindow(2, "app.test")),
            seen.copy(window = DotWindow(1, "other.test"))
        )) assertNotSame(first, compare(observation = other))
    }

    @Test fun rejectsInvalidQueryAndActionCredentials() {
        assertTrue(DotImageQuery.parse("preview", null)!!.preview)
        assertFalse(DotImageQuery.parse("standard", null)!!.preview)
        assertEquals(first.id, DotImageQuery.parse(null, first.id)!!.ifImageId)
        for (bad in listOf("", true, 640, "native", "detail")) assertNull(DotImageQuery.parse(bad, null))
        for (bad in listOf("", 42, false, "x".repeat(38), first.id + "0", java.util.UUID.randomUUID().toString()))
            assertNull(DotImageQuery.parse(null, bad))
    }

    @Test fun comparingAfterInputDoesNotAuthorizeAnotherInput() = runBlocking {
        val state = DotShareState(screen, false, { true }, { 1_000L })
        try {
            state.submit {
                val token = state.record(seen, true, true, true, first)!!
                state.consume(token)
                assertSame(first, state.beginRemoteRead())
                assertNull(state.record(seen, true, false, true, compare()))
                for (bad in listOf(token, first.id)) {
                    try {
                        state.consume(bad)
                        error("Unexpected credential reuse")
                    } catch (e: DotFailure) {
                        assertEquals(DotReason.FRAME_INVALID, e.reason)
                    }
                }
            }
        } finally { state.close() }
    }

    @Test fun evenAReadWithoutAnImageReplyRetiresTheOldCredential() = runBlocking {
        val state = DotShareState(screen, false, { true }, { 1_000L })
        try {
            state.submit {
                val token = state.record(seen, true, true, true, first)!!
                assertSame(first, state.beginRemoteRead())
                assertNull(state.beginRemoteRead())
                try {
                    state.consume(token)
                    error("Stale token survived")
                } catch (e: DotFailure) {
                    assertEquals(DotReason.FRAME_INVALID, e.reason)
                }
            }
        } finally { state.close() }
    }

    @Test fun connectionAndControlBoundariesDiscardReference() = runBlocking {
        val state = DotShareState(screen, false, { true }, { 1_000L })
        fun remember() { state.record(seen, true, false, true, first) }
        try {
            state.submit {
                remember()
                state.disconnected()
                assertNull(state.beginRemoteRead())
                remember()
                state.invalidate()
                assertNull(state.beginRemoteRead())
                remember()
                state.requestHelp(screen, DotHelpReason.BLOCKED)
            }
            assertNull(state.beginRemoteRead())
            state.transfer(screen, state.control.value)
            state.transfer(screen, state.control.value)
            state.submit { remember() }
        } finally { state.close() }
        assertNull(state.beginRemoteRead())
    }
}
