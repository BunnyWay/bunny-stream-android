package net.bunny.bunnystreamplayer.cmcd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/** Batching, retry and the bounded buffer of [CmcdBeaconSender], with a hand-driven executor. */
class CmcdBeaconSenderTest {

    /** Runs submitted tasks only when [runAll] is called, so "in flight" can be observed. */
    private class ManualExecutor : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }

        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    private val posted = mutableListOf<String>()
    private var accept = true
    private val executor = ManualExecutor()

    private fun sender(maxBuffered: Int = 500, maxBatch: Int = 100) = CmcdBeaconSender(
        transport = { body -> posted += body; accept },
        executor = executor,
        maxBuffered = maxBuffered,
        maxBatch = maxBatch,
    )

    @Test
    fun `non-urgent records wait, an urgent one flushes everything in order, one record per line`() {
        val s = sender()
        s.enqueue("a", urgent = false)
        s.enqueue("b", urgent = false)
        executor.runAll()
        assertTrue(posted.isEmpty())
        s.enqueue("c", urgent = true)
        executor.runAll()
        assertEquals(listOf("a\nb\nc"), posted)
        assertEquals(0, s.buffered)
    }

    @Test
    fun `flush with nothing buffered sends nothing`() {
        sender().flush()
        executor.runAll()
        assertTrue(posted.isEmpty())
    }

    @Test
    fun `a failed batch is kept in order and retried on the next flush`() {
        val s = sender()
        accept = false
        s.enqueue("a", urgent = false)
        s.enqueue("b", urgent = true)
        executor.runAll()
        assertEquals(2, s.buffered)
        s.enqueue("c", urgent = false)
        accept = true
        s.flush()
        executor.runAll()
        assertEquals(listOf("a\nb", "a\nb\nc"), posted)
        assertEquals(0, s.buffered)
    }

    @Test
    fun `a transport that throws counts as a failure`() {
        val s = CmcdBeaconSender(transport = { error("boom") }, executor = executor)
        s.enqueue("a", urgent = true)
        executor.runAll()
        assertEquals(1, s.buffered)
    }

    @Test
    fun `past the limit the oldest records are dropped`() {
        val s = sender(maxBuffered = 3)
        for (r in listOf("1", "2", "3", "4", "5")) s.enqueue(r, urgent = false)
        assertEquals(2L, s.dropped)
        s.flush()
        executor.runAll()
        assertEquals(listOf("3\n4\n5"), posted)
    }

    @Test
    fun `a retried batch plus new records still respects the limit, dropping the oldest`() {
        val s = sender(maxBuffered = 3)
        accept = false
        s.enqueue("1", urgent = false)
        s.enqueue("2", urgent = true) // in flight: 1, 2
        s.enqueue("3", urgent = false)
        s.enqueue("4", urgent = false)
        executor.runAll() // fails: 1, 2 go back in front of 3, 4 -> 1 dropped
        assertEquals(1L, s.dropped)
        accept = true
        s.flush()
        executor.runAll()
        assertEquals("2\n3\n4", posted.last())
    }

    @Test
    fun `one batch in flight at a time, records that came in meanwhile go right after`() {
        val s = sender()
        s.enqueue("a", urgent = true) // in flight
        s.enqueue("b", urgent = true) // flush asked while in flight
        assertEquals(1, executor.tasks.size)
        executor.runAll()
        assertEquals(listOf("a", "b"), posted)
    }

    @Test
    fun `a shut-down executor keeps the records and does not throw`() {
        val s = CmcdBeaconSender(
            transport = { true },
            executor = { throw java.util.concurrent.RejectedExecutionException("shut down") },
        )
        s.enqueue("a", urgent = true)
        assertEquals(1, s.buffered)
    }

    @Test
    fun `a backlog bigger than a batch goes out in several batches`() {
        val s = sender(maxBatch = 2)
        for (r in listOf("1", "2", "3", "4", "5")) s.enqueue(r, urgent = false)
        s.flush()
        executor.runAll()
        assertEquals(listOf("1\n2", "3\n4", "5"), posted)
    }
}
