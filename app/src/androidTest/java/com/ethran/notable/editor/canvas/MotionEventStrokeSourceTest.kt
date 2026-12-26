package com.ethran.notable.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.ethran.notable.data.db.StrokePoint
import com.ethran.notable.editor.drawing.drawBallPenStroke
import com.ethran.notable.editor.drawing.drawMarkerStroke
import com.ethran.notable.editor.utils.rawInputMaxPressure
import com.onyx.android.sdk.pen.data.TouchPointList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The stroke path for an ONYX device whose raw channel never opened. It cannot be driven on
 * such a device here, so what is pinned instead is the contract it has to meet for the
 * editor downstream to treat it like a firmware stroke: the points the pen actually visited,
 * pressure on the digitizer's scale, and the two things the firmware would otherwise be
 * enforcing — the rail's band and cancellation of interrupted strokes.
 */
@RunWith(AndroidJUnit4::class)
class MotionEventStrokeSourceTest {

    @Test
    fun sparseDiagonalAndStationaryTapSurviveCanvasRendering() {
        val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val target = Canvas(image)
        val points = listOf(StrokePoint(10f, 110f), StrokePoint(60f, 60f), StrokePoint(110f, 10f))
        for (draw in listOf(::drawBallPenStroke, ::drawMarkerStroke)) {
            image.eraseColor(Color.WHITE)
            draw(target, Paint().apply { color = Color.BLACK }, 5f, points)
            for (x in listOf(10, 35, 60, 85, 110)) {
                assertTrue("Missing diagonal ink at x=$x", image.getPixel(x, 120 - x) != Color.WHITE)
            }
            val tap = StrokePoint(12f, 16f)
            draw(target, Paint().apply { color = Color.BLACK }, 5f, listOf(tap, tap))
            assertTrue("Missing tap", image.getPixel(12, 16) != Color.WHITE)
        }
    }

    private val canvas = Rect(0, 0, 1000, 1000)

    /** Everything but a rail docked across the bottom 40px. */
    private val aboveTheRail = Rect(0, 0, 1000, 960)

    private var collected: TouchPointList? = null

    /**
     * The pen-down/pen-up bracket, recorded as it is called. The editor holds the view the stroke
     * is being drawn on between the two, so the order matters as much as the count: the stroke has
     * to be handed over while the view is still held. See
     * [com.ethran.notable.editor.InkViewport].
     */
    private val bracket = mutableListOf<String>()

    private val source = MotionEventStrokeSource(
        onStrokeFinished = {
            collected = it
            bracket += "finished"
        },
        onStrokeStarted = { bracket += "started" },
        onStrokeEnded = { bracket += "ended" },
    )

    private data class Pointer(
        val id: Int,
        val x: Float,
        val y: Float,
        val toolType: Int = MotionEvent.TOOL_TYPE_STYLUS,
        val pressure: Float = 0.5f,
    )

    /** [actionIndex] names which pointer the action is about, for the POINTER_ variants. */
    private fun event(
        action: Int,
        pointers: List<Pointer>,
        actionIndex: Int = 0,
        flags: Int = 0,
    ): MotionEvent {
        val properties = pointers.map {
            MotionEvent.PointerProperties().apply {
                id = it.id
                toolType = it.toolType
            }
        }
        val coords = pointers.map {
            MotionEvent.PointerCoords().apply {
                x = it.x
                y = it.y
                pressure = it.pressure
                size = 1f
            }
        }
        return MotionEvent.obtain(
            0L, 0L,
            action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            pointers.size, properties.toTypedArray(), coords.toTypedArray(),
            0, 0, 1f, 1f, 0, 0, 0, flags
        )
    }

    private fun event(action: Int, x: Float, y: Float, pressure: Float = 0.5f): MotionEvent =
        event(action, listOf(Pointer(id = 0, x = x, y = y, pressure = pressure)))

