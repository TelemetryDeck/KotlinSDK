package com.telemetrydeck.sdk

/**
 * Warns when signal names or parameter keys are not legal.
 */
internal object SignalValidation {
    private const val RESERVED_PREFIX = "telemetrydeck."
    private const val DIGA_PREFIX = "telemetrydeck.diga."

    private val reservedKeysLowercased: Set<String> = setOf(
        "type", "clientUser", "appID", "sessionID", "floatValue", "receivedAt", "isTestMode",
        "newSessionBegan", "platform", "systemVersion", "majorSystemVersion", "majorMinorSystemVersion",
        "appVersion", "buildNumber", "isSimulator", "isDebug", "isTestFlight", "isAppStore",
        "modelName", "architecture", "operatingSystem", "targetEnvironment",
        "locale", "region", "appLanguage", "preferredLanguage", "telemetryClientVersion",
        "extensionIdentifier",
    ).map { it.lowercase() }.toSet()

    fun validate(
        signalName: String,
        params: Map<String, String>,
        skipsReservedPrefixValidation: Boolean,
        logger: DebugLogger?,
    ) {
        val nameLowercased = signalName.lowercase()
        if (!skipsReservedPrefixValidation && nameLowercased.startsWith(RESERVED_PREFIX) && !nameLowercased.startsWith(DIGA_PREFIX)) {
            logger?.error("Signal name '$signalName' uses reserved prefix 'TelemetryDeck.'")
        } else if (nameLowercased in reservedKeysLowercased) {
            logger?.error("Signal name '$signalName' is a reserved name")
        }
        if (!IngestIdentifier.isValid(signalName)) {
            logger?.error("Signal name '$signalName' may only contain letters, digits, '.', '_' and '-'")
        }

        for (key in params.keys) {
            val keyLowercased = key.lowercase()
            if (!skipsReservedPrefixValidation && keyLowercased.startsWith(RESERVED_PREFIX)) {
                logger?.error("Parameter key '$key' uses reserved prefix 'TelemetryDeck.'")
            } else if (keyLowercased in reservedKeysLowercased) {
                logger?.error("Parameter key '$key' is a reserved name")
            }
            if (!IngestIdentifier.isValid(key)) {
                logger?.error("Parameter key '$key' may only contain letters, digits, '.', '_' and '-'")
            }
        }
    }
}
