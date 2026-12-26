package com.ethran.notable.editor.drawing

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import com.ethran.notable.data.db.StrokePoint
import io.shipbook.shipbooksdk.ShipBook

private val penStrokesLog = ShipBook.getLogger("PenStrokesLog")


fun drawBallPenStroke(
    canvas: Canvas, paint: Paint, strokeSize: Float, points: List<StrokePoint>
) {
    val copyPaint = Paint(paint).apply {
        this.strokeWidth = strokeSize
        this.style = Paint.Style.STROKE
        this.strokeCap = Paint.Cap.ROUND
        this.strokeJoin = Paint.Join.ROUND

        this.isAntiAlias = true
    }

    drawInkPath(canvas, copyPaint, points)
}

// Consecutive samples can be far apart when writing quickly or zoomed out.
// Dropping a sample based on vertical distance also drops every later point
// beyond that gap. Preserve all finite segments and render a tap as a dot.
private fun drawInkPath(canvas: Canvas, paint: Paint, points: List<StrokePoint>) {
    val first = points.firstOrNull() ?: return
    if (!first.x.isFinite() || !first.y.isFinite()) return
    val path = Path()
    path.moveTo(first.x, first.y)
    var moved = false
    for (index in 1 until points.size) {
        val point = points[index]
        if (!point.x.isFinite() || !point.y.isFinite()) continue
        if (point.x != first.x || point.y != first.y) moved = true
        path.lineTo(point.x, point.y)
    }
    try {
        if (moved) canvas.drawPath(path, paint) else canvas.drawPoint(first.x, first.y, paint)
    } catch (e: Exception) {
        penStrokesLog.e("Exception during draw", e)
    }
}

val eraserPaint = Paint().apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
    color = Color.BLACK
    xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    isAntiAlias = false
}
fun drawEraserStroke(canvas: Canvas, points: List<StrokePoint>, strokeSize: Float) {
    drawInkPath(canvas, Paint(eraserPaint).apply { strokeWidth = strokeSize }, points)
}

fun drawMarkerStroke(
    canvas: Canvas, paint: Paint, strokeSize: Float, points: List<StrokePoint>
) {
    val copyPaint = Paint(paint).apply {
        this.strokeWidth = strokeSize
        this.style = Paint.Style.STROKE
        this.strokeCap = Paint.Cap.ROUND
        this.strokeJoin = Paint.Join.ROUND
        this.isAntiAlias = true
        this.alpha = 100

    }

    drawInkPath(canvas, copyPaint, points)
}

val selectPaint = Paint().apply {
    strokeWidth = 5f
    style = Paint.Style.STROKE
    pathEffect = DashPathEffect(floatArrayOf(20f, 10f), 0f)
    isAntiAlias = true
    color = Color.GRAY
}