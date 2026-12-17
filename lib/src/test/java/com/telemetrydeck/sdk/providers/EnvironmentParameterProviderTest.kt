package com.telemetrydeck.sdk.providers

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.telemetrydeck.sdk.TelemetryDeck
import com.telemetrydeck.sdk.TelemetryDeckSignalProcessor
import com.telemetrydeck.sdk.TelemetryManagerConfiguration
import com.telemetrydeck.sdk.buildDiscardingLaunchSignals
import io.mockk.mockk
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class EnvironmentParameterProviderTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @Test
    fun environmentMetadataProvider_sets_client_version() {
        val appID = "32CB6574-6732-4238-879F-582FEBEB6536"
        val config = TelemetryManagerConfiguration(appID, "test")
        val manager = TelemetryDeck.Builder().configuration(config).build(null)

        manager.signal("type", "clientUser", emptyMap())

        val queuedSignal = manager.cache?.empty()?.first()

        Assert.assertNotNull(queuedSignal)
        Assert.assertEquals(
            true,
            queuedSignal?.payload?.containsKey("TelemetryDeck.SDK.version")

        )
    }

    @Test
    fun environmentMetadataProvider_allows_properties_to_be_set_in_advance() {
        val appID = "32CB6574-6732-4238-879F-582FEBEB6536"
        val config = TelemetryManagerConfiguration(appID, "test")
        val manager = TelemetryDeck.Builder().configuration(config).buildDiscardingLaunchSignals(null)

        manager.signal("type", "clientUser", mapOf("telemetryClientVersion" to "my value"))

        val queuedSignal = manager.cache?.empty()?.first()

        Assert.assertNotNull(queuedSignal)
        Assert.assertEquals(
            "my value",
            queuedSignal?.payload?.get("telemetryClientVersion")?.jsonPrimitive?.content
        )
    }

    private fun buildType(ctx: Context?): Any? {
        val provider = EnvironmentParameterProvider()
        provider.register(ctx, mockk<TelemetryDeckSignalProcessor>(relaxed = true))
        return provider.enrich("type", null, emptyMap())["TelemetryDeck.SDK.buildType"]
    }

    @Test
    fun environmentMetadataProvider_reports_debug_build_type_of_a_debuggable_app() {
        val app = RuntimeEnvironment.getApplication()
        app.applicationInfo.flags = app.applicationInfo.flags or ApplicationInfo.FLAG_DEBUGGABLE

        Assert.assertEquals("debug", buildType(app))
    }

    @Test
    fun environmentMetadataProvider_reports_release_build_type_of_a_non_debuggable_app() {
        val app = RuntimeEnvironment.getApplication()
        app.applicationInfo.flags = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()

        Assert.assertEquals("release", buildType(app))
    }

    @Test
    fun environmentMetadataProvider_omits_build_type_without_a_context() {
        Assert.assertNull(buildType(null))
    }
}
