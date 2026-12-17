package com.telemetrydeck.sdk

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.newFixedThreadPoolContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class PersistentSignalCacheTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var folder = TemporaryFolder()

    private fun makeSignal(type: String = "type", user: String = "user") =
        Signal(UUID.randomUUID(), type, user)

    @Test
    fun persistentSignalCache_starts_with_empty_queue() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())

        Assert.assertEquals(0, sut.count())
    }

    @Test
    fun oldListFormatPayloadCacheIsDroppedGracefully() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val cacheFile = File(cacheDir, "telemetrydeck.json")
        cacheFile.writeText(
            "[{\"receivedAt\":\"2025-01-15T09:30:00.000Z\",\"appID\":\"32cb6574-6732-4238-879f-582febeb6536\"," +
                "\"clientUser\":\"clientUser\",\"sessionID\":null,\"type\":\"type\",\"payload\":[\"platform:Android\"]}]"
        )

        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())

        Assert.assertEquals(0, sut.count())
    }

    @Test
    fun oldListFormatPayloadCacheIsOverwrittenOnResume() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val cacheFile = File(cacheDir, "telemetrydeck.json")
        cacheFile.writeText(
            "[{\"receivedAt\":\"2025-01-15T09:30:00.000Z\",\"appID\":\"32cb6574-6732-4238-879f-582febeb6536\"," +
                "\"clientUser\":\"clientUser\",\"sessionID\":null,\"type\":\"type\",\"payload\":[\"platform:Android\"]}]"
        )

        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())
        Assert.assertEquals(0, sut.count())

        sut.add(makeSignal("type", "user"))

        val signals = Json.decodeFromString<List<Signal>>(cacheFile.readText())
        Assert.assertEquals(1, signals.count())
        Assert.assertEquals("type", signals[0].type)
    }

    @Test
    fun typedPayloadSurvivesPersistAndRestore() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val payload = JsonObject(
            mapOf(
                "TelemetryDeck.Device.Screens.All.width" to JsonArray(listOf(JsonPrimitive(1080), JsonPrimitive(1920))),
                "TelemetryDeck.Device.Screens.All.count" to JsonPrimitive(2),
            )
        )
        val signal = Signal(
            appID = UUID.randomUUID(),
            type = "type",
            clientUser = "user",
            payload = payload,
        )
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())
        sut.add(signal)

        val restored = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())
        val signals = restored.empty()

        Assert.assertEquals(1, signals.count())
        val restoredPayload = signals[0].payload
        val width = restoredPayload.getValue("TelemetryDeck.Device.Screens.All.width").jsonArray
        Assert.assertEquals(listOf(1080, 1920), width.map { it.jsonPrimitive.int })
        val count = restoredPayload.getValue("TelemetryDeck.Device.Screens.All.count").jsonPrimitive
        Assert.assertEquals(2, count.int)
        Assert.assertFalse(count.isString)
    }

    @Test
    fun persistentSignalCache_creates_cache_file() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())

        val cacheFile = File(cacheDir, sut.cacheFileName)

        Assert.assertTrue(cacheFile.exists())

        val json = cacheFile.readText()
        val signals = Json.decodeFromString<List<Signal>>(json)
        Assert.assertEquals(0, signals.count())
    }

    @Test
    fun persistentSignalCache_new_signals_added_to_cache() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())
        sut.add(makeSignal("type", "user"))
        val cacheFile = File(cacheDir, sut.cacheFileName)

        val json = cacheFile.readText()
        val signals = Json.decodeFromString<List<Signal>>(json)
        Assert.assertEquals(1, signals.count())
        Assert.assertEquals("type", signals[0].type)
        Assert.assertEquals("user", signals[0].clientUser)
    }

    @Test
    fun persistentSignalCache_empty_clears_cache() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())
        sut.add(makeSignal())
        sut.empty()
        val cacheFile = File(cacheDir, sut.cacheFileName)

        val json = cacheFile.readText()
        val signals = Json.decodeFromString<List<Signal>>(json)
        Assert.assertEquals(0, signals.count())
    }

    @Test
    fun cacheLimit_evictsOldestOnOverflow() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, cacheLimit = 3, ioDispatcher = UnconfinedTestDispatcher())
        for (i in 1..5) {
            sut.add(makeSignal("type$i"))
        }

        Assert.assertEquals(3, sut.count())
        val cacheFile = File(cacheDir, sut.cacheFileName)
        val json = cacheFile.readText()
        val signals = Json.decodeFromString<List<Signal>>(json)
        Assert.assertEquals(3, signals.count())
        Assert.assertEquals("type3", signals[0].type)
        Assert.assertEquals("type4", signals[1].type)
        Assert.assertEquals("type5", signals[2].type)
    }

    @Test
    fun restoreTrimsToLimit() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val cacheFile = File(cacheDir, "telemetrydeck.json")
        val preexisting = (1..5).map { i -> makeSignal("type$i") }
        cacheFile.writeText(Json.encodeToString(preexisting))

        val sut = PersistentSignalCache(cacheDir, null, cacheLimit = 3, ioDispatcher = UnconfinedTestDispatcher())

        Assert.assertEquals(3, sut.count())
        val signals = sut.empty()
        Assert.assertEquals("type3", signals[0].type)
        Assert.assertEquals("type4", signals[1].type)
        Assert.assertEquals("type5", signals[2].type)
    }

    @Test
    fun defaultLimitIsTenThousand() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())
        for (i in 1..10_001) {
            sut.add(makeSignal("type$i"))
        }

        Assert.assertEquals(10_000, sut.count())
    }

    @DelicateCoroutinesApi
    @Test
    fun persistentSignalCache_allows_adding_signals_concurrently() = runBlocking {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())

        val scope = CoroutineScope(newFixedThreadPoolContext(4, "pool"))
        scope.launch {
            val coroutines = 1.rangeTo(100).map {
                launch {
                    for (i in 1..20) {
                        sut.add(makeSignal())
                    }
                }
            }
            coroutines.forEach { it.join() }
        }.join()

        Assert.assertEquals(2000, sut.count())
    }

    @Test
    fun addAll_appendsAllSignals() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())
        sut.addAll((1..5).map { makeSignal("type$it") })

        Assert.assertEquals(5, sut.count())
        val cacheFile = File(cacheDir, sut.cacheFileName)
        val onDisk = Json.decodeFromString<List<Signal>>(cacheFile.readText())
        Assert.assertEquals(5, onDisk.count())
    }

    @Test
    fun addAll_respectsCacheLimit() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, cacheLimit = 3, ioDispatcher = UnconfinedTestDispatcher())
        sut.addAll((1..7).map { makeSignal("type$it") })

        Assert.assertEquals(3, sut.count())
        val survivors = sut.empty()
        Assert.assertEquals("type5", survivors[0].type)
        Assert.assertEquals("type6", survivors[1].type)
        Assert.assertEquals("type7", survivors[2].type)
    }

    @Test
    fun addAll_acrossExistingQueue_evictsOldest() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, cacheLimit = 3, ioDispatcher = UnconfinedTestDispatcher())
        sut.add(makeSignal("a"))
        sut.add(makeSignal("b"))
        sut.addAll(listOf(makeSignal("c"), makeSignal("d"), makeSignal("e")))

        Assert.assertEquals(3, sut.count())
        val survivors = sut.empty()
        Assert.assertEquals("c", survivors[0].type)
        Assert.assertEquals("d", survivors[1].type)
        Assert.assertEquals("e", survivors[2].type)
    }

    @Test
    fun addAll_emptyListIsNoop() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())
        sut.add(makeSignal("existing"))
        sut.addAll(emptyList())

        Assert.assertEquals(1, sut.count())
        val signals = sut.empty()
        Assert.assertEquals("existing", signals[0].type)
    }

    @Test
    fun add_doesNotBlockCallerOnDisk() = runTest {
        val cacheDir = folder.newFolder()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = testDispatcher)

        sut.add(makeSignal("type"))

        val cacheFile = File(cacheDir, sut.cacheFileName)
        Assert.assertFalse("File must not exist before dispatcher runs", cacheFile.exists())

        advanceUntilIdle()

        Assert.assertTrue("File must exist after dispatcher runs", cacheFile.exists())
        val signals = Json.decodeFromString<List<Signal>>(cacheFile.readText())
        Assert.assertEquals(1, signals.count())
    }

    @Test
    fun rapid_adds_coalesce_to_single_write() = runTest {
        val cacheDir = folder.newFolder()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        var dispatchCount = 0

        val countingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatchCount++
                testDispatcher.dispatch(context, block)
            }
        }

        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = countingDispatcher)

        repeat(100) { i ->
            sut.add(makeSignal("type$i"))
        }

        advanceUntilIdle()

        val cacheFile = File(cacheDir, sut.cacheFileName)
        val signals = Json.decodeFromString<List<Signal>>(cacheFile.readText())
        Assert.assertEquals(100, signals.count())
        Assert.assertTrue(
            "Expected fewer than 10 dispatches for 100 adds, got $dispatchCount",
            dispatchCount < 10,
        )
    }

    @Test
    fun unreadable_cache_file_on_restore_does_not_throw() {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())
        val cacheFile = File(cacheDir, sut.cacheFileName)
        cacheFile.delete()
        cacheFile.mkdirs()

        val restored = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())

        Assert.assertEquals(0, restored.count())
    }

    @Test
    fun typed_payload_survives_restore() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())
        val signal = Signal(
            UUID.randomUUID(),
            "type",
            "user",
            mapOf("name" to "value", "count" to 3, "ratio" to 0.25, "enabled" to true, "tags" to listOf(1, 2))
        )
        sut.add(signal)

        val restored = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())

        val payload = restored.empty().single().payload
        Assert.assertEquals(signal.payload, payload)
        Assert.assertEquals(JsonPrimitive(3), payload["count"])
        Assert.assertEquals(JsonPrimitive(0.25), payload["ratio"])
        Assert.assertEquals(JsonPrimitive(true), payload["enabled"])
        Assert.assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))), payload["tags"])
        Assert.assertEquals(JsonPrimitive("value"), payload["name"])
    }

    @Test
    fun string_only_payload_from_earlier_version_is_restored() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val cacheFile = File(cacheDir, "telemetrydeck.json")
        cacheFile.writeText(
            "[{\"receivedAt\":\"2025-01-15T09:30:00.000Z\",\"appID\":\"32cb6574-6732-4238-879f-582febeb6536\"," +
                "\"clientUser\":\"clientUser\",\"sessionID\":null,\"type\":\"type\"," +
                "\"payload\":{\"TelemetryDeck.Device.platform\":\"Android\",\"count\":\"3\"},\"isTestMode\":\"false\"}]"
        )

        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())

        val payload = sut.empty().single().payload
        Assert.assertEquals(JsonPrimitive("Android"), payload["TelemetryDeck.Device.platform"])
        Assert.assertEquals(JsonPrimitive("3"), payload["count"])
    }

    @Test
    fun save_replaces_cache_file_instead_of_rewriting_it() = runTest(UnconfinedTestDispatcher()) {
        val cacheDir = folder.newFolder()
        val cacheFile = File(cacheDir, "telemetrydeck.json")
        val previous = (1..3).map { makeSignal("type$it") }
        cacheFile.writeText(Json.encodeToString(previous))

        cacheFile.inputStream().use { reader ->
            val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = UnconfinedTestDispatcher())
            sut.add(makeSignal("type4"))

            val seenByReader = Json.decodeFromString<List<Signal>>(reader.readBytes().decodeToString())
            Assert.assertEquals(listOf("type1", "type2", "type3"), seenByReader.map { it.type })
        }
        Assert.assertEquals(4, Json.decodeFromString<List<Signal>>(cacheFile.readText()).count())
    }

    @Test
    fun stopped_cache_rejects_new_signals_and_logs_an_error() {
        val cacheDir = folder.newFolder()
        val cacheFile = File(cacheDir, "telemetrydeck.json")
        val logger = mockk<DebugLogger>(relaxed = true)
        val io = StandardTestDispatcher()
        val sut = PersistentSignalCache(cacheDir, logger, ioDispatcher = io)
        sut.add(makeSignal("type1"))

        sut.stop()
        io.scheduler.advanceUntilIdle()
        sut.add(makeSignal("type2"))
        sut.addAll(listOf(makeSignal("type3")))

        Assert.assertEquals(1, sut.count())
        Assert.assertEquals(listOf("type1"), Json.decodeFromString<List<Signal>>(cacheFile.readText()).map { it.type })
        verify(exactly = 2) { logger.error(match { it.contains("stopped") }) }
    }

    private fun typesOnDisk(cacheFile: File) = Json.decodeFromString<List<Signal>>(cacheFile.readText()).map { it.type }

    @Test
    fun stop_returns_before_writing_a_large_cache() {
        val cacheDir = folder.newFolder()
        val cacheFile = File(cacheDir, "telemetrydeck.json")
        val io = StandardTestDispatcher()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = io)
        sut.addAll((1..10_000).map { makeSignal("type$it") })

        val written = sut.stop()

        Assert.assertTrue(written.isActive)
        Assert.assertFalse(cacheFile.exists())
        io.scheduler.advanceUntilIdle()
        Assert.assertTrue(written.isCompleted)
        Assert.assertEquals(0L, io.scheduler.currentTime)
        Assert.assertEquals(10_000, typesOnDisk(cacheFile).count())
    }

    @Test
    fun stop_writes_signals_at_once_and_again_with_those_re_enqueued_before_the_delivery_completes() {
        val cacheDir = folder.newFolder()
        val cacheFile = File(cacheDir, "telemetrydeck.json")
        val io = StandardTestDispatcher()
        val sut = PersistentSignalCache(cacheDir, null, ioDispatcher = io)
        sut.addAll(listOf(makeSignal("type1"), makeSignal("type2")))
        val batchInFlight = sut.empty()
        sut.add(makeSignal("type3"))
        val delivery = Job()

        val written = sut.stop(delivery)
        io.scheduler.advanceUntilIdle()

        Assert.assertTrue(written.isActive)
        Assert.assertEquals(listOf("type3"), typesOnDisk(cacheFile))

        sut.addAll(batchInFlight)
        delivery.complete()
        io.scheduler.advanceUntilIdle()
        sut.add(makeSignal("type4"))

        Assert.assertTrue(written.isCompleted)
        Assert.assertEquals(listOf("type3", "type1", "type2"), typesOnDisk(cacheFile))
        Assert.assertEquals(3, sut.count())
    }

    @Test
    fun cache_created_while_a_stopped_cache_is_written_restores_its_signals_once_written() {
        val cacheDir = folder.newFolder()
        val cacheFile = File(cacheDir, "telemetrydeck.json")
        val io = StandardTestDispatcher()
        val stopped = PersistentSignalCache(cacheDir, null, ioDispatcher = io)
        stopped.addAll(listOf(makeSignal("type1"), makeSignal("type2")))
        val batchInFlight = stopped.empty()
        stopped.add(makeSignal("type3"))
        val delivery = Job()
        stopped.stop(delivery)

        val restarted = PersistentSignalCache(cacheDir, null, ioDispatcher = StandardTestDispatcher(io.scheduler))
        restarted.add(makeSignal("type4"))
        io.scheduler.advanceUntilIdle()
        Assert.assertEquals(1, restarted.count())

        stopped.addAll(batchInFlight)
        delivery.complete()
        io.scheduler.advanceUntilIdle()

        Assert.assertEquals(listOf("type3", "type1", "type2", "type4"), typesOnDisk(cacheFile))
        Assert.assertEquals(listOf("type3", "type1", "type2", "type4"), restarted.empty().map { it.type })
    }

    @Test
    fun cache_created_while_a_stopped_cache_is_written_does_not_restore_a_delivered_batch() {
        val cacheDir = folder.newFolder()
        val io = StandardTestDispatcher()
        val stopped = PersistentSignalCache(cacheDir, null, ioDispatcher = io)
        stopped.addAll(listOf(makeSignal("type1"), makeSignal("type2")))
        stopped.empty()
        stopped.add(makeSignal("type3"))
        val delivery = Job()
        stopped.stop(delivery)

        val restarted = PersistentSignalCache(cacheDir, null, ioDispatcher = StandardTestDispatcher(io.scheduler))
        delivery.complete()
        io.scheduler.advanceUntilIdle()

        Assert.assertEquals(listOf("type3"), restarted.empty().map { it.type })
    }

    @Test
    fun leftover_temp_files_are_removed_on_start() {
        val cacheDir = folder.newFolder()
        val leftover = File(cacheDir, "telemetrydeck.json123.tmp")
        leftover.writeText("[")
        val unrelated = File(cacheDir, "other.tmp")
        unrelated.writeText("x")

        PersistentSignalCache(cacheDir, null, ioDispatcher = StandardTestDispatcher())

        Assert.assertFalse(leftover.exists())
        Assert.assertTrue(unrelated.exists())
    }
}