    private fun stroke(vararg points: Pair<Float, Float>, pressure: Float = 0.5f) {
        points.forEachIndexed { index, (x, y) ->
            val action = when (index) {
                0 -> MotionEvent.ACTION_DOWN
                points.lastIndex -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            source.onTouchEvent(event(action, x, y, pressure), canvas)
        }
    }

    @Test
    fun a_finished_stroke_carries_every_point_the_pen_visited() {
        stroke(10f to 10f, 20f to 30f, 40f to 60f)

        val points = collected?.points
        assertEquals(3, points?.size)
        assertEquals(10f, points!![0].x, 0.01f)
        assertEquals(30f, points[1].y, 0.01f)
        assertEquals(60f, points[2].y, 0.01f)
    }

    @Test
    fun pressure_lands_back_on_the_digitizer_scale() {
        // toStrokePoint divides by this, so a point that came in at 0.5 has to leave at
        // 0.5 * scale to survive the round trip as 0.5 rather than being normalized twice.
        stroke(10f to 10f, 20f to 20f, pressure = 0.5f)

        val pressure = collected!!.points.first().pressure
        assertEquals(0.5f * rawInputMaxPressure, pressure, 0.01f)
        assertEquals(0.5f, pressure / rawInputMaxPressure, 0.01f)
    }

    @Test
    fun a_tap_preserves_a_dot_as_a_down_up_pair() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 10f), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_UP, 10f, 10f), canvas)

        // A dot still needs the down/up pair for the downstream stroke renderer.
        assertEquals(2, collected?.points?.size)
        assertEquals(10f, collected!!.points[0].x, 0.01f)
    }

    @Test
    fun a_press_on_the_rail_never_opens_a_stroke() {
        // The firmware is handed this same rectangle as its limit rect and enforces it there.
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, 500f, 980f), aboveTheRail)
        source.onTouchEvent(event(MotionEvent.ACTION_MOVE, 500f, 900f), aboveTheRail)
        source.onTouchEvent(event(MotionEvent.ACTION_UP, 500f, 800f), aboveTheRail)

        assertNull(collected)
    }

    @Test
    fun a_stroke_that_runs_past_the_rail_is_kept() {
        // The firmware clips at the boundary rather than discarding, and a stroke that
        // vanished because it clipped the rail on the way past would be worse than one that
        // ran a few pixels under it.
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, 500f, 900f), aboveTheRail)
        source.onTouchEvent(event(MotionEvent.ACTION_MOVE, 500f, 950f), aboveTheRail)
        source.onTouchEvent(event(MotionEvent.ACTION_UP, 500f, 990f), aboveTheRail)

        assertEquals(3, collected?.points?.size)
    }

    @Test
    fun a_cancelled_stroke_is_dropped() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 10f), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_MOVE, 20f, 20f), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_CANCEL, 30f, 30f), canvas)

        assertNull(collected)
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun a_cancelled_pen_up_discards_ink_and_releases_the_held_view() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(pen(10f, 10f))), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_MOVE, listOf(pen(20f, 20f))), canvas)
        source.onTouchEvent(
            event(
                MotionEvent.ACTION_UP,
                listOf(pen(30f, 30f)),
                flags = MotionEvent.FLAG_CANCELED,
            ),
            canvas,
        )

        assertNull(collected)
        assertEquals(listOf("started", "ended"), bracket)
        assertFalse(source.onTouchEvent(event(MotionEvent.ACTION_MOVE, 40f, 40f), canvas))
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun a_cancelled_pen_pointer_up_does_not_save_a_palm_rejected_stroke() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(palm)), canvas)
        source.onTouchEvent(
            event(MotionEvent.ACTION_POINTER_DOWN, listOf(palm, pen(10f, 10f)), actionIndex = 1),
            canvas,
        )
        source.onTouchEvent(
            event(
                MotionEvent.ACTION_POINTER_UP,
                listOf(palm, pen(20f, 20f)),
                actionIndex = 1,
                flags = MotionEvent.FLAG_CANCELED,
            ),
            canvas,
        )

        assertNull(collected)
        assertEquals(listOf("started", "ended"), bracket)
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun cancelling_a_palm_pointer_does_not_cancel_the_pen() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(pen(10f, 10f))), canvas)
        source.onTouchEvent(
            event(MotionEvent.ACTION_POINTER_DOWN, listOf(pen(20f, 20f), palm), actionIndex = 1),
            canvas,
        )
        source.onTouchEvent(
            event(
                MotionEvent.ACTION_POINTER_UP,
                listOf(pen(30f, 30f), palm),
                actionIndex = 1,
                flags = MotionEvent.FLAG_CANCELED,
            ),
            canvas,
        )
        source.onTouchEvent(event(MotionEvent.ACTION_UP, listOf(pen(40f, 40f))), canvas)

        assertEquals(listOf("started", "finished", "ended"), bracket)
        assertEquals(40f, collected!!.points.last().x, 0.01f)
    }

    @Test
    fun a_new_gesture_recovers_after_a_missing_terminal_event() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 10f), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_MOVE, 20f, 20f), canvas)
        // The old gesture was interrupted. DOWN is unambiguously a new gesture.
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, 100f, 100f), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_UP, 120f, 120f), canvas)

        assertEquals(listOf("started", "ended", "started", "finished", "ended"), bracket)
        assertEquals(100f, collected!!.points.first().x, 0.01f)
        assertEquals(120f, collected!!.points.last().x, 0.01f)
    }

    @Test
    fun a_replacement_pen_recovers_after_a_lost_up_while_the_palm_stays_down() {
        assertReplacementPenRecovers(replacementPointerId = 4)
    }

    @Test
    fun a_replacement_pen_recovers_when_android_reuses_its_previous_pointer_id() {
        assertReplacementPenRecovers(replacementPointerId = 3)
    }

    private fun assertReplacementPenRecovers(replacementPointerId: Int) {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(palm)), canvas)
        source.onTouchEvent(
            event(MotionEvent.ACTION_POINTER_DOWN, listOf(palm, pen(10f, 10f)), actionIndex = 1),
            canvas,
        )
        // The first pen disappears without UP/CANCEL; the hand keeps the gesture alive.
        val replacement = pen(100f, 100f).copy(id = replacementPointerId)
        source.onTouchEvent(
            event(MotionEvent.ACTION_POINTER_DOWN, listOf(palm, replacement), actionIndex = 1),
            canvas,
        )
        source.onTouchEvent(
            event(
                MotionEvent.ACTION_POINTER_UP,
                listOf(palm, replacement.copy(x = 120f, y = 120f)),
                actionIndex = 1,
            ),
            canvas,
        )

        assertEquals(listOf("started", "ended", "started", "finished", "ended"), bracket)
        assertEquals(100f, collected!!.points.first().x, 0.01f)
        assertEquals(120f, collected!!.points.last().x, 0.01f)
    }

    @Test
    fun a_second_pen_does_not_replace_the_pen_that_is_still_writing() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(pen(10f, 10f))), canvas)
        val secondPen = pen(500f, 500f).copy(id = 4)
        source.onTouchEvent(
            event(MotionEvent.ACTION_POINTER_DOWN, listOf(pen(20f, 20f), secondPen), actionIndex = 1),
            canvas,
        )
        source.onTouchEvent(
            event(MotionEvent.ACTION_POINTER_UP, listOf(pen(30f, 30f), secondPen), actionIndex = 1),
            canvas,
        )
        assertEquals(listOf("started"), bracket)
        source.onTouchEvent(event(MotionEvent.ACTION_UP, listOf(pen(40f, 40f))), canvas)

        assertEquals(listOf("started", "finished", "ended"), bracket)
        assertEquals(10f, collected!!.points.first().x, 0.01f)
        assertEquals(40f, collected!!.points.last().x, 0.01f)
    }

    @Test
    fun a_failed_stroke_handler_still_releases_the_held_view() {
        val failure = IllegalStateException("stroke processing failed")
        var ended = 0
        val throwingSource = MotionEventStrokeSource(
            onStrokeFinished = { throw failure },
            onStrokeEnded = { ended++ },
        )
        throwingSource.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 10f), canvas)
        val result = runCatching {
            throwingSource.onTouchEvent(event(MotionEvent.ACTION_UP, 20f, 20f), canvas)
        }

        assertEquals(failure, result.exceptionOrNull())
        assertEquals(1, ended)
        throwingSource.cancel()
        assertEquals("a finished bracket must not close twice", 1, ended)
    }

    @Test
    fun drawing_switched_off_mid_stroke_leaves_nothing_behind() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 10f), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_MOVE, 20f, 20f), canvas)
        source.cancel()
        // The pen-up that follows belongs to a stroke that no longer exists.
        source.onTouchEvent(event(MotionEvent.ACTION_UP, 30f, 30f), canvas)

        assertNull(collected)
    }

    @Test
    fun a_move_with_no_stroke_open_is_ignored() {
        assertTrue(!source.onTouchEvent(event(MotionEvent.ACTION_MOVE, 10f, 10f), canvas))
        assertNull(collected)
    }

    // A hand resting on a screen this size is the ordinary case, and the framework gives no
    // promise about which index a pointer keeps. These are the cases that separate following
    // the pen by id from reading whatever happens to be first.

    private val palm = Pointer(id = 7, x = 800f, y = 800f, toolType = MotionEvent.TOOL_TYPE_FINGER)
    private fun pen(x: Float, y: Float) = Pointer(id = 3, x = x, y = y)

    @Test
    fun a_palm_already_down_does_not_open_a_stroke() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(palm)), canvas)
        assertNull(collected)

        // The pen lands beside it, so it arrives as the second pointer.
        source.onTouchEvent(
            event(MotionEvent.ACTION_POINTER_DOWN, listOf(palm, pen(10f, 10f)), actionIndex = 1),
            canvas
        )
        source.onTouchEvent(event(MotionEvent.ACTION_MOVE, listOf(palm, pen(20f, 20f))), canvas)
        source.onTouchEvent(
            event(MotionEvent.ACTION_POINTER_UP, listOf(palm, pen(30f, 30f)), actionIndex = 1),
            canvas
        )

        // Every point is the pen's, never the palm's — which never moved from 800,800.
        val points = collected!!.points
        assertEquals(3, points.size)
        points.forEach { assertTrue("palm leaked into the stroke", it.x <= 30f) }
    }

    @Test
    fun the_palm_lifting_first_does_not_cut_the_stroke_short() {
        source.onTouchEvent(
            event(MotionEvent.ACTION_DOWN, listOf(pen(10f, 10f), palm)), canvas
        )
        source.onTouchEvent(event(MotionEvent.ACTION_MOVE, listOf(pen(20f, 20f), palm)), canvas)
        // The palm leaves; the pen is still writing.
        source.onTouchEvent(
            event(MotionEvent.ACTION_POINTER_UP, listOf(pen(30f, 30f), palm), actionIndex = 1),
            canvas
        )
        assertNull("the palm's lift ended the stroke", collected)

        // The pen's index shifted to 0 when the palm left, so following it by index would
        // have lost it here.
        source.onTouchEvent(event(MotionEvent.ACTION_MOVE, listOf(pen(40f, 40f))), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_UP, listOf(pen(50f, 50f))), canvas)

        val points = collected!!.points
        assertEquals(4, points.size)
        assertEquals(50f, points.last().x, 0.01f)
    }

    @Test
    fun a_finger_alone_never_draws() {
        // One finger is a gesture — scroll, tap — and belongs to the gesture receiver.
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(palm)), canvas)
        source.onTouchEvent(
            event(MotionEvent.ACTION_MOVE, listOf(palm.copy(x = 400f, y = 400f))), canvas
        )
        source.onTouchEvent(
            event(MotionEvent.ACTION_UP, listOf(palm.copy(x = 200f, y = 200f))), canvas
        )

        assertNull(collected)
    }

    @Test
    fun a_stroke_is_bracketed_by_pen_down_and_pen_up() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(pen(10f, 10f))), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_MOVE, listOf(pen(20f, 20f))), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_UP, listOf(pen(30f, 30f))), canvas)

        // Handed over before the bracket closes, so the view it was drawn on is still held.
        assertEquals(listOf("started", "finished", "ended"), bracket)
    }

    @Test
    fun the_palm_lifting_first_leaves_the_bracket_open() {
        // The stroke is still being drawn, so the view it is being drawn on is still the one it
        // must be filed through — a hand leaving the glass does not end it.
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(palm)), canvas)
        source.onTouchEvent(
            event(MotionEvent.ACTION_POINTER_DOWN, listOf(palm, pen(10f, 10f)), actionIndex = 1),
            canvas
        )
        source.onTouchEvent(
            event(MotionEvent.ACTION_POINTER_UP, listOf(palm, pen(20f, 20f)), actionIndex = 0),
            canvas
        )

        assertEquals(listOf("started"), bracket)

        source.onTouchEvent(event(MotionEvent.ACTION_UP, listOf(pen(30f, 30f))), canvas)
        assertEquals(listOf("started", "finished", "ended"), bracket)
    }

    @Test
    fun a_cancelled_stroke_closes_its_bracket() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(pen(10f, 10f))), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_CANCEL, listOf(pen(20f, 20f))), canvas)

        assertEquals(listOf("started", "ended"), bracket)
    }

    @Test
    fun a_cancel_with_no_stroke_open_brackets_nothing() {
        source.cancel()

        assertTrue(bracket.isEmpty())
    }

    @Test
    fun live_points_arrive_before_pen_up_but_storage_happens_only_once_afterwards() {
        val visible = mutableListOf<List<Float>>()
        var commits = 0
        val live = MotionEventStrokeSource(
            onStrokeFinished = { commits++ },
            onStrokeProgress = { visible += it.points.map { p -> p.x } },
        )
        live.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 10f), canvas)
        live.onTouchEvent(event(MotionEvent.ACTION_MOVE, 20f, 20f), canvas)
        assertEquals(listOf(10f, 20f), visible.last())
        assertEquals(0, commits)

        live.onTouchEvent(event(MotionEvent.ACTION_UP, 30f, 30f), canvas)
        live.onTouchEvent(event(MotionEvent.ACTION_UP, 30f, 30f), canvas)
        assertEquals(listOf(10f, 20f, 30f), visible.last())
        assertEquals(1, commits)
    }

    @Test
    fun batched_history_is_in_the_live_preview_and_saved_stroke_without_duplication() {
        var visible = emptyList<Float>()
        var finished = emptyList<Float>()
        val live = MotionEventStrokeSource(
            onStrokeFinished = { finished = it.points.map { p -> p.x } },
            onStrokeProgress = { visible = it.points.map { p -> p.x } },
        )
        live.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 10f), canvas)
        val move = event(MotionEvent.ACTION_MOVE, 20f, 20f)
        move.addBatch(16L, 30f, 30f, 0.5f, 1f, 0)
        live.onTouchEvent(move, canvas)
        assertEquals(listOf(10f, 20f, 30f), visible)
        live.onTouchEvent(event(MotionEvent.ACTION_UP, 40f, 40f), canvas)
        assertEquals(listOf(10f, 20f, 30f, 40f), finished)
    }

    @Test
    fun cancellation_removes_live_preview_without_committing_or_closing_twice() {
        var cancelled = 0
        var commits = 0
        var ended = 0
        val live = MotionEventStrokeSource(
            onStrokeFinished = { commits++ },
            onStrokeEnded = { ended++ },
            onStrokeCancelled = { cancelled++ },
        )
        live.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 10f), canvas)
        live.onTouchEvent(event(MotionEvent.ACTION_MOVE, 20f, 20f), canvas)
        live.cancel()
        live.onTouchEvent(event(MotionEvent.ACTION_UP, 30f, 30f), canvas)
        live.cancel()
        assertEquals(1, cancelled)
        assertEquals(1, ended)
        assertEquals(0, commits)
    }

    @Test
    fun the_eraser_tool_is_reported_from_the_actual_pen_pointer_beside_a_palm() {
        var erasing: Boolean? = null
        val live = MotionEventStrokeSource(onStrokeFinished = {}, onStrokeStarted = { erasing = it })
        live.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(palm)), canvas)
        live.onTouchEvent(event(MotionEvent.ACTION_POINTER_DOWN,
            listOf(palm, pen(10f, 10f).copy(toolType = MotionEvent.TOOL_TYPE_ERASER)), 1), canvas)
        assertEquals(true, erasing)
    }

    @Test
    fun a_press_on_the_rail_holds_no_view() {
        // Nothing opened, so nothing may be held: the editor would go on holding a view for a
        // stroke that never started.
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, listOf(pen(500f, 980f))), aboveTheRail)

        assertTrue(bracket.isEmpty())
    }

    @Test
    fun shape_preserves_normalized_pressure_at_both_ends() {
        source.onTouchEvent(event(MotionEvent.ACTION_DOWN, 10f, 20f, 0.25f), canvas)
        source.onTouchEvent(event(MotionEvent.ACTION_UP, 60f, 80f, 0.75f), canvas)
        val (first, last) = com.ethran.notable.editor.utils.getModifiedStrokeEndpoints(
            collected!!.points, com.ethran.notable.editor.InkViewport.Identity
        )
        assertEquals(0.25f, requireNotNull(first.pressure), 0.001f)
        assertEquals(0.75f, requireNotNull(last.pressure), 0.001f)
        assertEquals(10f, first.x, 0.001f)
        assertEquals(80f, last.y, 0.001f)
    }
}
