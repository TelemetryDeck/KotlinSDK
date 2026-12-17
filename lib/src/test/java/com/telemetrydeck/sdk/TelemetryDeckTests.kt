package com.telemetrydeck.sdk

import android.content.Context
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.telemetrydeck.sdk.providers.DefaultParameterProvider
import com.telemetrydeck.sdk.providers.DefaultPrefixProvider
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

class TelemetryDeckTests {


    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()


    @Test
    fun telemetryDeck_applies_custom_salt() {
        val appID = "32CB6574-6732-4238-879F-582FEBEB6536"
        val config = TelemetryManagerConfiguration(appID, "test")
        config.salt = "my salt"
        val manager = TelemetryDeck.Builder().configuration(config).buildDiscardingLaunchSignals(null)
        manager.signal("type", "clientUser", emptyMap())
        val queuedSignal = manager.cache?.empty()?.first()
        Assert.assertEquals(
            "9a68a3790deb1db66f80855b8e7c5a97df8002ef90d3039f9e16c94cfbd11d99",
            queuedSignal?.clientUser
        )
    }

    @Test
    fun telemetryDeck_builder_set_configuration() {
        val appID = "32CB6574-6732-4238-879F-582FEBEB6536"
        val config = TelemetryManagerConfiguration(appID, "test")
        config.defaultUser = "user"
        config.salt = "salt"

        val sut = TelemetryDeck.Builder()

        val result = sut.configuration(config).build(null)

        Assert.assertEquals(UUID.fromString(appID), result.configuration.telemetryAppID)
        Assert.assertEquals(URL("https://nom.telemetrydeck.com"), result.configuration.apiBaseURL)
        Assert.assertEquals("user", result.configuration.defaultUser)
        Assert.assertEquals(config.showDebugLogs, result.configuration.showDebugLogs)
        Assert.assertEquals(config.testMode, result.configuration.testMode)
        Assert.assertEquals(config.salt, result.configuration.salt)
    }

    @Test
    fun telemetryDeck_builder_set_app_ID() {
        val appID = "32CB6574-6732-4238-879F-582FEBEB6536"
        val sut = TelemetryDeck.Builder()

        val result = sut.appID(appID).namespace("test").build(null)

        Assert.assertEquals(UUID.fromString(appID), result.configuration.telemetryAppID)
        Assert.assertEquals(URL("https://nom.telemetrydeck.com"), result.configuration.apiBaseURL)
        Assert.assertEquals(null, result.configuration.defaultUser)
    }

    @Test
    fun telemetryDeck_builder_set_baseURL_From_String() {
        val sut = TelemetryDeck.Builder()
        val result =
            sut.appID("32CB6574-6732-4238-879F-582FEBEB6536").namespace("test")
                .baseURL("https://telemetrydeck.com")
                .build(null)
        Assert.assertEquals(URL("https://telemetrydeck.com"), result.configuration.apiBaseURL)
    }

    @Test
    fun telemetryDeck_builder_set_baseURL_FromUrl() {
        val sut = TelemetryDeck.Builder()
        val result =
            sut.appID("32CB6574-6732-4238-879F-582FEBEB6536").namespace("test")
                .baseURL(URL("https://telemetrydeck.com"))
                .build(null)
        Assert.assertEquals(URL("https://telemetrydeck.com"), result.configuration.apiBaseURL)
    }

    @Test
    fun telemetryDeck_builder_set_testMode() {
        val sut = TelemetryDeck.Builder()
        val result = sut
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .testMode(true)
            .build(null)
        Assert.assertEquals(true, result.configuration.testMode)
    }

    @Test
    fun telemetryDeck_builder_testMode_off_by_default() {
        val sut = TelemetryDeck.Builder()
        val result = sut
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .build(null)
        Assert.assertEquals(false, result.configuration.testMode)
    }

    @Test
    fun telemetryDeck_builder_set_defaultUser() {
        val sut = TelemetryDeck.Builder()
        val result =
            sut.appID("32CB6574-6732-4238-879F-582FEBEB6536").namespace("test")
                .defaultUser("Dear Person")
                .build(null)
        Assert.assertEquals("Dear Person", result.configuration.defaultUser)
    }

