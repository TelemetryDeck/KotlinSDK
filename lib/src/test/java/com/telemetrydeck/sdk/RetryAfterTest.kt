package com.telemetrydeck.sdk

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert
import org.junit.Test
import java.lang.ref.WeakReference
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RetryAfterTest {

    private val appID = "32CB6574-6732-4238-879F-582FEBEB6536"
    private val server = IngestServer()
    private var now = 1_700_000_000_000L

    @After
    fun tearDown() {
        server.close()
    }

    private fun buildManager(): TelemetryDeck {
        val manager = TelemetryDeck.Builder()
            .appID(appID)
            .namespace("test")
            .baseURL(server.url)
            .sendNewSessionBeganSignal(false)
            .inMemoryOnly(true)
            .build(null)
        manager.broadcastTimer?.stop()
        manager.broadcastTimer = TelemetryBroadcastTimer(
            manager = WeakReference(manager),
            debugLogger = WeakReference(manager.logger),
            transmitInterval = 10_000L,
            maxBackoffInterval = 300_000L,
            clock = { now },
        )
        manager.cache?.empty()
        manager.signal("Test.signal")
        return manager
    }

    private fun TelemetryDeck.cachedCount(): Int = cache?.count() ?: -1

    private fun retryAfterPausesFlushUntilElapsed(statusCode: Int) = runTest {
        server.statusCode = statusCode
        server.retryAfter = "5"
        val manager = buildManager()

        manager.flush()
        Assert.assertEquals(1, manager.cachedCount())
        Assert.assertEquals(1, server.requestCount.get())

        server.statusCode = 200
        server.retryAfter = null
        now += 4_900L
        manager.flush()
        Assert.assertEquals(1, manager.cachedCount())
        Assert.assertEquals(1, server.requestCount.get())

        now += 100L
        manager.flush()
        Assert.assertEquals(0, manager.cachedCount())
        Assert.assertEquals(2, server.requestCount.get())
    }

    @Test
    fun retryAfterPausesFlushUntilElapsedFor429() = retryAfterPausesFlushUntilElapsed(429)

    @Test
    fun retryAfterPausesFlushUntilElapsedFor503() = retryAfterPausesFlushUntilElapsed(503)

    @Test
    fun retryAfterExtendsTimerInterval() = runTest {
        server.statusCode = 503
        server.retryAfter = "120"
        val manager = buildManager()

        manager.flush()
        Assert.assertEquals(120_000L, manager.broadcastTimer?.nextInterval())

        now += 110_000L
        Assert.assertEquals(20_000L, manager.broadcastTimer?.nextInterval())
    }

    @Test
    fun retryAfterPauseIsBoundedWhenClockMovesBack() = runTest {
        server.statusCode = 503
        server.retryAfter = "5"
        val manager = buildManager()

        manager.flush()
        now -= 86_400_000L
        Assert.assertEquals(300_000L, manager.broadcastTimer?.nextInterval())

        server.statusCode = 200
        server.retryAfter = null
        now += 299_900L
        manager.flush()
        Assert.assertEquals(1, manager.cachedCount())
        Assert.assertEquals(1, server.requestCount.get())

        now += 100L
        manager.flush()
        Assert.assertEquals(0, manager.cachedCount())
        Assert.assertEquals(2, server.requestCount.get())
    }

    @Test
    fun retryAfterPausesDirectSend() = runTest {
        server.statusCode = 503
        server.retryAfter = "5"
        val manager = buildManager()
        manager.flush()

        server.statusCode = 200
        server.retryAfter = null
        val paused = manager.send("Test.direct")
        Assert.assertTrue(paused.exceptionOrNull() is TransmissionException.Paused)
        Assert.assertEquals(1, server.requestCount.get())

        now += 5_000L
        Assert.assertTrue(manager.send("Test.direct").isSuccess)
        Assert.assertEquals(2, server.requestCount.get())
    }

    @Test
    fun cancelledFlushPropagatesCancellationAndSendsBatchOnce() = runTest {
        val requestReceived = CountDownLatch(1)
        val hold = CountDownLatch(1)
        server.hold = hold
        server.onRequest = { requestReceived.countDown() }
        val manager = buildManager()

        val job = launch { manager.flush() }
        runCurrent()
        Assert.assertTrue(requestReceived.await(5, TimeUnit.SECONDS))
        job.cancelAndJoin()
        hold.countDown()
        manager.flush()

        Assert.assertTrue(job.isCancelled)
        Assert.assertEquals(0, manager.cachedCount())
        Assert.assertEquals(1, server.requestCount.get())
        Assert.assertEquals(0, manager.broadcastTimer?.currentBackoffFailures())
    }

    @Test
    fun retryAfterIgnoredWhenMissingOrInvalid() = runTest {
        for (header in listOf(null, "", "abc", "0", "-5", "1e400", "NaN", "Wed, 21 Oct 2015 07:28:00 GMT")) {
            server.statusCode = 503
            server.retryAfter = header
            val manager = buildManager()

            manager.flush()
            Assert.assertEquals("header=$header", 20_000L, manager.broadcastTimer?.nextInterval())

            server.statusCode = 200
            manager.flush()
            Assert.assertEquals("header=$header", 0, manager.cachedCount())
        }
    }

    @Test
    fun retryAfterIsBoundedByMaxBackoffInterval() = runTest {
        server.statusCode = 503
        server.retryAfter = "86400"
        val manager = buildManager()

        manager.flush()
        Assert.assertEquals(300_000L, manager.broadcastTimer?.nextInterval())

        server.statusCode = 200
        now += 300_000L
        manager.flush()
        Assert.assertEquals(0, manager.cachedCount())
    }

    @Test
    fun rejectedStatusCodesDropBatchAndResetBackoff() = runTest {
        for (statusCode in listOf(400, 401, 403, 404, 413, 422, 501, 505)) {
            server.statusCode = 503
            server.retryAfter = null
            val manager = buildManager()
            manager.flush()
            Assert.assertEquals(1, manager.broadcastTimer?.currentBackoffFailures())

            server.statusCode = statusCode
            server.retryAfter = "60"
            manager.flush()

            Assert.assertEquals("status=$statusCode", 0, manager.cachedCount())
            Assert.assertEquals("status=$statusCode", 0, manager.broadcastTimer?.currentBackoffFailures())
            Assert.assertEquals("status=$statusCode", 10_000L, manager.broadcastTimer?.nextInterval())
        }
    }

    @Test
    fun retryableStatusCodesReenqueueBatch() = runTest {
        for (statusCode in listOf(301, 408, 429, 500, 502, 503, 504)) {
            server.statusCode = statusCode
            server.retryAfter = null
            val manager = buildManager()

            manager.flush()

            Assert.assertEquals("status=$statusCode", 1, manager.cachedCount())
            Assert.assertEquals("status=$statusCode", 1, manager.broadcastTimer?.currentBackoffFailures())
        }
    }

    @Test
    fun successfulStatusSendsBatch() = runTest {
        server.statusCode = 202
        val manager = buildManager()

        manager.flush()

        Assert.assertEquals(0, manager.cachedCount())
        Assert.assertEquals(1, server.requestCount.get())
    }

    private class IngestServer : AutoCloseable {
        @Volatile
        var statusCode = 200

        @Volatile
        var retryAfter: String? = null

        @Volatile
        var hold: CountDownLatch? = null

        @Volatile
        var onRequest: () -> Unit = {}
        val requestCount = AtomicInteger(0)

        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.requestBody.use { it.readBytes() }
                requestCount.incrementAndGet()
                onRequest()
                hold?.await(5, TimeUnit.SECONDS)
                retryAfter?.let { exchange.responseHeaders.add("Retry-After", it) }
                exchange.sendResponseHeaders(statusCode, -1)
                exchange.close()
            }
            start()
        }

        val url: URL
            get() = URL("http://127.0.0.1:${server.address.port}")

        override fun close() {
            hold?.countDown()
            server.stop(0)
        }
    }
}
