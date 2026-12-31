package net.bunny.bunnystreamplayer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.bunny.bunnystreamplayer.model.RetentionGraphEntry
import net.bunny.bunnystreamplayer.ui.widget.BunnyTimeBar
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Lays out and draws a real [BunnyTimeBar] with the retention graphs and sizes that used to break it. */
@RunWith(AndroidJUnit4::class)
class BunnyTimeBarInstrumentedTest {

    @Test
    fun aGraphWithOnePointDoesNotCrash() = onMainThread {
        val bar = timeBar()
        bar.retentionGraphData = listOf(RetentionGraphEntry(0, 100))
        bar.layoutAt(WIDTH, HEIGHT)

        assertTrue(bar.render().sameAs(barWithoutGraph().render()))
    }

    @Test
    fun aGraphWithAllPointsAtTheSamePositionDoesNotCrash() = onMainThread {
        val bar = timeBar()
        bar.retentionGraphData = listOf(RetentionGraphEntry(5, 100), RetentionGraphEntry(5, 40))
        bar.layoutAt(WIDTH, HEIGHT)

        assertTrue(bar.render().sameAs(barWithoutGraph().render()))
    }

    @Test
    fun aBarWithoutRoomForTheGraphDoesNotCrash() = onMainThread {
        val bar = timeBar()
        bar.retentionGraphData = GRAPH

        bar.layoutAt(WIDTH, 0)
        bar.layoutAt(WIDTH, 10)
        bar.layoutAt(0, HEIGHT)
    }

    @Test
    fun theGraphComesBackOnceThereIsRoomForIt() = onMainThread {
        val bar = timeBar()
        bar.retentionGraphData = GRAPH
        bar.layoutAt(WIDTH, 0)
        bar.layoutAt(WIDTH, HEIGHT)

        assertTrue(bar.render().sameAs(barWithGraph().render()))
        assertFalse(bar.render().sameAs(barWithoutGraph().render()))
    }

    @Test
    fun aVideoWithoutAGraphClearsThePreviousOne() = onMainThread {
        val bar = barWithGraph()
        bar.retentionGraphData = emptyList()

        assertTrue(bar.render().sameAs(barWithoutGraph().render()))
    }

    @Test
    fun aNewLayoutReplacesTheGraphOfTheOldSize() = onMainThread {
        val bar = barWithGraph()
        bar.layoutAt(WIDTH / 2, HEIGHT)
        bar.layoutAt(WIDTH, HEIGHT)

        assertTrue(bar.render().sameAs(barWithGraph().render()))
    }

    private fun barWithGraph() = timeBar().apply {
        layoutAt(WIDTH, HEIGHT)
        retentionGraphData = GRAPH
    }

    private fun barWithoutGraph() = timeBar().apply { layoutAt(WIDTH, HEIGHT) }

    private fun timeBar() =
        BunnyTimeBar(InstrumentationRegistry.getInstrumentation().targetContext, null)

    private fun View.layoutAt(width: Int, height: Int) {
        measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, width, height)
    }

    private fun View.render(): Bitmap =
        Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    private fun onMainThread(block: () -> Unit) {
        var failure: Throwable? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            failure = runCatching(block).exceptionOrNull()
        }
        failure?.let { throw it }
    }

    private companion object {
        const val WIDTH = 1000
        const val HEIGHT = 300
        val GRAPH = listOf(100, 80, 30, 60, 20).mapIndexed { x, y -> RetentionGraphEntry(x, y) }
    }
}