    @Test
    fun telemetryDeck_builder_set_salt() {
        val sut = TelemetryDeck.Builder()
        val result =
            sut.appID("32CB6574-6732-4238-879F-582FEBEB6536").namespace("test")
                .salt("salty")
                .build(null)
        Assert.assertEquals("salty", result.configuration.salt)
    }

    @Test
    fun telemetryDeck_builder_set_namespace() {
        val sut = TelemetryDeck.Builder()
        val result =
            sut.appID("32CB6574-6732-4238-879F-582FEBEB6536")
                .namespace("acme")
                .build(null)
        Assert.assertEquals("acme", result.configuration.namespace)
    }

    @Test
    fun telemetryDeck_builder_set_showDebugLogs() {
        val sut = TelemetryDeck.Builder()
        val result =
            sut
                .appID("32CB6574-6732-4238-879F-582FEBEB6536")
                .namespace("test")
                .showDebugLogs(true)
                .build(null)
        Assert.assertEquals(true, result.configuration.showDebugLogs)
    }

    @Test
    fun telemetryDeck_builder_installs_default_logger_with_logging_disabled() {
        val sut = TelemetryDeck.Builder()
        val result = sut
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .build(null)
        Assert.assertNotNull(result.logger)
        Assert.assertFalse(result.configuration.showDebugLogs)
    }

