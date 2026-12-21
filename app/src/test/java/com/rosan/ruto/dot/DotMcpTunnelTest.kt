package com.rosan.ruto.dot

import java.net.SocketTimeoutException
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class DotMcpTunnelTest {
    // No HTTPS traffic. Each poll waits for the test to advance the clock and provide a result.
    private class Poll(url: URL) : HttpsURLConnection(url) {
        val reply = CompletableFuture<Int>()
        override fun getResponseCode(): Int {
            val code = reply.get(5, TimeUnit.SECONDS)
            if (code == -1) throw SocketTimeoutException()
            return code
        }
        override fun disconnect() { reply.complete(204) }
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "test"
        override fun getServerCertificates(): Array<Certificate>? = null
        override fun getLocalCertificates(): Array<Certificate>? = null
    }

    private val now = AtomicLong()
    private val invalidations = AtomicInteger()
    private val polls = LinkedBlockingQueue<Poll>()
    private val tunnel = DotMcpTunnel { Poll(it).also(polls::add) }

    private fun share(minutes: Int) = DotSnapshotServer(
        { error("No local capture expected") }, null, null, null, minutes,
        null, null, null, null, null, null, null, null, now::get
    )

    private fun start(server: DotSnapshotServer) = tunnel.start(
        "tunnel_" + "a".repeat(32), "x".repeat(32), server::isActive,
        { _, _, _ -> error("Unexpected capture") }, { _, _ -> error("Unexpected observation") },
        { invalidations.incrementAndGet() }, { error("Unexpected nodes") },
        null, null, null, null, null, null, null, null
    )

    private fun poll() = checkNotNull(polls.poll(3, TimeUnit.SECONDS))

    private fun await(status: DotMcpTunnel.Status) = runBlocking {
        withTimeout(3_000) { tunnel.status.first { it == status } }
    }

    @Test fun lateStartAndRestartCannotExtendTheShare() {
        share(10).use { server ->
            now.set(TimeUnit.MINUTES.toNanos(8))
            assertTrue(start(server))
            poll().reply.complete(204)
            await(DotMcpTunnel.Status.READY)
            poll()
            tunnel.stop()
            assertTrue(server.isActive)
            assertEquals(120L, server.remainingSeconds())
            now.set(TimeUnit.MINUTES.toNanos(10) - 1)
            assertEquals(1L, server.remainingSeconds())
            assertTrue(start(server))
            val pending = poll()
            now.incrementAndGet()
            assertFalse(server.isActive)
            assertEquals(0L, server.remainingSeconds())
            pending.reply.complete(204)
            await(DotMcpTunnel.Status.OFF)
            assertFalse(start(server))
            assertTrue(polls.isEmpty())
            assertEquals(2, invalidations.get())
        }
    }

    @Test fun manualShareHasNoIndependentMcpCutoffAndStillStops() {
        share(0).use { server ->
            assertTrue(start(server))
            val pending = poll()
            now.set(TimeUnit.HOURS.toNanos(1))
            pending.reply.complete(204)
            await(DotMcpTunnel.Status.READY)
            poll()
            assertEquals(-1L, server.remainingSeconds())
            tunnel.stop()
            assertTrue(server.isActive)
            assertTrue(start(server))
            val afterReconnect = poll()
            server.close()
            afterReconnect.reply.complete(204)
            await(DotMcpTunnel.Status.OFF)
            assertFalse(start(server))
            assertEquals(2, invalidations.get())
        }
    }

    @Test fun timeoutRevokesTheFrameAndKeepsTheSameDeadline() {
        share(10).use { server ->
            assertTrue(start(server))
            poll().reply.complete(-1)
            await(DotMcpTunnel.Status.TIMED_OUT)
            assertTrue(tunnel.status.value.running)
            assertFalse(start(server))
            assertEquals(1, invalidations.get())
            now.set(TimeUnit.MINUTES.toNanos(10))
            await(DotMcpTunnel.Status.OFF)
            assertTrue(polls.isEmpty())
        }
    }

    @Test fun rejectedCredentialsStopOnlyTheTunnel() {
        share(0).use { server ->
            for (code in listOf(401, 403)) {
                assertTrue(start(server))
                poll().reply.complete(code)
                await(DotMcpTunnel.Status.ACCESS_DENIED)
                assertFalse(tunnel.status.value.running)
                assertTrue(server.isActive)
                assertTrue(polls.isEmpty())
            }
            assertEquals(2, invalidations.get())
        }
    }
}
