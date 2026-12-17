package com.telemetrydeck.sdk

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import java.net.URL


internal data class ManifestMetadata(
    val config: TelemetryManagerConfiguration,
    val version: TelemetryDeckManifestVersion
)

internal class ManifestMetadataReader {
    companion object {
        private const val TAG = "TELEMETRYDECK"

        fun getConfigurationFromManifest(context: Context): ManifestMetadata? {
            // check if manifest configuration is available
            // also determine if we're in post-grand rename mode or still sending older deprecated signals
            val bundle = getMetaData(context)
            if (bundle != null) {
                val config = getConfigurationFromManifest(context, bundle)
                if (config != null) {
                    return ManifestMetadata(config, TelemetryDeckManifestVersion.V2)
                }
            }
            return null
        }

        fun getAppVersion(context: Context): String? {
            return getPackageInfo(context)?.versionName
        }

        fun getBuildNumber(context: Context): Long? {
            return getPackageInfo(context)?.let { PackageInfoCompat.getLongVersionCode(it) }
        }

        /**
         * Whether the host application was built as debuggable.
         */
        fun isDebuggable(context: Context): Boolean {
            return 0 != (context.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE
        }

        private fun getPackageInfo(context: Context): PackageInfo? {
            return try {
                context.packageManager.getPackageInfo(context.packageName, 0)
            } catch (e: PackageManager.NameNotFoundException) {
                e.printStackTrace()
                null
            }
        }

        private fun getMetaData(context: Context): Bundle? {
            val appInfo = context.packageManager.getApplicationInfo(
                context.packageName,
                PackageManager.GET_META_DATA
            )
            return appInfo.metaData
        }

        /**
         * Creates an instance of TelemetryManagerConfiguration by reading the manifest.
         * This method is to be used after the grand rename.
         */
        private fun getConfigurationFromManifest(
            context: Context,
            bundle: Bundle
        ): TelemetryManagerConfiguration? {
            val appID = bundle.getString(TelemetryDeckManifestSettings.AppID.key) ?: return null
            val namespace = bundle.getString(TelemetryDeckManifestSettings.Namespace.key)
            if (namespace == null) {
                Log.e(
                    TAG,
                    "Missing TelemetryDeck namespace. Add <meta-data android:name=\"${TelemetryDeckManifestSettings.Namespace.key}\" android:value=\"<YOUR-NAMESPACE>\" /> to your application manifest."
                )
                return null
            }
            val config = TelemetryManagerConfiguration(appID, namespace)

            if (bundle.containsKey(TelemetryDeckManifestSettings.ShowDebugLogs.key)) {
                config.showDebugLogs =
                    bundle.getBoolean(TelemetryDeckManifestSettings.ShowDebugLogs.key)
            }

            val apiBaseUrl = bundle.getString(TelemetryDeckManifestSettings.ApiBaseURL.key)
            if (apiBaseUrl != null) {
                config.apiBaseURL = URL(apiBaseUrl)
            }

            if (bundle.containsKey(TelemetryDeckManifestSettings.SendNewSessionBeganSignal.key)) {
                config.sendNewSessionBeganSignal =
                    bundle.getBoolean(TelemetryDeckManifestSettings.SendNewSessionBeganSignal.key)
            }

            if (bundle.containsKey(TelemetryDeckManifestSettings.TestMode.key)) {
                config.testMode = bundle.getBoolean(TelemetryDeckManifestSettings.TestMode.key)
            } else {
                config.testMode = isDebuggable(context)
            }

            val defaultUser = bundle.getString(TelemetryDeckManifestSettings.DefaultUser.key)
            if (defaultUser != null) {
                config.defaultUser = defaultUser
            }

            val salt = bundle.getString(TelemetryDeckManifestSettings.Salt.key)
            if (salt != null) {
                config.salt = salt
            }

            return config
        }
    }
}
