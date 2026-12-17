package com.telemetrydeck.sdk

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import com.telemetrydeck.sdk.params.Acquisition
import com.telemetrydeck.sdk.params.Activation
import com.telemetrydeck.sdk.params.ErrorCategory
import com.telemetrydeck.sdk.params.Navigation
import com.telemetrydeck.sdk.params.Revenue
import com.telemetrydeck.sdk.providers.AccessibilityProvider
import com.telemetrydeck.sdk.providers.CalendarParameterProvider
import com.telemetrydeck.sdk.providers.DisplayParameterProvider
import com.telemetrydeck.sdk.providers.DurationSignalTrackerProvider
import com.telemetrydeck.sdk.providers.EnvironmentParameterProvider
import com.telemetrydeck.sdk.providers.FileUserIdentityProvider
import com.telemetrydeck.sdk.providers.HeartbeatTrackerProvider
import com.telemetrydeck.sdk.providers.MemorySessionProvider
import com.telemetrydeck.sdk.providers.PlatformContextProvider
import com.telemetrydeck.sdk.providers.SessionTrackingSignalProvider
import com.telemetrydeck.sdk.signals.Purchase
import java.lang.ref.WeakReference
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import kotlin.Result.Companion.failure
import kotlin.Result.Companion.success
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject

