package net.bunny.bunnystreamplayer.cmcd

import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * Delivers one batch of CMCD event records. Called on the sender's background executor, so it may
 * block. Returns true when the batch is done with (accepted, or rejected for good) and false when it
 * should be retried later.
 */
internal fun interface CmcdBeaconTransport {
    fun post(body: String): Boolean
}

/**
 * Buffers CMCD v2 event-mode records and sends them in batches, one record per line.
 *
 *  - An urgent record (`ps`, `e`) flushes at once; the rest wait for the next [flush] (the 30 s
 *    heartbeat, a pause, the end of the playback).
 *  - A failed batch goes back to the front of the buffer, in order, and is retried with the next
 *    flush.
 *  - The buffer is bounded: past [maxBuffered] records the oldest are dropped, so a long outage
 *    costs memory once, not forever.
 *  - One batch is in flight at a time. When it succeeds the sender drains what is left, including
 *    records that came in meanwhile; when it fails, everything waits for the next flush.
 *
 * Thread-safe: records may come from the player thread while a batch completes on [executor].
 */
internal class CmcdBeaconSender(
    private val transport: CmcdBeaconTransport,
    private val executor: Executor,
    private val maxBuffered: Int = DEFAULT_MAX_BUFFERED,
    private val maxBatch: Int = DEFAULT_MAX_BATCH,
) {
    private val lock = Any()
    private val buffer = ArrayDeque<String>()
    private var inFlight = false

    /** Records dropped because the buffer was full. */
    var dropped: Long = 0L
        private set

    /** Records waiting to be sent (not counting a batch in flight). */
    val buffered: Int
        get() = synchronized(lock) { buffer.size }

    fun enqueue(record: String, urgent: Boolean) {
        synchronized(lock) {
            buffer.addLast(record)
            trim()
        }
        if (urgent) flush()
    }

    /** Sends what is buffered: one batch now, the rest in follow-up batches. */
    fun flush() {
        val batch: List<String>
        synchronized(lock) {
            // The batch in flight drains the rest when it succeeds.
            if (inFlight || buffer.isEmpty()) return
            batch = List(minOf(maxBatch, buffer.size)) { buffer.removeFirst() }
            inFlight = true
        }
        try {
            executor.execute { send(batch) }
        } catch (e: RejectedExecutionException) {
            // The executor was shut down (player released): keep the batch, never crash the caller,
            // which may be the executor's own thread draining the backlog.
            synchronized(lock) {
                inFlight = false
                for (record in batch.asReversed()) buffer.addFirst(record)
                trim()
            }
        }
    }

    private fun send(batch: List<String>) {
        val done = runCatching { transport.post(batch.joinToString("\n")) }.getOrDefault(false)
        val more: Boolean
        synchronized(lock) {
            inFlight = false
            if (!done) {
                // Back to the front, oldest first, so a retry keeps the original order.
                for (record in batch.asReversed()) buffer.addFirst(record)
                trim()
            }
            // After a failure, wait for the next flush instead of hammering a dead endpoint; after a
            // success, drain what is left (a backlog bigger than one batch, or records that came in
            // while this batch was in flight).
            more = done && buffer.isNotEmpty()
        }
        if (more) flush()
    }

    private fun trim() {
        while (buffer.size > maxBuffered) {
            buffer.removeFirst()
            dropped += 1
        }
    }

    internal companion object {
        const val DEFAULT_MAX_BUFFERED = 500
        const val DEFAULT_MAX_BATCH = 100
    }
}
