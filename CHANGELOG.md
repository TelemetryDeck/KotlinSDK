# Changelog

## 7.4.1

- `TelemetryDeck.stop()` no longer blocks the calling thread while a batch is in flight.

- Fix `TelemetryDeck.SDK.buildType` - will now reports if the consuming app was built in `debug` or `release` mode.

## 7.4.0

### Before You Upgrade

**Version 7.4.0 contains breaking changes.** Please read the migration notes below before updating.

### What's new 

This version adds support  for heart beats: 

```kotlin
TelemetryDeck.startHeartbeatEvents(HeartbeatFrequency.MINUTE)

TelemetryDeck.stopHeartbeatEvents()
```

### Breaking Changes

#### Namespace 

Events are now sent to our v3 ingest endpoint. Custom implementations of `TelemetryApiClient` will have to adopt the new payload signature see https://docs.telemetrydeck.com/ingest/v3/.

With this change, the `namespace` parameter becomes required and will be validated client side before submitting events. `TelemetryDeck.Builder.build()` will throw if namespace is not set. If you're configuring the SDK via `AndroidManifest.xml`, the `com.telemetrydeck.namespace` metadata key is now mandatory.


```kotlin
TelemetryDeck.Builder()
    .appID("<YOUR-APP-ID>")
    .namespace("<YOUR-NAMESPACE>")

TelemetryManagerConfiguration("<YOUR-APP-ID>", "<YOUR-NAMESPACE>")
```

```xml
<meta-data android:name="com.telemetrydeck.namespace"
    android:value="<YOUR-NAMESPACE>" />
```

#### Typed event parameters 

Typed parameter values: event parameters now accept typed values: `String`, `Boolean`, `Int`, `Long`, `Short`, `Byte` (and unsigned variants), `Double`, `Float`, `UUID` (sent as an uppercase string, matching the Swift SDK), `kotlin.time.Instant`, `java.util.Date`, and lists or arrays of these.

```kotlin
TelemetryDeck.signal("Wizard.completed", mapOf("stepCount" to 4, "isPremium" to true, "completionRatio" to 0.75))
```


Providers are adopting typed parameters as `Map<String, Any>` instead of `Map<String, String>`. If you have an override of the `enrich` method, you will need to adopt the new signature. This also affects implementations of `TelemetryDeckClient` or `TelemetryDeckSignalProcessor`.


```kotlin
// before
override fun enrich(signalType: String, clientUser: String?, additionalPayload: Map<String, String>): Map<String, String> {
    return additionalPayload + ("cats" to "2")
}

// after
override fun enrich(signalType: String, clientUser: String?, additionalPayload: Map<String, Any>): Map<String, Any> {
    return additionalPayload + ("cats" to 2)
}
```

#### Session duration calculations 

Session duration now counts foreground time only same as our SwiftSDK. `TelemetryDeck.Retention.previousSessionSeconds` and `TelemetryDeck.Retention.averageSessionSeconds` are now based on the time the app has spent in the foreground.

- The foreground moment is persisted whenever the app goes to the background, and when a new session starts while the app is in the foreground (`TelemetryDeck.newSession`, stopping and starting the SDK, or returning after more than 5 minutes in the background).

- If the app is terminated while in the foreground without going to the background first (for example after a crash), the foreground time since it last went to the background is not counted.


Session dates are moving to UTC: `TelemetryDeck.Acquisition.firstSessionDate`, `TelemetryDeck.Retention.distinctDaysUsed` and `TelemetryDeck.Retention.distinctDaysUsedLastMonth` now use calendar dates in UTC (`yyyy-MM-dd`) instead of the device's time zone.

#### Sessions start with `TelemetryDeck.start()`

The session is now started or resumed when `TelemetryDeck.start()` runs instead of on the first foreground. This aligns the behaviour with our SwiftSDK. 

- Custom `TelemetryDeckSessionManagerProvider` implementations must start or resume a session in `register()`.

### Bug Fixes

- Fix unsent events may be lost when `TelemetryDeck.start()` is called right after `TelemetryDeck.stop()`. `stop()` now writes all unsent events to the cache before returning, and the cache file is replaced atomically so it can no longer be read half-written.

## 7.3.1

- Fix `Accessibility.isReduceMotionEnabled` parameter may be missing.

- When a provider throws during event enrichment, the event doesn't abort and it is allowed to continue the pipeline.

## 7.3.0