class TelemetryDeck(
    override val configuration: TelemetryManagerConfiguration,
    val providers: List<TelemetryDeckProvider>,
) : TelemetryDeckClient, TelemetryDeckSignalProcessor {
    var cache: SignalCache? = null
    var logger: DebugLogger? = null
    var sessionManager: TelemetryDeckSessionManagerProvider? = null
    var identityProvider: TelemetryDeckIdentityProvider = FileUserIdentityProvider()
    var telemetryClientFactory: TelemetryApiClientFactory = TelemetryClientFactory()
    private val navigationStatus: NavigationStatus = MemoryNavigationStatus()

    override val signalCache: SignalCache?
        get() = this.cache

    override var storage: TelemetryStorage? = null

    override val debugLogger: DebugLogger?
        get() = this.logger

    override val sessionID: UUID?
        get() {
            return sessionManager?.getCurrentSessionID()
        }

    override fun newSession(sessionID: UUID) {
        sessionManager?.let { session -> runProvider(session, Unit) { session.startNewSession(sessionID) } }
    }

    override fun newDefaultUser(user: String?) {
        this.configuration.defaultUser = user
    }

    override fun navigate(sourcePath: String, destinationPath: String, clientUser: String?) {
        navigationStatus.applyDestination(destinationPath)

        val params: Map<String, String> = mapOf(
            Navigation.SchemaVersion.paramName to "1",
            Navigation.Identifier.paramName to "$sourcePath -> $destinationPath",
            Navigation.SourcePath.paramName to sourcePath,
            Navigation.DestinationPath.paramName to destinationPath
        )

        processSignal(
            com.telemetrydeck.sdk.signals.Navigation.PathChanged.signalName,
            params = params,
            customUserID = clientUser
        )
    }

    override fun navigate(destinationPath: String, customUserID: String?) {
        navigate(navigationStatus.getLastDestination(), destinationPath, customUserID)
    }

    override fun acquiredUser(channel: String, params: Map<String, Any>, customUserID: String?) {
        val signalParams = mergeMapsWithOverwrite(params, mapOf(
            Acquisition.Channel.paramName to channel
        ))
        processSignal(
            com.telemetrydeck.sdk.signals.Acquisition.UserAcquired.signalName,
            params = signalParams,
            customUserID = customUserID
        )
    }

    override fun leadStarted(leadId: String, params: Map<String, Any>, customUserID: String?) {
        val signalParams = mergeMapsWithOverwrite(params, mapOf(
            Acquisition.LeadId.paramName to leadId
        ))
        processSignal(
            com.telemetrydeck.sdk.signals.Acquisition.LeadStarted.signalName,
            params = signalParams,
            customUserID = customUserID
        )
    }

    override fun leadConverted(leadId: String, params: Map<String, Any>, customUserID: String?) {
        val signalParams = mergeMapsWithOverwrite(params, mapOf(
            Acquisition.LeadId.paramName to leadId
        ))
        processSignal(
            com.telemetrydeck.sdk.signals.Acquisition.LeadConverted.signalName,
            params = signalParams,
            customUserID = customUserID
        )
    }

    override fun onboardingCompleted(
        params: Map<String, Any>,
        customUserID: String?
    ) {
        processSignal(
            com.telemetrydeck.sdk.signals.Activation.OnboardingCompleted.signalName,
            params = params,
            customUserID = customUserID
        )
    }

    override fun coreFeatureUsed(
        featureName: String,
        params: Map<String, Any>,
        customUserID: String?
    ) {
        val signalParams = mergeMapsWithOverwrite(
            params, mapOf(
                Activation.FeatureName.paramName to featureName
            )
        )
        processSignal(
            com.telemetrydeck.sdk.signals.Activation.CoreFeatureUsed.signalName,
            params = signalParams,
            customUserID = customUserID
        )
    }

    override fun paywallShown(
        reason: String,
        params: Map<String, Any>,
        customUserID: String?
    ) {
        val signalParams = mergeMapsWithOverwrite(
            params, mapOf(
                Revenue.PaywallShowReason.paramName to reason
            )
        )
        processSignal(
            com.telemetrydeck.sdk.signals.Revenue.PaywallShown.signalName,
            params = signalParams,
            customUserID = customUserID
        )
    }

    override fun referralSent(
        receiversCount: Int,
        kind: String?,
        params: Map<String, Any>,
        customUserID: String?
    ) {
        val referralParams = mutableMapOf<String, Any>(
            com.telemetrydeck.sdk.params.Referral.ReceiversCount.paramName to receiversCount
        )
        if (kind != null) {
            referralParams[com.telemetrydeck.sdk.params.Referral.Kind.paramName] = kind
        }
        val signalParams = mergeMapsWithOverwrite(params, referralParams)
        processSignal(
            com.telemetrydeck.sdk.signals.Referral.Sent.signalName,
            params = signalParams,
            customUserID = customUserID
        )
    }

    override fun userRatingSubmitted(
        rating: Int,
        comment: String?,
        params: Map<String, Any>,
        customUserID: String?
    ) {
        if (rating < 0 || rating > 10) {
            logger?.error("userRatingSubmitted: rating must be between 0 and 10, got $rating")
            return
        }
        val referralParams = mutableMapOf<String, Any>(
            com.telemetrydeck.sdk.params.Referral.RatingValue.paramName to rating
        )
        if (comment != null) {
            referralParams[com.telemetrydeck.sdk.params.Referral.RatingComment.paramName] = comment
        }
        val signalParams = mergeMapsWithOverwrite(params, referralParams)
        processSignal(
            com.telemetrydeck.sdk.signals.Referral.UserRatingSubmitted.signalName,
            params = signalParams,
            customUserID = customUserID
        )
    }

    override fun errorOccurred(
        id: String,
        category: ErrorCategory?,
        message: String?,
        parameters: Map<String, Any>,
        floatValue: Double?,
        customUserID: String?
    ) {
        val errorParams = mutableMapOf(
            com.telemetrydeck.sdk.params.Error.Id.paramName to id
        )
        if (category != null) {
            errorParams[com.telemetrydeck.sdk.params.Error.Category.paramName] = category.rawValue
        }
        if (message != null) {
            errorParams[com.telemetrydeck.sdk.params.Error.Message.paramName] = message
        }
        val signalParams = mergeMapsWithOverwrite(parameters, errorParams)
        processSignal(
            com.telemetrydeck.sdk.signals.Error.Occurred.signalName,
            params = signalParams,
            floatValue = floatValue,
            customUserID = customUserID
        )
    }

    override suspend fun send(
        signalType: String,
        clientUser: String?,
        additionalPayload: Map<String, Any>,
        floatValue: Double?
    ): Result<Unit> {
        SignalValidation.validate(signalType, additionalPayload, skipsReservedPrefixValidation = false, logger)
        return send(createSignal(signalType, clientUser, additionalPayload, floatValue))
    }

    override suspend fun sendAll(signals: List<Signal>): Result<Unit> {
        return send(signals)
    }

    override suspend fun flush() {
        broadcastTimer?.flush()
    }

    override fun processSignal(
        signalName: String,
        params: Map<String, Any>,
        floatValue: Double?,
        customUserID: String?
    ) {
        enqueue(signalName, params, floatValue, customUserID, skipsReservedPrefixValidation = true)
    }

    override fun signal(
        signalName: String,
        params: Map<String, Any>,
        floatValue: Double?,
        customUserID: String?
    ) {
        enqueue(signalName, params, floatValue, customUserID, skipsReservedPrefixValidation = false)
    }

    override fun resetSession(sessionID: UUID) {
        newSession(sessionID)
    }

    override fun signal(signalName: String, customUserID: String?, params: Map<String, Any>) {
        enqueue(signalName, params, null, customUserID, skipsReservedPrefixValidation = false)
    }

    private fun enqueue(
        signalName: String,
        params: Map<String, Any>,
        floatValue: Double?,
        customUserID: String?,
        skipsReservedPrefixValidation: Boolean
    ) {
        SignalValidation.validate(signalName, params, skipsReservedPrefixValidation, logger)
        val addSignal: () -> Unit = {
            cache?.add(
                createSignal(
                    signalType = signalName,
                    clientUser = customUserID,
                    additionalPayload = params,
                    floatValue = floatValue
                )
            )
        }
        synchronized(signalsSentDuringInstall) {
            if (isInstallingProviders) {
                signalsSentDuringInstall.add(addSignal)
                return
            }
        }
        addSignal()
    }

    override fun startDurationSignal(signalName: String, parameters: Map<String, Any>, includeBackgroundTime: Boolean) {
        val trackingProvider = this.providers.find { it is DurationSignalTrackerProvider } as? DurationSignalTrackerProvider
        if (trackingProvider == null) {
            this.logger?.error("startDurationSignal requires the DurationSignalTrackerProvider to be registered")
            return
        }
        trackingProvider.startTracking(signalName, parameters, includeBackgroundTime)
    }

    override fun stopAndSendDurationSignal(signalName: String, parameters: Map<String, Any>, floatValue: Double?, customUserID: String?) {
        val trackingProvider = this.providers.find { it is DurationSignalTrackerProvider } as? DurationSignalTrackerProvider
        if (trackingProvider == null) {
            this.logger?.error("stopAndSendDurationSignal requires the DurationSignalTrackerProvider to be registered")
            return
        }
        val params = trackingProvider.stopTracking(signalName, parameters)
        if (params != null) {
            processSignal(
                signalName,
                params = params,
                floatValue = floatValue,
                customUserID = customUserID
            )
        }
    }

    override fun startHeartbeatEvents(frequency: HeartbeatFrequency) {
        heartbeatTracker("startHeartbeatEvents")?.startHeartbeats(frequency)
    }

    override fun stopHeartbeatEvents() {
        heartbeatTracker("stopHeartbeatEvents")?.stopHeartbeats()
    }

    private fun heartbeatTracker(operation: String): HeartbeatTrackerProvider? {
        val heartbeatTracker = this.providers.firstNotNullOfOrNull { it as? HeartbeatTrackerProvider }
        if (heartbeatTracker == null) {
            this.logger?.error("$operation requires the HeartbeatTrackerProvider to be registered")
        }
        return heartbeatTracker
    }

    override fun purchaseCompleted(
        event: PurchaseEvent,
        countryCode: String,
        productID: String,
        purchaseType: PurchaseType,
        priceAmountMicros: Long,
        currencyCode: String,
        offerID: String?,
        params: Map<String, Any>,
        customUserID: String?
    ) {

        val purchaseParams = mutableMapOf(
            com.telemetrydeck.sdk.params.Purchase.Type.paramName to when (purchaseType) {
                PurchaseType.SUBSCRIPTION -> "subscription"
                PurchaseType.ONE_TIME_PURCHASE -> "one-time-purchase"
            },
            com.telemetrydeck.sdk.params.Purchase.CountryCode.paramName to countryCode,
            com.telemetrydeck.sdk.params.Purchase.CurrencyCode.paramName to currencyCode,
            com.telemetrydeck.sdk.params.Purchase.ProductID.paramName to productID,
            com.telemetrydeck.sdk.params.Purchase.PriceMicros.paramName to priceAmountMicros.toString()
        )

        if (offerID != null) {
            purchaseParams[com.telemetrydeck.sdk.params.Purchase.OfferID.paramName] = offerID
        }

        val signalParams = mergeMapsWithOverwrite(params, purchaseParams)

        processSignal(
            when(event) {
                PurchaseEvent.STARTED_FREE_TRIAL -> Purchase.FreeTrialStarted.signalName
                PurchaseEvent.CONVERTED_FROM_TRIAL -> Purchase.ConvertedFromTrial.signalName
                PurchaseEvent.PAID_PURCHASE -> Purchase.Completed.signalName
            },
            params = signalParams,
            floatValue = CurrencyConverter.convertToUSD(priceAmountMicros, currencyCode),
            customUserID = customUserID
        )
    }

    private suspend fun send(
        signal: Signal
    ): Result<Unit> {
        return send(listOf(signal))
    }

    private suspend fun send(
        signals: List<Signal>
    ): Result<Unit> {
        val pause = broadcastTimer?.remainingPause() ?: 0L
        if (pause > 0) {
            logger?.debug("Transmission paused for $pause more ms, not sending ${signals.size} signals")
            return failure(TransmissionException.Paused(pause))
        }
        return try {
            val client = telemetryClientFactory.create(
                configuration.apiBaseURL,
                configuration.showDebugLogs,
                configuration.namespace,
                logger,
            )
            client.send(signals)
            broadcastTimer?.resetBackoff()
            success(Unit)
        } catch (e: SerializationException) {
            logger?.error("Failed to encode ${signals.size} signals, dropping batch: $e")
            broadcastTimer?.resetBackoff()
            success(Unit)
        } catch (e: TransmissionException.Rejected) {
            logger?.error("Dropping ${signals.size} signals: ${e.message}")
            broadcastTimer?.resetBackoff()
            success(Unit)
        } catch (e: TransmissionException.Retryable) {
            logger?.error("${e.message}, retrying ${signals.size} signals")
            e.retryAfter?.let { broadcastTimer?.pause(it) }
            failure(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger?.error("Failed to send signals due to an error $e ${e.stackTraceToString()}")
            failure(e)
        }
    }

    internal var broadcastTimer: TelemetryBroadcastTimer? = null

    private val signalsSentDuringInstall = mutableListOf<() -> Unit>()
    private var isInstallingProviders = false

    private fun installProviders(context: Context?) {
        synchronized(signalsSentDuringInstall) {
            isInstallingProviders = true
        }
        sessionManager?.let { session -> runProvider(session, Unit) { session.register(context, this) } }
        for (provider in providers) {
            logger?.debug("Installing provider ${provider::class}.")
            runProvider(provider, Unit) { provider.register(context, this) }
        }
        runProvider(identityProvider, Unit) { identityProvider.register(context, this) }
        val heldSignals = synchronized(signalsSentDuringInstall) {
            isInstallingProviders = false
            signalsSentDuringInstall.toList().also { signalsSentDuringInstall.clear() }
        }
        for (addSignal in heldSignals) {
            try {
                addSignal()
            } catch (e: Exception) {
                logger?.error("Failed to enqueue a signal sent during provider registration: $e ${e.stackTraceToString()}")
            }
        }
    }

    private inline fun <T> runProvider(provider: Any, fallback: T, block: () -> T): T =
        runProvider(provider, logger, fallback, block)

    private fun createSignal(
        signalType: String,
        clientUser: String? = null,
        additionalPayload: Map<String, Any> = emptyMap(),
        floatValue: Double?
    ): Signal {
        var enrichedPayload = additionalPayload
        sessionManager?.let { session ->
            enrichedPayload = runProvider(session, enrichedPayload) { session.enrich(signalType, clientUser, enrichedPayload) }
        }
        for (provider in this.providers) {
            enrichedPayload = runProvider(provider, enrichedPayload) { provider.enrich(signalType, clientUser, enrichedPayload) }
        }

        var signalTransform = SignalTransform(signalType, clientUser, enrichedPayload, floatValue)
        sessionManager?.let { session ->
            signalTransform = runProvider(session, signalTransform) { session.transform(signalTransform) }
        }
        for (provider in this.providers) {
            signalTransform = runProvider(provider, signalTransform) { provider.transform(signalTransform) }
        }
        return signalFromTransform(signalTransform)
    }

    private fun signalFromTransform(signalTransform: SignalTransform): Signal {
        val userValue = runProvider(identityProvider, signalTransform.clientUser ?: configuration.defaultUser ?: "") {
            identityProvider.calculateIdentity(signalTransform.clientUser, configuration.defaultUser)
        }

        val userValueWithSalt = userValue + (configuration.salt ?: "")
        val hashedUser = hashString(userValueWithSalt)

        val payload = signalTransform.additionalPayload.toPayload(logger).toMutableMap()
        for (provider in this.providers) {
            val typedProvider = provider as? TelemetryDeckTypedProvider ?: continue
            val typedPayload = runProvider(provider, emptyMap()) {
                typedProvider.enrichTyped(signalTransform.signalType, signalTransform.clientUser)
            }
            for ((key, value) in typedPayload) {
                if (!payload.containsKey(key)) {
                    payload[key] = value
                }
            }
        }

        val signal = Signal(
            appID = configuration.telemetryAppID,
            type = signalTransform.signalType,
            clientUser = hashedUser,
            payload = JsonObject(payload),
            isTestMode = configuration.testMode.toString().lowercase(),
            floatValue = signalTransform.floatValue
        )
        signal.sessionID = this.sessionManager?.let { session -> runProvider(session, null) { session.getCurrentSessionID() } }?.toString()
        logger?.debug("Created a signal ${signal.type}, session ${signal.sessionID}, test ${signal.isTestMode}")
        return signal
    }

    private fun hashString(input: String, algorithm: String = "SHA-256"): String {
        return MessageDigest.getInstance(algorithm)
            .digest(input.toByteArray())
            .fold("") { str, it -> str + "%02x".format(it) }
    }

    private fun mergeMapsWithOverwrite(map1: Map<String, Any>, map2: Map<String, Any>): Map<String, Any> {
        val result = mutableMapOf<String, Any>()
        result.putAll(map1)
        result.putAll(map2)
        return result
    }

    companion object : TelemetryDeckClient, TelemetryDeckSignalProcessor {
        internal val defaultTelemetryProviders: List<TelemetryDeckProvider>
            get() = buildList {
                add(EnvironmentParameterProvider())
                add(PlatformContextProvider())
                add(AccessibilityProvider())
                add(CalendarParameterProvider())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    add(DisplayParameterProvider())
                }
            }
        internal val alwaysOnProviders: List<TelemetryDeckProvider>
            get() = listOf(DurationSignalTrackerProvider(), HeartbeatTrackerProvider())

        // [TelemetryDeck] singleton
        @Volatile
        internal var instance: TelemetryDeck? = null

        private fun missingInstance(operation: String): Nothing? {
            TelemetryManagerDebugLogger.error(
                "TelemetryDeck.$operation called before initialization. Call TelemetryDeck.start(context, Builder()...) in Application.onCreate() to enable telemetry."
            )
            return null
        }

        private inline fun <T> requireInstance(operation: String, block: (TelemetryDeck) -> T): T? {
            val current = getInstance() ?: return missingInstance(operation)
            return block(current)
        }

        /**
         * Builds and starts the application instance of [TelemetryDeck].
         * Calling this method multiple times has no effect.
         */
        fun start(context: Context, builder: Builder): TelemetryDeck {
            val knownInstance = instance
            if (knownInstance != null) {
                return knownInstance
            }

            return synchronized(this) {
                val syncedInstance = instance
                if (syncedInstance != null) {
                    syncedInstance
                } else {
                    val newInstance = builder.build(context)
                    instance = newInstance
                    newInstance
                }
            }
        }

        /**
         * Shuts down the current instance of [TelemetryDeck].
         *
         */
        fun stop() {
            synchronized(this) {
                val manager = instance
                    ?: // nothing to do
                    return
                instance = null
                manager.broadcastTimer?.stop()
                for (provider in manager.providers) {
                    manager.runProvider(provider, Unit) { provider.stop() }
                }
                manager.runProvider(manager.identityProvider, Unit) { manager.identityProvider.stop() }
                manager.sessionManager?.let { session -> manager.runProvider(session, Unit) { session.stop() } }
                (manager.cache as? PersistentSignalCache)?.stop()
            }
        }

        /**
         * Retrieves the current instance of the `TelemetryDeck` singleton if available.
         * If no instance exists, this method returns `null`.
         *
         * @return The current `TelemetryDeck` instance, or `null` if no instance is available.
         */
        fun getInstance(): TelemetryDeck? {
            val knownInstance = instance
            if (knownInstance != null) {
                return knownInstance
            }
            return null
        }

        override fun newSession(sessionID: UUID) {
            requireInstance("newSession") { it.newSession(sessionID) }
        }

        override fun newDefaultUser(user: String?) {
            requireInstance("newDefaultUser") { it.newDefaultUser(user) }
        }

        override fun navigate(sourcePath: String, destinationPath: String, clientUser: String?) {
            requireInstance("navigate") { it.navigate(sourcePath, destinationPath, clientUser = clientUser) }
        }

        override fun navigate(destinationPath: String, customUserID: String?) {
            requireInstance("navigate") { it.navigate(destinationPath, customUserID = customUserID) }
        }

        override fun acquiredUser(
            channel: String,
            params: Map<String, Any>,
            customUserID: String?
        ) {
            requireInstance("acquiredUser") { it.acquiredUser(channel, params, customUserID) }
        }

        override fun leadStarted(
            leadId: String,
            params: Map<String, Any>,
            customUserID: String?
        ) {
            requireInstance("leadStarted") { it.leadStarted(leadId, params, customUserID) }
        }

        override fun leadConverted(
            leadId: String,
            params: Map<String, Any>,
            customUserID: String?
        ) {
            requireInstance("leadConverted") { it.leadConverted(leadId, params, customUserID) }
        }

        override fun onboardingCompleted(
            params: Map<String, Any>,
            customUserID: String?
        ) {
            requireInstance("onboardingCompleted") { it.onboardingCompleted(params, customUserID) }
        }

        override fun coreFeatureUsed(
            featureName: String,
            params: Map<String, Any>,
            customUserID: String?
        ) {
            requireInstance("coreFeatureUsed") { it.coreFeatureUsed(featureName, params, customUserID) }
        }

        override fun paywallShown(
            reason: String,
            params: Map<String, Any>,
            customUserID: String?
        ) {
            requireInstance("paywallShown") { it.paywallShown(reason, params, customUserID) }
        }

        override fun referralSent(
            receiversCount: Int,
            kind: String?,
            params: Map<String, Any>,
            customUserID: String?
        ) {
            requireInstance("referralSent") { it.referralSent(receiversCount, kind, params, customUserID) }
        }

        override fun userRatingSubmitted(
            rating: Int,
            comment: String?,
            params: Map<String, Any>,
            customUserID: String?
        ) {
            requireInstance("userRatingSubmitted") { it.userRatingSubmitted(rating, comment, params, customUserID) }
        }

        override fun errorOccurred(
            id: String,
            category: ErrorCategory?,
            message: String?,
            parameters: Map<String, Any>,
            floatValue: Double?,
            customUserID: String?
        ) {
            requireInstance("errorOccurred") { it.errorOccurred(id, category, message, parameters, floatValue, customUserID) }
        }

        override suspend fun send(
            signalType: String,
            clientUser: String?,
            additionalPayload: Map<String, Any>,
            floatValue: Double?
        ): Result<Unit> {
            val current = getInstance() ?: run {
                missingInstance("send")
                return failure(IllegalStateException("TelemetryDeck not initialized"))
            }
            return current.send(signalType, clientUser, additionalPayload, floatValue)
        }

        override suspend fun sendAll(signals: List<Signal>): Result<Unit> {
            val current = getInstance() ?: run {
                missingInstance("sendAll")
                return failure(IllegalStateException("TelemetryDeck not initialized"))
            }
            return current.sendAll(signals)
        }

        override suspend fun flush() {
            requireInstance("flush") { it.flush() }
        }

        override fun processSignal(
            signalName: String,
            params: Map<String, Any>,
            floatValue: Double?,
            customUserID: String?
        ) {
            requireInstance("processSignal") { it.processSignal(signalName, params, floatValue, customUserID) }
        }

        override fun resetSession(sessionID: UUID) {
            newSession(sessionID)
        }

        override fun signal(
            signalName: String,
            params: Map<String, Any>,
            floatValue: Double?,
            customUserID: String?
        ) {
            requireInstance("signal") { it.signal(signalName, params, floatValue, customUserID) }
        }

        override fun signal(
            signalName: String,
            customUserID: String?,
            params: Map<String, Any>
        ) {
            requireInstance("signal") { it.signal(signalName = signalName, customUserID = customUserID, params = params) }
        }

        override fun startDurationSignal(signalName: String, parameters: Map<String, Any>, includeBackgroundTime: Boolean) {
            requireInstance("startDurationSignal") { it.startDurationSignal(signalName, parameters, includeBackgroundTime) }
        }

        override fun stopAndSendDurationSignal(
            signalName: String,
            parameters: Map<String, Any>,
            floatValue: Double?,
            customUserID: String?
        ) {
            requireInstance("stopAndSendDurationSignal") { it.stopAndSendDurationSignal(signalName, parameters, floatValue, customUserID) }
        }

        override fun startHeartbeatEvents(frequency: HeartbeatFrequency) {
            requireInstance("startHeartbeatEvents") { it.startHeartbeatEvents(frequency) }
        }

        override fun stopHeartbeatEvents() {
            requireInstance("stopHeartbeatEvents") { it.stopHeartbeatEvents() }
        }

        override fun purchaseCompleted(
            event: PurchaseEvent,
            countryCode: String,
            productID: String,
            purchaseType: PurchaseType,
            priceAmountMicros: Long,
            currencyCode: String,
            offerID: String?,
            params: Map<String, Any>,
            customUserID: String?
        ) {
            requireInstance("purchaseCompleted") {
                it.purchaseCompleted(
                    event,
                    countryCode,
                    productID,
                    purchaseType,
                    priceAmountMicros,
                    currencyCode,
                    offerID,
                    params,
                    customUserID
                )
            }
        }

        override val signalCache: SignalCache?
            get() = getInstance()?.signalCache

        override val storage: TelemetryStorage?
            get() = getInstance()?.storage

        override val debugLogger: DebugLogger?
            get() = getInstance()?.debugLogger
        override val sessionID: UUID?
            get() = getInstance()?.sessionID

        override val configuration: TelemetryManagerConfiguration?
            get() = getInstance()?.configuration
    }


    data class Builder(
        private var configuration: TelemetryManagerConfiguration? = null,
        private var providers: List<TelemetryDeckProvider>? = null,
        private var additionalProviders: MutableList<TelemetryDeckProvider>? = null,
        private var appID: UUID? = null,
        private var defaultUser: String? = null,
        private var sessionID: UUID? = null,
        private var testMode: Boolean? = null,
        private var showDebugLogs: Boolean? = null,
        private var sendNewSessionBeganSignal: Boolean? = null,
        private var apiBaseURL: URL? = null,
        private var logger: DebugLogger? = null,
        private var salt: String? = null,
        private var identityProvider: TelemetryDeckIdentityProvider? = null,
        private var sessionProvider: TelemetryDeckSessionManagerProvider? = null,
        private var telemetryClientFactory: TelemetryApiClientFactory? = null,
        private var signalCache: SignalCache? = null,
        private var storage: TelemetryStorage? = null,
        private var namespace: String? = null,
        private var transmitInterval: Long? = null,
        private var maxBackoffInterval: Long? = null,
        private var inMemoryOnly: Boolean = false,
    ) {
        /**
         * Set the [TelemetryDeck] configuration.
         * Use this method to directly set all configuration fields and bypass any default values.
         *
         */
        fun configuration(config: TelemetryManagerConfiguration) = apply {
            this.configuration = config
        }

        /**
         * Override the default set of TelemetryProviders.
         */
        fun providers(providerList: List<TelemetryDeckProvider>) =
            apply { this.providers = providerList }

        /**
         * Append a custom [TelemetryDeckProvider] which can produce or enrich signals
         */
        fun addProvider(provider: TelemetryDeckProvider) = apply {
            if (additionalProviders == null) {
                additionalProviders = mutableListOf()
            }
            additionalProviders?.add(provider)
        }

        fun appID(id: String) = apply {
            appID(UUID.fromString(id))
        }

        fun appID(id: UUID) = apply {
            appID = id
        }

        fun sendNewSessionBeganSignal(sendNewSessionBeganSignal: Boolean) = apply {
            this.sendNewSessionBeganSignal = sendNewSessionBeganSignal
        }

        fun baseURL(url: URL) = apply {
            apiBaseURL = url
        }

        fun baseURL(url: String) = apply {
            apiBaseURL = URL(url)
        }

        fun defaultUser(user: String) = apply {
            this.defaultUser = user
        }

        fun sessionID(sessionID: UUID) = apply {
            this.sessionID = sessionID
        }

        fun testMode(testMode: Boolean) = apply {
            this.testMode = testMode
        }

        fun showDebugLogs(showDebugLogs: Boolean) = apply {
            this.showDebugLogs = showDebugLogs
        }

        fun inMemoryOnly(enabled: Boolean) = apply {
            this.inMemoryOnly = enabled
        }

        fun salt(salt: String?) = apply {
            this.salt = salt
        }

        fun identityProvider(identityProvider: TelemetryDeckIdentityProvider) = apply {
            this.identityProvider = identityProvider
        }

        fun sessionProvider(sessionManagerProvider: TelemetryDeckSessionManagerProvider?) = apply {
            this.sessionProvider = sessionManagerProvider
        }

        fun apiClientFactory(factory: TelemetryApiClientFactory) = apply {
            this.telemetryClientFactory = factory
        }

        fun signalCache(cache: SignalCache) = apply {
            this.signalCache = cache
        }

        fun storage(storage: TelemetryStorage) = apply {
            this.storage = storage
        }

        fun transmitInterval(intervalMs: Long) = apply {
            require(intervalMs > 0) { "intervalMs must be greater than zero" }
            this.transmitInterval = intervalMs
        }

        fun maxBackoffInterval(intervalMs: Long) = apply {
            require(intervalMs > 0) { "intervalMs must be greater than zero" }
            this.maxBackoffInterval = intervalMs
        }

        /**
         * Provide a custom logger implementation to be used by [TelemetryDeck] when logging internal messages.
         */
        fun logger(debugLogger: DebugLogger?) = apply {
            this.logger = debugLogger
        }

        /**
         * Set the TelemetryDeck namespace of your organization.
         */
        fun namespace(namespace: String) = apply {
            this.namespace = namespace
        }

        fun build(context: Context?): TelemetryDeck {
            var config = this.configuration
            val appID = this.appID
            // check if configuration is already set or create a new instance using appID
            val initConfiguration = config == null
            val namespace = this.namespace
            if (config == null) {
                if (appID == null) {
                    throw Exception("AppID must be set.")
                }
                if (namespace == null) {
                    throw Exception("Namespace must be set.")
                }
                config = TelemetryManagerConfiguration(appID, namespace)
            } else if (namespace != null) {
                config.namespace = namespace
            }
            config.validate()

            // check if providers have been provided or use a default list
            var providers = this.providers
            if (providers == null) {
                providers = defaultTelemetryProviders
            }
            providers = providers + alwaysOnProviders
            // check for additional providers that should be appended
            if (additionalProviders != null) {
                providers = providers + (additionalProviders?.toList() ?: listOf())
            }


            // optional fields
            val defaultUser = this.defaultUser
            if (defaultUser != null) {
                config.defaultUser = defaultUser
            }

            val testMode = this.testMode
            if (testMode != null) {
                config.testMode = testMode
            } else {
                // do not change testMode if it was provided through a configuration object
                if (initConfiguration) {
                    config.testMode = 0 != (context?.applicationInfo?.flags
                        ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE
                }
            }

            val salt = this.salt
            if (salt != null) {
                config.salt = salt
            }

            val showDebugLogs = this.showDebugLogs
            if (showDebugLogs != null) {
                config.showDebugLogs = showDebugLogs
            }

            val logger: DebugLogger = this.logger ?: TelemetryManagerDebugLogger
            logger.configure(config.showDebugLogs)

            val apiBaseURL = this.apiBaseURL
            if (apiBaseURL != null) {
                config.apiBaseURL = apiBaseURL
            }

            val sendNewSessionBeganSignal = sendNewSessionBeganSignal
            if (sendNewSessionBeganSignal != null) {
                config.sendNewSessionBeganSignal = sendNewSessionBeganSignal
            }

            val useInMemoryOnly = inMemoryOnly || context == null
            if (context == null && !inMemoryOnly) {
                logger.error(
                    "build() was called without a Context. Falling back to in-memory-only mode: " +
                        "signals, user identity, and session data will not be persisted."
                )
            }

            val manager = TelemetryDeck(config, providers)
            manager.logger = logger

            if (telemetryClientFactory != null) {
                manager.telemetryClientFactory = telemetryClientFactory as TelemetryApiClientFactory
            }

            val broadcaster = TelemetryBroadcastTimer(
                manager = WeakReference(manager),
                debugLogger = WeakReference(manager.logger),
                transmitInterval = this.transmitInterval ?: 10_000L,
                maxBackoffInterval = this.maxBackoffInterval ?: 300_000L,
            )
            manager.broadcastTimer = broadcaster

            if (signalCache != null) {
                manager.cache = signalCache
            } else if (useInMemoryOnly) {
                manager.cache = MemorySignalCache()
            } else {
                manager.cache = PersistentSignalCache(context.cacheDir, logger)
            }

            manager.storage = this.storage
                ?: if (useInMemoryOnly) InMemoryStorage() else PersistentStorage(context.filesDir, logger)

            val userIdentityProvider = this.identityProvider
            if (userIdentityProvider != null) {
                manager.identityProvider = userIdentityProvider
            }

            val customSessionProvider = this.sessionProvider
            manager.sessionManager = customSessionProvider
                ?: if (useInMemoryOnly) MemorySessionProvider() else SessionTrackingSignalProvider()
            val sessionID = this.sessionID
            if (sessionID != null) {
                manager.sessionManager?.setFirstSessionID(sessionID)
            }

            // providers must be installed at the end to allow them access to cache and full signal processing
            manager.installProviders(context)

            // start signal broadcast
            broadcaster.start()

            return manager
        }
    }
}
