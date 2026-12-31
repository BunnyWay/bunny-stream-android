package net.bunny.bunnystreamplayer.ui.widget

import net.bunny.bunnystreamplayer.model.RetentionGraphEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class RetentionGraphTest {

    @Test
    fun `points spread over the chart, with the highest value at the top`() {
        val points = graph(entry(0, 50), entry(1, 100), entry(2, 0), left = 10, width = 200, height = 40)

        assertEquals(
            listOf(
                RetentionGraphPoint(10f, 20f),
                RetentionGraphPoint(110f, 0f),
                RetentionGraphPoint(210f, 40f),
            ),
            points,
        )
    }

    @Test
    fun `the graph starts at the first position, whatever it is`() {
        val points = graph(entry(5, 100), entry(10, 100), width = 200)

        assertEquals(listOf(0f, 200f), points.map { it.x })
    }

    @Test
    fun `no data gives no graph`() {
        assertEquals(NO_GRAPH, graph())
    }

    @Test
    fun `a single point gives no graph instead of dividing by zero`() {
        assertEquals(NO_GRAPH, graph(entry(0, 100)))
    }

    @Test
    fun `points that share one position give no graph`() {
        assertEquals(NO_GRAPH, graph(entry(5, 100), entry(5, 40)))
    }

    @Test
    fun `values that are all zero give no graph`() {
        assertEquals(NO_GRAPH, graph(entry(0, 0), entry(1, 0)))
    }

    @Test
    fun `a chart without room gives no graph`() {
        val data = arrayOf(entry(0, 100), entry(1, 40))

        assertEquals(NO_GRAPH, graph(*data, width = 0))
        assertEquals(NO_GRAPH, graph(*data, height = 0))
        assertEquals(NO_GRAPH, graph(*data, height = -26))
    }

    private fun entry(x: Int, y: Int) = RetentionGraphEntry(x, y)

    private fun graph(
        vararg data: RetentionGraphEntry,
        left: Int = 0,
        width: Int = 100,
        height: Int = 40,
    ) = retentionGraphPoints(data.toList(), left, width, height)

    private companion object {
        val NO_GRAPH = emptyList<RetentionGraphPoint>()
    }
}
