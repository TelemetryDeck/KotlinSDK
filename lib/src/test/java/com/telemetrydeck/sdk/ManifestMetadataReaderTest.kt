package com.telemetrydeck.sdk

import android.content.Context
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ManifestMetadataReaderTest {
    private val appID = "32CB6574-6732-4238-879F-582FEBEB6536"

    private fun contextWithMetaData(vararg entries: Pair<String, String>): Context {
        val context = RuntimeEnvironment.getApplication()
        val metaData = Bundle().apply { entries.forEach { (key, value) -> putString(key, value) } }
        shadowOf(context.packageManager)
            .getInternalMutablePackageInfo(context.packageName)
            .applicationInfo!!.metaData = metaData
        return context
    }

    @Test
    fun reads_namespace_from_manifest() {
        val context = contextWithMetaData(
            TelemetryDeckManifestSettings.AppID.key to appID,
            TelemetryDeckManifestSettings.Namespace.key to "eu.headbright",
        )

        val metadata = ManifestMetadataReader.getConfigurationFromManifest(context)

        assertEquals("eu.headbright", metadata?.config?.namespace)
    }

    @Test
    fun missing_namespace_returns_no_configuration() {
        val context = contextWithMetaData(TelemetryDeckManifestSettings.AppID.key to appID)

        assertNull(ManifestMetadataReader.getConfigurationFromManifest(context))
    }

    @Test
    fun invalid_namespace_fails_to_build() {
        val context = contextWithMetaData(
            TelemetryDeckManifestSettings.AppID.key to appID,
            TelemetryDeckManifestSettings.Namespace.key to "w",
        )
        val config = ManifestMetadataReader.getConfigurationFromManifest(context)!!.config

        val error = assertThrows(IllegalArgumentException::class.java) {
            TelemetryDeck.Builder().configuration(config).build(null)
        }
        assertEquals(
            "namespace \"w\" is reserved by TelemetryDeck. Choose a different namespace.",
            error.message
        )
    }
}
