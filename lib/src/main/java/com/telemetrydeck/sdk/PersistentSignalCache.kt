package com.telemetrydeck.sdk

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class PersistentSignalCache(
    private val cacheLimit: Int = 10_000,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private var signalQueue: MutableList<Signal> = mutableListOf(),
) : SignalCache {
    val cacheFileName: String = "telemetrydeck.json"
    private var file: File? = null
    private var logger: DebugLogger? = null

    private val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher + loggingExceptionHandler { logger })
    private val saveRequests = Channel<Unit>(Channel.CONFLATED)
    private val fileLock = Any()
    private var isStopped = false
    private var version = 0L
    private var savedVersion = -1L

    init {
        require(cacheLimit > 0) { "cacheLimit must be greater than zero" }
        ioScope.launch {
            for (request in saveRequests) {
                saveSignals()
            }
        }
    }

    constructor(
        cacheDir: File,
        logger: DebugLogger?,
        cacheLimit: Int = 10_000,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    ) : this(cacheLimit = cacheLimit, ioDispatcher = ioDispatcher) {
        this.logger = logger
        if (!cacheDir.isDirectory) {
            logger?.error("Expected a folder but received a file instead.")
            return
        }
        cacheDir.listFiles { f -> f.name.startsWith(cacheFileName) && f.name.endsWith(".tmp") }?.forEach { it.delete() }
        val writeFile = File(cacheDir, cacheFileName)
        logger?.debug("Using signal cache at ${writeFile.absolutePath}.")
        if (writeFile.exists()) {
            logger?.debug("Detected existing signal cache, attempting to parse...")
            try {
                val content = writeFile.readText()
                val oldSignals: List<Signal> = Json.decodeFromString(content)
                val trimmed = if (oldSignals.size > cacheLimit) {
                    logger?.debug("Restored cache exceeds cacheLimit ($cacheLimit), dropping ${oldSignals.size - cacheLimit} oldest signals")
                    oldSignals.takeLast(cacheLimit)
                } else {
                    oldSignals
                }
                logger?.debug("Restoring ${trimmed.count()} signals from cache.")
                signalQueue.addAll(trimmed)
            } catch (e: Exception) {
                logger?.error("Failed to parse signal cache: $e ${e.stackTraceToString()}")
            }
        }
        file = writeFile
        scheduleSave()
    }

    override fun add(signal: Signal) {
        synchronized(this) {
            if (isStopped) {
                rejectSignals(1)
                return
            }
            version++
            if (signalQueue.size >= cacheLimit) {
                val overflow = signalQueue.size - cacheLimit + 1
                repeat(overflow) { signalQueue.removeAt(0) }
            }
            signalQueue.add(signal)
        }
        scheduleSave()
    }

    override fun addAll(signals: List<Signal>) {
        if (signals.isEmpty()) return
        synchronized(this) {
            if (isStopped) {
                rejectSignals(signals.size)
                return
            }
            version++
            signalQueue.addAll(signals)
            if (signalQueue.size > cacheLimit) {
                val overflow = signalQueue.size - cacheLimit
                repeat(overflow) { signalQueue.removeAt(0) }
            }
        }
        scheduleSave()
    }

    override fun empty(): List<Signal> {
        val items: List<Signal>
        synchronized(this) {
            items = signalQueue.toList()
            signalQueue = mutableListOf()
            version++
        }
        scheduleSave()
        return items
    }

    override fun count(): Int = synchronized(this) { signalQueue.count() }

    private fun scheduleSave() {
        saveRequests.trySend(Unit)
    }

    private fun rejectSignals(count: Int) {
        logger?.error("Signal cache is stopped, dropping $count signals")
    }

    /**
     * Stops this instance from accepting signals.
     *
     *
     */
    internal fun stop() {
        val snapshot: List<Signal>
        val snapshotVersion: Long
        synchronized(this) {
            if (isStopped) return
            isStopped = true
            snapshot = signalQueue.toList()
            snapshotVersion = version
        }
        saveRequests.close()
        val isSaved = synchronized(fileLock) { savedVersion >= snapshotVersion }
        if (!isSaved) {
            writeSignals(snapshot, snapshotVersion)
        }
    }

    private fun saveSignals() {
        val snapshot: List<Signal>
        val snapshotVersion: Long
        synchronized(this) {
            if (isStopped) return
            snapshot = signalQueue.toList()
            snapshotVersion = version
        }
        writeSignals(snapshot, snapshotVersion)
    }

    /**
     * Writes [snapshot] to a temporary file and moves it over the cache file, unless a snapshot at least as recent was saved in the meantime.
     */
    private fun writeSignals(snapshot: List<Signal>, snapshotVersion: Long) {
        val target = file ?: return
        try {
            target.parentFile?.mkdirs()
            val json = Json.encodeToString(snapshot)
            val temp = File.createTempFile(cacheFileName, ".tmp", target.parentFile)
            try {
                FileOutputStream(temp).use { stream ->
                    stream.write(json.toByteArray())
                    stream.fd.sync()
                }
                synchronized(fileLock) {
                    if (snapshotVersion <= savedVersion) return
                    if (!temp.renameTo(target)) {
                        throw IOException("Failed to replace ${target.absolutePath}")
                    }
                    savedVersion = snapshotVersion
                }
            } finally {
                temp.delete()
            }
        } catch (e: Exception) {
            logger?.error("Failed to save signal cache: $e ${e.stackTraceToString()}")
        }
    }
}
