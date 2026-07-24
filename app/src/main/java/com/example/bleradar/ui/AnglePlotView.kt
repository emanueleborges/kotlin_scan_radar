package com.example.bleradar.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.example.bleradar.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Plot polar de ângulos estimados (AoA soft / direction finding). */
class AnglePlotView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class Target(val label: String, val angleDeg: Float, val strength: Float)

    private var targets: List<Target> = emptyList()
    private var headingDeg = 0f

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = ContextCompat.getColor(context, R.color.radar_ring)
    }
    private val needle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = ContextCompat.getColor(context, R.color.lime)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.cyan)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.mist)
        textSize = 16f
        typeface = ResourcesCompat.getFont(context, R.font.ibm_plex_mono_medium)
    }

    fun setHeading(deg: Float) {
        headingDeg = deg
        invalidate()
    }

    fun setTargets(list: List<Target>) {
        targets = list
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) * 0.82f
        canvas.drawCircle(cx, cy, r, ring)
        canvas.drawCircle(cx, cy, r * 0.5f, ring)

        // Frente (topo)
        val radH = Math.toRadians(-90.0)
        canvas.drawLine(
            cx, cy,
            cx + (r * cos(radH)).toFloat(),
            cy + (r * sin(radH)).toFloat(),
            needle
        )
        canvas.drawText("FRENTE", cx - 28f, cy - r - 6f, text)
        canvas.drawText("${headingDeg.toInt()}°", 12f, 22f, text)

        targets.take(12).forEach { t ->
            val rel = t.angleDeg - headingDeg
            val rad = Math.toRadians(rel - 90.0)
            val dist = r * (0.25f + 0.7f * (1f - t.strength.coerceIn(0f, 1f)))
            val x = cx + dist * cos(rad).toFloat()
            val y = cy + dist * sin(rad).toFloat()
            dot.color = Color.argb((120 + 135 * t.strength).toInt().coerceIn(80, 255), 61, 231, 195)
            canvas.drawCircle(x, y, 8f, dot)
            canvas.drawText(t.label.take(8), x + 10f, y, text)
        }
    }
}
