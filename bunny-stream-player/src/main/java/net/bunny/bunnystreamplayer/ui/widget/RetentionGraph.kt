package net.bunny.bunnystreamplayer.ui.widget

import net.bunny.bunnystreamplayer.model.RetentionGraphEntry

/** A point of the retention graph, in the time bar's pixels. */
internal data class RetentionGraphPoint(
    val x: Float,
    val y: Float
)

/**
 * Scales [data], sorted by position, to a chart of [width] by [height] pixels that starts at [left].
 * The highest value touches the top of the chart.
 *
 * Empty when there is no graph to draw: the chart has no room, all the points share one position
 * (a heatmap with a single value does), or no value is above zero.
 */
internal fun retentionGraphPoints(
    data: List<RetentionGraphEntry>,
    left: Int,
    width: Int,
    height: Int
): List<RetentionGraphPoint> {
    if (data.isEmpty() || width <= 0 || height <= 0) return emptyList()

    val startX = data.first().x
    val axesSpan = data.last().x - startX
    val maxY = data.maxOf { it.y }
    if (axesSpan <= 0 || maxY <= 0) return emptyList()

    val scaleY = height / maxY.toFloat()
    return data.map { entry ->
        RetentionGraphPoint(
            x = ((entry.x - startX) * width / axesSpan + left).toFloat(),
            y = height - entry.y * scaleY
        )
    }
}
