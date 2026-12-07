package com.telemetrydeck.sdk

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.telemetrydeck.sdk.providers.DurationSignalTrackerProvider
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import java.net.URL

class SignalValidationTest {

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val errors = mutableListOf<String>()
    private val recordingLogger = object : DebugLogger {
        override fun error(message: String) {
            errors.add(message)
        }

        override fun debug(message: String) {}
        override fun configure(enabled: Boolean) {}
    }

    private val manager = TelemetryDeck(
        configuration = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test"),
        providers = emptyList()
    ).also {
        it.cache = MemorySignalCache()
        it.logger = recordingLogger
    }

    @Test
    fun signalWithTelemetryDeckPrefixLogsError() {
        manager.signal("TelemetryDeck.Custom.thing")

        Assert.assertEquals(listOf("Signal name 'TelemetryDeck.Custom.thing' uses reserved prefix 'TelemetryDeck.'"), errors)
    }

    @Test
    fun digaSignalsWithTelemetryDeckPrefixLogNoError() {
        manager.signal("TelemetryDeck.DIGA.Treatment.started")
        manager.signal("TelemetryDeck.DiGA.Treatment.finished")
        manager.signal("telemetrydeck.diga.x")

        Assert.assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun digaExemptionRequiresTheTrailingDot() {
        manager.signal("TelemetryDeck.DiGA")
        manager.signal("TelemetryDeck.DiGAx")
        manager.signal("TelemetryDeck.Foo.bar")

        Assert.assertEquals(3, errors.size)
        Assert.assertTrue(errors.all { it.contains("uses reserved prefix") })
    }

    @Test
    fun digaParameterKeyWithTelemetryDeckPrefixStillLogsError() {
        manager.signal("TelemetryDeck.DIGA.Treatment.started", mapOf("TelemetryDeck.DIGA.x" to "1"))

        Assert.assertEquals(listOf("Parameter key 'TelemetryDeck.DIGA.x' uses reserved prefix 'TelemetryDeck.'"), errors)
    }

    @Test
    fun reservedNamesAndKeysLogErrors() {
        manager.signal("platform", mapOf("appVersion" to "1", "receivedAt" to "x", "ISTESTMODE" to "y"))

        Assert.assertEquals(
            listOf(
                "Signal name 'platform' is a reserved name",
                "Parameter key 'appVersion' is a reserved name",
                "Parameter key 'receivedAt' is a reserved name",
                "Parameter key 'ISTESTMODE' is a reserved name",
            ),
            errors
        )
    }

    @Test
    fun parameterWithTelemetryDeckPrefixLogsError() {
        manager.signal("MyApp.event", mapOf("TelemetryDeck.foo" to "1"))

        Assert.assertEquals(listOf("Parameter key 'TelemetryDeck.foo' uses reserved prefix 'TelemetryDeck.'"), errors)
    }

    @Test
    fun nameAndParameterWithCharactersTheIngestAPIRejectsLogError() {
        manager.signal("Login Clicked", mapOf("Purchase Type" to "1"))

        Assert.assertEquals(
            listOf(
                "Signal name 'Login Clicked' may only contain letters, digits, '.', '_' and '-'",
                "Parameter key 'Purchase Type' may only contain letters, digits, '.', '_' and '-'",
            ),
            errors
        )
    }

    @Test
    fun validSignalAndParametersPassWithoutLogging() {
        manager.signal("MyApp.event", mapOf("myKey" to "1"))
        manager.signal("MyApp.event", customUserID = "user", params = mapOf("myKey" to "1"))

        Assert.assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun sdkSignalsSkipReservedPrefixValidationButNotReservedKeys() {
        manager.processSignal("TelemetryDeck.Session.started", mapOf("TelemetryDeck.Activation.featureName" to "x"))
        manager.coreFeatureUsed("search")
        Assert.assertEquals(emptyList<String>(), errors)

        manager.processSignal("platform", mapOf("appVersion" to "1"))
        manager.coreFeatureUsed("search", params = mapOf("isTestMode" to "1"))
        Assert.assertEquals(
            listOf(
                "Signal name 'platform' is a reserved name",
                "Parameter key 'appVersion' is a reserved name",
                "Parameter key 'isTestMode' is a reserved name",
            ),
            errors
        )
    }

    @Test
    fun durationSignalWithItsSdkParameterLogsNoError() {
        val durationTracker = DurationSignalTrackerProvider()
        val sut = TelemetryDeck(
            configuration = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test"),
            providers = listOf(durationTracker)
        ).also {
            it.cache = MemorySignalCache()
            it.logger = recordingLogger
        }
        durationTracker.register(null, sut)

        sut.startDurationSignal("wizard")
        sut.stopAndSendDurationSignal("wizard", mapOf("step" to "1"))
        durationTracker.stop()

        Assert.assertEquals(emptyList<String>(), errors)
        Assert.assertEquals("wizard", sut.cache?.empty()?.single()?.type)
    }

    @Test
    fun immediatelySentSignalIsValidated() = runTest {
        val sentSignals = mutableListOf<Signal>()
        manager.telemetryClientFactory = object : TelemetryApiClientFactory {
            override fun create(apiBaseURL: URL, showDebugLogs: Boolean, namespace: String, logger: DebugLogger?) =
                object : TelemetryApiClient {
                    override suspend fun send(signals: List<Signal>) {
                        sentSignals.addAll(signals)
                    }

                    override fun getServiceUrl(): URL = apiBaseURL
                }
        }

        manager.send("TelemetryDeck.Custom.thing", additionalPayload = mapOf("platform" to "1"))

        Assert.assertEquals(
            listOf(
                "Signal name 'TelemetryDeck.Custom.thing' uses reserved prefix 'TelemetryDeck.'",
                "Parameter key 'platform' is a reserved name",
            ),
            errors
        )
        Assert.assertEquals("TelemetryDeck.Custom.thing", sentSignals.single().type)
    }

    @Test
    fun validationDoesNotFilterSignal() {
        manager.signal("TelemetryDeck.Invalid", mapOf("TelemetryDeck.bad" to "1", "platform" to "2"))

        Assert.assertEquals(3, errors.size)
        val signal = manager.cache?.empty()?.single()
        Assert.assertEquals("TelemetryDeck.Invalid", signal?.type)
        Assert.assertEquals("1", signal?.payload?.get("TelemetryDeck.bad")?.jsonPrimitive?.content)
        Assert.assertEquals("2", signal?.payload?.get("platform")?.jsonPrimitive?.content)
    }
}