    @Test
    fun telemetryDeck_newDefaultUser_changes_defaultUser() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .defaultUser("user1")
            .build(null)
        sut.newDefaultUser("user2")
        Assert.assertEquals("user2", sut.configuration.defaultUser)
    }

    @Test
    fun telemetryDeck_testMode_on_added_to_signals() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .testMode(true)
            .build(null)
        sut.signal("type")

        Assert.assertEquals("true", sut.cache?.empty()?.get(0)?.isTestMode)
    }

    @Test
    fun telemetryDeck_testMode_off_added_to_signals() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .testMode(false)
            .build(null)
        sut.signal("type")

        Assert.assertEquals("false", sut.cache?.empty()?.get(0)?.isTestMode)
    }

    @Test
    fun telemetryDeck_sends_userAcquired() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.acquiredUser("channel 1")

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNotNull(signal)
        Assert.assertEquals("TelemetryDeck.Acquisition.userAcquired", signal?.type)
        Assert.assertEquals("channel 1", signal?.payload?.get("TelemetryDeck.Acquisition.channel")?.jsonPrimitive?.content)
    }

    @Test
    fun telemetryDeck_sends_leadStarted() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.leadStarted("lead 1")

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNotNull(signal)
        Assert.assertEquals("TelemetryDeck.Acquisition.leadStarted", signal?.type)
        Assert.assertEquals("lead 1", signal?.payload?.get("TelemetryDeck.Acquisition.leadID")?.jsonPrimitive?.content)
    }

    @Test
    fun telemetryDeck_sends_leadConverted() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.leadConverted("lead 1")

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNotNull(signal)
        Assert.assertEquals("TelemetryDeck.Acquisition.leadConverted", signal?.type)
        Assert.assertEquals("lead 1", signal?.payload?.get("TelemetryDeck.Acquisition.leadID")?.jsonPrimitive?.content)
    }

    @Test
    fun telemetryDeck_coreFeatureUsed_sends_featureName() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.coreFeatureUsed("feature 1")

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNotNull(signal)
        Assert.assertEquals("TelemetryDeck.Activation.coreFeatureUsed", signal?.type)
        Assert.assertEquals(
            "feature 1",
            signal?.payload?.get("TelemetryDeck.Activation.featureName")?.jsonPrimitive?.content)
    }

    @Test
    fun telemetryDeck_onboardingCompleted_sends_onboardingCompleted() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.onboardingCompleted()

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNotNull(signal)
        Assert.assertEquals("TelemetryDeck.Activation.onboardingCompleted", signal?.type)
    }

    @Test
    fun telemetryDeck_paywallShown_sends_signal_with_reason() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.paywallShown("trial_ended")

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNotNull(signal)
        Assert.assertEquals("TelemetryDeck.Revenue.paywallShown", signal?.type)
        Assert.assertEquals(
            "trial_ended",
            signal?.payload?.get("TelemetryDeck.Revenue.paywallShowReason")?.jsonPrimitive?.content
        )
    }

    @Test
    fun telemetryDeck_addProvider_appends_after_default_providers() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .addProvider(TestTelemetryDeckProvider())
            .build(null)
        sut.signal("type")

        Assert.assertEquals(6 + 1, sut.providers.count()) // default ones + the one added in the test
        Assert.assertTrue(sut.providers.last() is TestTelemetryDeckProvider)
    }

    @Test
    fun telemetryDeck_addProvider_custom_provider_is_registered() {
        val provider = TestTelemetryDeckProvider()
        Assert.assertFalse(provider.registered)

        val builder = TelemetryDeck.Builder()
        builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .addProvider(provider)
            .build(null)

        Assert.assertTrue(provider.registered)
    }

    @Test
    fun telemetryDeck_navigate_source_destination_sets_default_parameters() {
        val config = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test")
        val manager = TelemetryDeck.Builder().configuration(config).buildDiscardingLaunchSignals(null)

        manager.navigate("source", "destination")

        val queuedSignal = manager.cache?.empty()?.first()

        Assert.assertNotNull(queuedSignal)

        // validate the signal type
        Assert.assertEquals(queuedSignal?.type, "TelemetryDeck.Navigation.pathChanged")

        // validate the navigation status payload
        // https://github.com/TelemetryDeck/KotlinSDK/issues/28
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.schemaVersion")?.jsonPrimitive?.content,
            "1"
        )
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.identifier")?.jsonPrimitive?.content,
            "source -> destination"
        )
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.sourcePath")?.jsonPrimitive?.content,
            "source"
        )
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.destinationPath")?.jsonPrimitive?.content,
            "destination"
        )
    }

    @Test
    fun telemetryDeck_navigate_source_destination_sets_clientUser() {
        val config = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test")
        config.defaultUser = "user"
        val manager = TelemetryDeck.Builder().configuration(config).buildDiscardingLaunchSignals(null)

        manager.navigate("source", "destination", "clientUser")

        val queuedSignal = manager.cache?.empty()?.first()

        Assert.assertNotNull(queuedSignal)

        // validate that the provided user was used and not default
        Assert.assertEquals(
            queuedSignal?.clientUser,
            "6721870580401922549fe8fdb09a064dba5b8792fa018d3bd9ffa90fe37a0149"
        )
    }

    @Test
    fun telemetryDeck_navigate_source_destination_uses_default_user() {
        val config = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test")
        config.defaultUser = "clientUser"
        val manager = TelemetryDeck.Builder().configuration(config).build(null)

        manager.navigate("source", "destination")

        val queuedSignal = manager.cache?.empty()?.first()

        Assert.assertNotNull(queuedSignal)

        // validate that the default user was used
        Assert.assertEquals(
            queuedSignal?.clientUser,
            "6721870580401922549fe8fdb09a064dba5b8792fa018d3bd9ffa90fe37a0149"
        )
    }

    @Test
    fun telemetryDeck_navigate_destination_no_previous_source() {
        val config = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test")
        val manager = TelemetryDeck.Builder().configuration(config).buildDiscardingLaunchSignals(null)

        manager.navigate("destination")

        val queuedSignal = manager.cache?.empty()?.first()

        Assert.assertNotNull(queuedSignal)

        // validate the signal type
        Assert.assertEquals(queuedSignal?.type, "TelemetryDeck.Navigation.pathChanged")

        // validate the navigation status payload
        // https://github.com/TelemetryDeck/KotlinSDK/issues/28
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.schemaVersion")?.jsonPrimitive?.content,
            "1"
        )
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.identifier")?.jsonPrimitive?.content,
            " -> destination"
        )
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.sourcePath")?.jsonPrimitive?.content,
            ""
        )
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.destinationPath")?.jsonPrimitive?.content,
            "destination"
        )
    }

    @Test
    fun telemetryDeck_navigate_destination_uses_previous_destination_as_source() {
        val config = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test")
        val manager = TelemetryDeck.Builder().configuration(config).build(null)

        manager.navigate("destination1")
        manager.navigate("destination2")

        val queuedSignal = manager.cache?.empty()?.last()

        Assert.assertNotNull(queuedSignal)

        // validate the signal type
        Assert.assertEquals(queuedSignal?.type, "TelemetryDeck.Navigation.pathChanged")

        // validate the navigation status payload
        // https://github.com/TelemetryDeck/KotlinSDK/issues/28
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.schemaVersion")?.jsonPrimitive?.content,
            "1"
        )
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.identifier")?.jsonPrimitive?.content,
            "destination1 -> destination2"
        )
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.sourcePath")?.jsonPrimitive?.content,
            "destination1"
        )
        Assert.assertEquals(
            queuedSignal?.payload?.get("TelemetryDeck.Navigation.destinationPath")?.jsonPrimitive?.content,
            "destination2"
        )
    }

    @Test
    fun telemetryDeck_signal_with_floatValue() {
        val config = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test")
        val manager = TelemetryDeck.Builder().configuration(config).buildDiscardingLaunchSignals(null)

        manager.signal("test", floatValue = 1.0)

        val queuedSignal = manager.cache?.empty()?.first()

        Assert.assertNotNull(queuedSignal)

        // validate the signal type
        Assert.assertEquals(queuedSignal?.type, "test")

        Assert.assertEquals(queuedSignal?.floatValue, 1.0)
    }

    @Test
    fun telemetryDeck_identityProvider_uses_custom_provider() {
        val builder = TelemetryDeck.Builder()
        val telemetryDeck = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .identityProvider(TestIdentityProvider())
            .build(null)

        telemetryDeck.signal("echo")

        val queuedSignal = telemetryDeck.cache?.empty()?.first()
        Assert.assertEquals(hashString("always the same"), queuedSignal?.clientUser)
    }

    @Test
    fun telemetryDeck_supports_default_parameter_provider() {
        val config = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test")
        val manager = TelemetryDeck.Builder().addProvider(DefaultParameterProvider(mapOf("param1" to "value1"))).configuration(config).buildDiscardingLaunchSignals(null)

        manager.signal("test")

        val queuedSignal = manager.cache?.empty()?.first()

        Assert.assertNotNull(queuedSignal)

        // validate the signal type
        Assert.assertEquals(queuedSignal?.type, "test")

        Assert.assertEquals("value1", queuedSignal?.payload?.get("param1")?.jsonPrimitive?.content)
    }

    @Test
    fun telemetryDeck_default_prefix_provider() {
        val config = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test")
        val manager = TelemetryDeck.Builder().addProvider(DefaultPrefixProvider("SignalPrefix.", "ParamPrefix.")).configuration(config).buildDiscardingLaunchSignals(null)

        manager.signal("test", mapOf("param1" to "value1"), floatValue = 1.0)

        val queuedSignal = manager.cache?.empty()?.first()

        Assert.assertNotNull(queuedSignal)

        // validate the signal type
        Assert.assertEquals("SignalPrefix.test", queuedSignal?.type)
        Assert.assertEquals(1.0, queuedSignal?.floatValue)
        Assert.assertEquals("value1", queuedSignal?.payload?.get("ParamPrefix.param1")?.jsonPrimitive?.content)
    }

    @Test
    fun telemetryDeck_referralSent_sends_signal_with_default_receiversCount() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.referralSent()

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNotNull(signal)
        Assert.assertEquals("TelemetryDeck.Referral.sent", signal?.type)
        Assert.assertEquals(
            JsonPrimitive(1),
            signal?.payload?.get("TelemetryDeck.Referral.receiversCount")
        )
    }

    @Test
    fun telemetryDeck_referralSent_sends_signal_with_custom_receiversCount() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.referralSent(receiversCount = 5)

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNotNull(signal)
        Assert.assertEquals("TelemetryDeck.Referral.sent", signal?.type)
        Assert.assertEquals(
            JsonPrimitive(5),
            signal?.payload?.get("TelemetryDeck.Referral.receiversCount")
        )
    }

    @Test
    fun telemetryDeck_referralSent_sends_signal_with_kind() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.referralSent(kind = "email")

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNotNull(signal)
        Assert.assertEquals("TelemetryDeck.Referral.sent", signal?.type)
        Assert.assertEquals(
            "email",
            signal?.payload?.get("TelemetryDeck.Referral.kind")?.jsonPrimitive?.content
        )
    }

    @Test
    fun telemetryDeck_userRatingSubmitted_sends_signal_with_rating() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.userRatingSubmitted(rating = 8)

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNotNull(signal)
        Assert.assertEquals("TelemetryDeck.Referral.userRatingSubmitted", signal?.type)
        Assert.assertEquals(
            JsonPrimitive(8),
            signal?.payload?.get("TelemetryDeck.Referral.ratingValue")
        )
    }

    @Test
    fun telemetryDeck_userRatingSubmitted_sends_signal_with_comment() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.userRatingSubmitted(rating = 9, comment = "Great app!")

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNotNull(signal)
        Assert.assertEquals("TelemetryDeck.Referral.userRatingSubmitted", signal?.type)
        Assert.assertEquals(
            JsonPrimitive(9),
            signal?.payload?.get("TelemetryDeck.Referral.ratingValue")
        )
        Assert.assertEquals(
            "Great app!",
            signal?.payload?.get("TelemetryDeck.Referral.ratingComment")?.jsonPrimitive?.content
        )
    }

    @Test
    fun telemetryDeck_userRatingSubmitted_validates_rating_too_low() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.userRatingSubmitted(rating = -1)

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNull(signal)
    }

    @Test
    fun telemetryDeck_userRatingSubmitted_validates_rating_too_high() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.userRatingSubmitted(rating = 11)

        val signal = sut.cache?.empty()?.firstOrNull()

        Assert.assertNull(signal)
    }

    @Test
    fun telemetryDeck_userRatingSubmitted_accepts_boundary_values() {
        val builder = TelemetryDeck.Builder()
        val sut = builder
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .buildDiscardingLaunchSignals(null)
        sut.userRatingSubmitted(rating = 0)
        sut.userRatingSubmitted(rating = 10)

        val signals = sut.cache?.empty()

        Assert.assertNotNull(signals)
        Assert.assertEquals(2, signals?.size)
        Assert.assertEquals("TelemetryDeck.Referral.userRatingSubmitted", signals?.get(0)?.type)
        Assert.assertEquals("TelemetryDeck.Referral.userRatingSubmitted", signals?.get(1)?.type)
    }

    @Test
    fun telemetryDeck_provider_failing_in_enrich_keeps_other_enrichment() {
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .addProvider(DefaultParameterProvider(mapOf("param1" to "value1")))
            .addProvider(FailingTelemetryDeckProvider(failInEnrich = true))
            .addProvider(DefaultParameterProvider(mapOf("param2" to "value2")))
            .buildDiscardingLaunchSignals(null)

        manager.signal("test")

        val signals = manager.cache?.empty()
        Assert.assertEquals(1, signals?.size)
        val queuedSignal = signals?.first()
        Assert.assertEquals("value1", queuedSignal?.payload?.get("param1")?.jsonPrimitive?.content)
        Assert.assertEquals("value2", queuedSignal?.payload?.get("param2")?.jsonPrimitive?.content)
        Assert.assertNull(queuedSignal?.payload?.get(FailingTelemetryDeckProvider.PARAM_NAME))
    }

    @Test
    fun telemetryDeck_provider_throwing_error_in_enrich_keeps_signal() {
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .addProvider(FailingTelemetryDeckProvider(failInEnrich = true, failure = ::NotImplementedError))
            .addProvider(DefaultParameterProvider(mapOf("param1" to "value1")))
            .buildDiscardingLaunchSignals(null)

        manager.signal("test")

        val signals = manager.cache?.empty()
        Assert.assertEquals(1, signals?.size)
        val queuedSignal = signals?.first()
        Assert.assertEquals("value1", queuedSignal?.payload?.get("param1")?.jsonPrimitive?.content)
        Assert.assertNull(queuedSignal?.payload?.get(FailingTelemetryDeckProvider.PARAM_NAME))
    }

    @Test
    fun telemetryDeck_provider_failing_in_transform_keeps_signal() {
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .addProvider(FailingTelemetryDeckProvider(failInTransform = true))
            .addProvider(DefaultPrefixProvider("SignalPrefix.", "ParamPrefix."))
            .buildDiscardingLaunchSignals(null)

        manager.signal("test")

        val signals = manager.cache?.empty()
        Assert.assertEquals(1, signals?.size)
        Assert.assertEquals("SignalPrefix.test", signals?.first()?.type)
    }

    @Test
    fun telemetryDeck_provider_failing_in_register_does_not_prevent_build() {
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .addProvider(FailingTelemetryDeckProvider(failInRegister = true))
            .buildDiscardingLaunchSignals(null)

        manager.signal("test")

        Assert.assertEquals(1, manager.cache?.empty()?.size)
    }

    @Test
    fun telemetryDeck_failing_identity_provider_keeps_signal() {
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .identityProvider(object : TelemetryDeckIdentityProvider by TestIdentityProvider() {
                override fun calculateIdentity(signalClientUser: String?, configurationDefaultUser: String?): String {
                    throw IllegalStateException("identity failure")
                }
            })
            .buildDiscardingLaunchSignals(null)

        manager.signal("test")

        val signals = manager.cache?.empty()
        Assert.assertEquals(1, signals?.size)
        Assert.assertEquals(hashString(""), signals?.first()?.clientUser)
    }

    @Test
    fun telemetryDeck_failing_session_manager_keeps_signal() {
        val failingSession = object : TelemetryDeckSessionManagerProvider {
            override fun register(ctx: Context?, client: TelemetryDeckSignalProcessor) {}
            override fun stop() {}
            override fun getCurrentSessionID(): UUID? = throw IllegalStateException("session failure")
            override fun startNewSession(sessionID: UUID) = throw IllegalStateException("Session tracking is not running yet")
            override fun setFirstSessionID(sessionID: UUID) {}
        }
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .sessionProvider(failingSession)
            .build(null)

        manager.newSession()
        manager.signal("test")

        val signals = manager.cache?.empty()
        Assert.assertEquals(1, signals?.size)
        Assert.assertNull(signals?.first()?.sessionID)
    }

    @Test
    fun telemetryDeck_builder_requires_namespace() {
        val error = Assert.assertThrows(Exception::class.java) {
            TelemetryDeck.Builder()
                .appID("32CB6574-6732-4238-879F-582FEBEB6536")
                .build(null)
        }
        Assert.assertEquals("Namespace must be set.", error.message)
    }

    @Test
    fun telemetryDeck_builder_rejects_invalid_namespaces() {
        val expectedErrors = mapOf(
            "" to "namespace must not be empty.",
            "   " to "namespace must not be empty.",
            "acme corp" to "namespace may only contain letters A-Z and a-z, digits, '.', '_' and '-'.",
            "acme/corp" to "namespace may only contain letters A-Z and a-z, digits, '.', '_' and '-'.",
            "café" to "namespace may only contain letters A-Z and a-z, digits, '.', '_' and '-'.",
            "w" to "namespace \"w\" is reserved by TelemetryDeck. Choose a different namespace.",
        )
        for ((namespace, message) in expectedErrors) {
            val fromAppID = Assert.assertThrows(IllegalArgumentException::class.java) {
                TelemetryDeck.Builder()
                    .appID("32CB6574-6732-4238-879F-582FEBEB6536")
                    .namespace(namespace)
                    .build(null)
            }
            Assert.assertEquals(message, fromAppID.message)

            val fromConfiguration = Assert.assertThrows(IllegalArgumentException::class.java) {
                TelemetryDeck.Builder()
                    .configuration(TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", namespace))
                    .build(null)
            }
            Assert.assertEquals(message, fromConfiguration.message)
        }
    }

    @Test
    fun telemetryDeck_builder_accepts_valid_namespaces() {
        for (namespace in listOf("eu.headbright", "acme", "Acme-Corp_2", "ww", "W")) {
            val result = TelemetryDeck.Builder()
                .appID("32CB6574-6732-4238-879F-582FEBEB6536")
                .namespace(namespace)
                .build(null)
            Assert.assertEquals(namespace, result.configuration.namespace)
        }
    }

    @Test
    fun telemetryDeck_builder_namespace_overrides_configuration() {
        val config = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "w")

        val result = TelemetryDeck.Builder()
            .configuration(config)
            .namespace("acme")
            .build(null)

        Assert.assertEquals("acme", result.configuration.namespace)
    }

    private fun hashString(input: String, algorithm: String = "SHA-256"): String {
        return MessageDigest.getInstance(algorithm)
            .digest(input.toByteArray())
            .fold("") { str, it -> str + "%02x".format(it) }
    }
}

class TestIdentityProvider: TelemetryDeckIdentityProvider {
    override fun register(ctx: Context?, client: TelemetryDeckSignalProcessor) {
        // nothing to do
    }

    override fun stop() {
        // nothing to do
    }

    override fun calculateIdentity(
        signalClientUser: String?,
        configurationDefaultUser: String?
    ): String {
        return "always the same"
    }

    override fun resetIdentity() {
        // nothing to do
    }
}