Bugfixes and improvements making the library more resilient ([#115](https://github.com/TelemetryDeck/KotlinSDK/pull/115))

## 7.2.0

### Before You Upgrade

**Version 7.2.0 contains breaking changes.** Please read the migration notes below before updating.

### Breaking Changes

#### Signal timestamps now use `kotlin.time.Instant` ([#109](https://github.com/TelemetryDeck/KotlinSDK/pull/109))

`Signal.receivedAt` is now `kotlin.time.Instant` instead of `java.util.Date`. The `kotlinx-datetime` dependency has been dropped in favor of a stateless serializer built on the Kotlin standard library. If you read `receivedAt` directly, update your code to use `Instant`.

#### `TelemetryDeck.Calendar.hourOfDay` is now 1-based ([#110](https://github.com/TelemetryDeck/KotlinSDK/pull/110))

`hourOfDay` now reports `1..24` instead of `0..23` (1 = 00:00-00:59, 24 = 23:00-23:59), aligning with the SwiftSDK.

#### `TelemetryDeck.Calendar.quarterOfYear` is now derived from the month ([#110](https://github.com/TelemetryDeck/KotlinSDK/pull/110))

The quarter is now always calculated from the month component, replacing the previous API-level-dependent logic, aligning with SwiftSDK.

#### Signals are now sent as native JSON objects ([#111](https://github.com/TelemetryDeck/KotlinSDK/pull/111))

Signal payloads are transmitted as native JSON objects instead of `"key:value"` string tags. If you implement a custom `SignalCache` or otherwise consume `Signal.payload` directly, expect a `JsonObject` rather than `List<String>`.

### New Features

#### Screen size parameters ([#111](https://github.com/TelemetryDeck/KotlinSDK/pull/111))

The SDK now reports connected display dimensions automatically on Android 7.0 (API 24) and later ([SwiftSDK#293](https://github.com/TelemetryDeck/SwiftSDK/pull/293)):

- `TelemetryDeck.Device.Screens.Primary.width` / `.height` / `.resolution`
- `TelemetryDeck.Device.Screens.All.width` / `.height` / `.resolution` / `.count`

## 7.1.0

Adds in-memory mode: In this mode, none of our default providers will use client side persistence to disk.

## 7.0.0

### Before You Upgrade

**Version 7.0.0 contains breaking changes.** Please read the migration notes below before updating.

### Breaking Changes

#### Minimum Android API level is now 23 (Android 6.0)

The SDK no longer supports Android 5.x (API 21 and 22). If your app still targets those API levels, stay on 6.x until you raise your own `minSdk`.

#### Android Gradle Plugin 9 and Gradle 9 required

The SDK is now built with AGP 9.2.1 and Gradle 9.5. If your project has not yet migrated to AGP 9, do so before adding this version. AGP 9 requires JDK 17 to build.

#### Custom `SignalCache` implementations must add `addAll()`

If you wrote a custom class implementing `SignalCache`, add:

```kotlin
override fun addAll(signals: List<Signal>) {
    signals.forEach { add(it) }
}
```

#### Custom `TelemetryDeckClient` implementations must add `flush()`

If you directly implement `TelemetryDeckClient`, add:

```kotlin
override suspend fun flush() { /* no-op or your own implementation */ }
```

### New Features

#### Force-flush the signal queue on demand

Send all queued signals immediately, without waiting for the next timer tick:

```kotlin
// From a coroutine or suspend function
TelemetryDeck.flush()
```

Useful before app exit, after a critical action, or during testing.

#### Configurable transmit interval and exponential backoff

Two new builder options tune how the SDK retries failed batches:

```kotlin
TelemetryDeck.start(
    context,
    TelemetryDeck.Builder()
        .appID("your-app-id")
        .transmitInterval(10_000L)      // first attempt: 10 s (default)
        .maxBackoffInterval(300_000L)   // maximum wait: 5 min (default)
)
```

When sending fails (e.g. no connection), the retry interval now doubles each time up to the cap, instead of retrying every 10 seconds. The counter resets as soon as a batch succeeds.

#### Signal cache now has a built-in cap

Both the in-memory and on-disk caches are capped at 10,000 signals by default. If signals are generated faster than they can be sent, the oldest unsent signals are dropped rather than growing unbounded. Customise via the cache constructor's `cacheLimit`.

#### Faster, non-blocking disk writes for the persistent cache

The persistent cache writes to disk asynchronously. Rapid `signal()` calls no longer block the caller while JSON is serialised.

### Behaviour Changes

#### Session creation timing

The session manager now registers after all other providers. Previously, when `start()` ran while the app was already in the foreground, the first `TelemetryDeck.Session.started` signal could be emitted before the other providers had registered — so it was missing enrichment such as SDK version and calendar parameters — and could be sent twice. It is now emitted once, fully enriched.

Note: `TelemetryDeck.sessionID` is populated when the process first reaches the foreground, so it is `null` if read synchronously inside `Application.onCreate()` immediately after `start()`. Session tracking is tied to the app lifecycle.

#### "Used last month" is now a fixed 30-day window

`TelemetryDeck.Retention.distinctDaysUsedLastMonth` now counts distinct usage days within the previous 30 days (was: current calendar month). This aligns with the KotlinSDK.

### Dependency Updates

| Library | 6.3.0 | 7.0.0 |
|---|---|---|
| Kotlin | 2.0.20 | 2.3.21 |
| AGP | 8.8.0 | 9.2.1 |
| Gradle | 8.10.2 | 9.5.0 |
| Ktor | 3.0.2 | 3.3.2 |
| kotlinx.serialization | 1.7.3 | 1.9.0 |
| kotlinx.coroutines | 1.10.1 | 1.10.2 |
| kotlinx.datetime | 0.6.2 | 0.7.1 |
| Google Play Billing | 7.1.1 | 8.3.0 |

### Migration Summary

| What | Action required | Who is affected |
|---|---|---|
| minSdk raised to 23 | Raise your app's `minSdk` or stay on 6.x | Apps supporting Android 5 |
| AGP 9 + Gradle 9 | Follow the AGP 9 migration guide | All |
| `SignalCache.addAll()` | Add the method to your implementation | Custom `SignalCache` implementors |
| `TelemetryDeckClient.flush()` | Add a `flush()` override | Custom `TelemetryDeckClient` implementors |
| `PersistentSignalCache` constructor | Use named params or the `(cacheDir, logger)` secondary constructor | Direct primary-constructor call sites |
