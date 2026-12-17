package com.telemetrydeck.sdk.signals

enum class Session(val signalName: String) {
    Started("TelemetryDeck.Session.started"),
    Heartbeat("TelemetryDeck.Session.heartbeat"),
}