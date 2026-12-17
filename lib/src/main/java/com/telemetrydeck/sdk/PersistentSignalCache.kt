package com.telemetrydeck.sdk

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

private val pendingCacheWrites = ConcurrentHashMap<String, Job>()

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
    private var restoration: Job? = null
    private var stopping: Job? = null

    init {
        require(cacheLimit > 0) { "cacheLimit must be greater than zero" }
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
        val writeFile = File(cacheDir, cacheFileName)
        logger?.debug("Using signal cache at ${writeFile.absolutePath}.")
        file = writeFile
        val pendingWrite = pendingCacheWrites[writeFile.absolutePath]
        val restored = if (pendingWrite == null) {
            restoreSignals(writeFile)
            CompletableDeferred(Unit)
        } else {
            logger?.debug("Restoring signals once the stopped signal cache is written.")
            ioScope.launch {
                pendingWrite.join()
                restoreSignals(writeFile)
            }
        }
        restoration = restored
        ioScope.launch {
            restored.join()
            for (request in saveRequests) {
                saveSignals()
            }
        }
        scheduleSave()
    }

    private fun restoreSignals(writeFile: File) {
        writeFile.parentFile?.listFiles { f -> f.name.startsWith(cacheFileName) && f.name.endsWith(".tmp") }?.forEach { it.delete() }
        if (!writeFile.exists()) return
        logger?.debug("Detected existing signal cache, attempting to parse...")
        try {
            val content = writeFile.readText()
            val oldSignals: List<Signal> = Json.decodeFromString(content)
            logger?.debug("Restoring ${oldSignals.count()} signals from cache.")
            synchronized(this) {
                val merged = oldSignals + signalQueue
                if (merged.size > cacheLimit) {
                    logger?.debug("Restored cache exceeds cacheLimit ($cacheLimit), dropping ${merged.size - cacheLimit} oldest signals")
                }
                signalQueue = merged.takeLast(cacheLimit).toMutableList()
                version++
            }
        } catch (e: Exception) {
            logger?.error("Failed to parse signal cache: $e ${e.stackTraceToString()}")
        }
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
    internal fun stop(delivery: Job? = null): Job {
        val written = synchronized(this) {
            stopping?.let { return it }
            Job().also { stopping = it }
        }
        val target = file
        if (target == null) {
            stopAccepting()
            written.complete()
            return written
        }
        pendingCacheWrites[target.absolutePath] = written
        ioScope.launch {
            try {
                restoration?.join()
                writeSnapshot()
                delivery?.join()
                stopAccepting()
                writeSnapshot()
            } finally {
                pendingCacheWrites.remove(target.absolutePath, written)
                written.complete()
            }
        }
        return written
    }

    private fun stopAccepting() {
        synchronized(this) {
            isStopped = true
        }
        saveRequests.close()
    }

    private fun saveSignals() {
        if (synchronized(this) { isStopped }) return
        writeSnapshot()
    }

    private fun writeSnapshot() {
        val snapshot: List<Signal>
        val snapshotVersion: Long
        synchronized(this) {
            snapshot = signalQueue.toList()
            snapshotVersion = version
        }
        val isSaved = synchronized(fileLock) { savedVersion >= snapshotVersion }
        if (!isSaved) {
            writeSignals(snapshot, snapshotVersion)
        }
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
