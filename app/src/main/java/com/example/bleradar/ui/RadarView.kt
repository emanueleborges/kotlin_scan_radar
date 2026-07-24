package com.example.bleradar.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.example.bleradar.R
import com.example.bleradar.model.DeviceInfo
import com.example.bleradar.model.DeviceKind
import com.example.bleradar.model.Proximity
import com.example.bleradar.util.OrientationHelper
import com.example.bleradar.util.SignalUtils
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Radar orientado pelo giroscópio:
 * - Raio = proximidade por RSSI (anéis calibrados −45 / −60 / −75)
 * - Ângulo = bearing estimado (pico de RSSI) relativo ao heading atual
 * - “FRENTE” no topo = direção para onde o aparelho aponta
 */
class RadarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var devices: List<DeviceInfo> = emptyList()
    private var headingDeg = 0f
    private var gyroActive = false
    /** true = heading vem do sensor; false = pode ajustar arrastando no radar (Pi sem IMU). */
    private var hardwareHeading = false
    private var sweepAngle = 0f
    private var scanning = false
    private var headingListener: ((Float) -> Unit)? = null

    private val sweepAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 2800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            // Sem giro: varredura artificial. Com giro: o “sweep” segue o heading.
            if (!gyroActive) {
                sweepAngle = it.animatedValue as Float
                invalidate()
            }
        }
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.radar_ring)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val calRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f, 6f), 0f)
    }
    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, 61, 231, 195)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.lime)
        style = Paint.Style.FILL
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.mist)
        textSize = 18f
        typeface = ResourcesCompat.getFont(context, R.font.ibm_plex_mono_medium)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.lime_dim)
        textSize = 14f
        typeface = ResourcesCompat.getFont(context, R.font.ibm_plex_mono_regular)
        textAlign = Paint.Align.CENTER
    }
    private val frontPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.lime)
        style = Paint.Style.FILL
        textSize = 15f
        typeface = ResourcesCompat.getFont(context, R.font.space_grotesk_bold)
        textAlign = Paint.Align.CENTER
    }
    private val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.cyan)
        textSize = 13f
        typeface = ResourcesCompat.getFont(context, R.font.ibm_plex_mono_medium)
    }

    fun setDevices(list: List<DeviceInfo>) {
        devices = list
        invalidate()
    }

    /** Heading atual do aparelho (0..360°). */
    fun setHeading(deg: Float, active: Boolean, fromHardware: Boolean = active) {
        headingDeg = OrientationHelper.normalizeDeg(deg)
        gyroActive = active
        hardwareHeading = fromHardware
        if (active) sweepAngle = headingDeg
        invalidate()
    }

    fun setHeadingListener(listener: ((Float) -> Unit)?) {
        headingListener = listener
    }

    fun setScanning(active: Boolean) {
        if (scanning == active) return
        scanning = active
        if (active) {
            if (!sweepAnimator.isStarted) sweepAnimator.start()
        } else {
            sweepAnimator.cancel()
            invalidate()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // No Pi (sem giro): arraste no radar gira o heading e mapeia bearings por RSSI
        if (hardwareHeading || !scanning) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val cx = width / 2f
                val cy = height / 2f
                // ângulo do toque: 0° = topo (frente)
                val dx = event.x - cx
                val dy = event.y - cy
                val touchDeg = Math.toDegrees(atan2(dx.toDouble(), -dy.toDouble())).toFloat()
                val newHeading = OrientationHelper.normalizeDeg(touchDeg)
                headingDeg = newHeading
                gyroActive = true
                sweepAngle = newHeading
                headingListener?.invoke(newHeading)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (scanning && !sweepAnimator.isStarted) sweepAnimator.start()
    }

    override fun onDetachedFromWindow() {
        sweepAnimator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy) * 0.88f

        bgPaint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(Color.parseColor("#0A2430"), Color.parseColor("#051018")),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, bgPaint)
        bgPaint.shader = null

        if (scanning) {
            sweepPaint.shader = SweepGradient(
                cx, cy,
                intArrayOf(Color.TRANSPARENT, Color.argb(90, 61, 231, 195), Color.TRANSPARENT),
                floatArrayOf(0f, 0.12f, 0.28f)
            )
            canvas.save()
            canvas.rotate(sweepAngle, cx, cy)
            canvas.drawCircle(cx, cy, radius, sweepPaint)
            canvas.restore()
            sweepPaint.shader = null
        }

        // Anéis genéricos
        for (i in 1..4) {
            ringPaint.alpha = 40 + i * 30
            canvas.drawCircle(cx, cy, radius * (i / 4f), ringPaint)
        }

        // Anéis de calibração RSSI (Questão 3)
        drawCalibrationRing(canvas, cx, cy, radius, -45.0, Color.argb(160, 182, 245, 0), "−45")
        drawCalibrationRing(canvas, cx, cy, radius, -60.0, Color.argb(140, 61, 231, 195), "−60")
        drawCalibrationRing(canvas, cx, cy, radius, -75.0, Color.argb(120, 255, 184, 77), "−75")

        canvas.drawLine(cx - radius, cy, cx + radius, cy, crossPaint)
        canvas.drawLine(cx, cy - radius, cx, cy + radius, crossPaint)

        // Seta “FRENTE” (topo = direção do aparelho)
        drawFrontMarker(canvas, cx, cy, radius)

        glowPaint.color = Color.argb(60, 182, 245, 0)
        canvas.drawCircle(cx, cy, 14f, glowPaint)
        canvas.drawCircle(cx, cy, 5f, centerPaint)

        val headingLabel = when {
            hardwareHeading -> "GIRO ${headingDeg.toInt()}°"
            gyroActive -> "MANUAL ${headingDeg.toInt()}° · arraste"
            else -> "Distribuídos no círculo · RSSI = distância"
        }
        canvas.drawText(headingLabel, 12f, 18f, headingPaint)

        // Ordena de forma estável e espalha ângulos para não empilhar
        val visible = devices.take(24).sortedBy { it.address }
        val angles = distributeAroundCircle(visible)

        visible.forEachIndexed { index, device ->
            val frac = SignalUtils.rssiToRadarFraction(device.rssiSmoothed)
            // leve offset radial se vários caem no mesmo anel (evita bolinha em cima da outra)
            val ringNudge = ((index % 3) - 1) * 0.025f
            val r = radius * (frac + ringNudge).coerceIn(0.08f, 0.95f)
            val angleRad = angles[index]
            val x = cx + r * cos(angleRad)
            val y = cy + r * sin(angleRad)

            val mapped = device.bearingDeg != null && gyroActive
            val color = colorFor(device.proximity)
            val alpha = if (mapped) 55 else 40
            glowPaint.color = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawCircle(x, y, 16f, glowPaint)
            dotPaint.color = color
            canvas.drawCircle(x, y, 7f, dotPaint)

            val label = if (device.kind != DeviceKind.UNKNOWN) {
                "${device.kind.labelPt.take(3)}·${device.displayName.take(6)}"
            } else {
                device.displayName.take(8)
            }
            // Alterna lado do texto para reduzir sobreposição de labels
            if (cos(angleRad) >= 0) {
                canvas.drawText(label, x + 10f, y - 6f, textPaint)
            } else {
                val w = textPaint.measureText(label)
                canvas.drawText(label, x - 10f - w, y - 6f, textPaint)
            }
        }
    }

    /**
     * Distribui devices no círculo:
     * - Sem bearing: ângulos igualmente espaçados (começa no topo)
     * - Com bearing: usa direção estimada e afasta colisões
     */
    private fun distributeAroundCircle(list: List<DeviceInfo>): FloatArray {
        val n = list.size
        if (n == 0) return floatArrayOf()
        if (n == 1) return floatArrayOf(Math.toRadians(-90.0).toFloat())

        val stepDeg = 360f / n
        val minGapDeg = maxOf(12f, stepDeg * 0.85f)

        val preferred = FloatArray(n) { i ->
            val bearing = list[i].bearingDeg
            if (bearing != null && gyroActive) {
                val relative = OrientationHelper.deltaDeg(headingDeg, bearing)
                OrientationHelper.normalizeDeg(relative)
            } else {
                // Espaçamento uniforme estável por índice (após sort por MAC)
                OrientationHelper.normalizeDeg(i * stepDeg)
            }
        }

        // Se a maioria não tem bearing, força distribuição uniforme (evita hash colidir)
        val mappedCount = list.count { it.bearingDeg != null && gyroActive }
        if (mappedCount < n / 2) {
            for (i in 0 until n) {
                preferred[i] = OrientationHelper.normalizeDeg(i * stepDeg)
            }
        } else {
            separateAngles(preferred, minGapDeg)
        }

        // Canvas: 0° relativo = topo → −90° no sistema x-right / y-down
        return FloatArray(n) { i ->
            Math.toRadians((preferred[i] - 90.0)).toFloat()
        }
    }

    /** Empurra ângulos no círculo para manter gap mínimo (graus 0..360). */
    private fun separateAngles(anglesDeg: FloatArray, minGap: Float) {
        val n = anglesDeg.size
        if (n <= 1) return
        // Ordena índices por ângulo
        val order = anglesDeg.indices.sortedBy { anglesDeg[it] }.toMutableList()
        repeat(4) {
            for (k in 0 until n) {
                val i = order[k]
                val j = order[(k + 1) % n]
                val a = anglesDeg[i]
                val b = anglesDeg[j]
                val gap = if (k + 1 < n) {
                    OrientationHelper.normalizeDeg(b - a)
                } else {
                    // wrap: de último até primeiro + 360
                    OrientationHelper.normalizeDeg(b + 360f - a)
                }
                if (gap < minGap) {
                    val push = (minGap - gap) / 2f
                    anglesDeg[i] = OrientationHelper.normalizeDeg(a - push)
                    anglesDeg[j] = OrientationHelper.normalizeDeg(b + push)
                }
            }
            order.clear()
            order.addAll(anglesDeg.indices.sortedBy { anglesDeg[it] })
        }
    }

    private fun drawCalibrationRing(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        rssiDb: Double,
        color: Int,
        label: String
    ) {
        val frac = SignalUtils.rssiToRadarFraction(rssiDb)
        calRingPaint.color = color
        canvas.drawCircle(cx, cy, radius * frac, calRingPaint)
        labelPaint.color = color
        canvas.drawText(label, cx + 4f, cy - radius * frac + 4f, labelPaint)
    }

    private fun drawFrontMarker(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val tipY = cy - radius - 2f
        val path = Path().apply {
            moveTo(cx, tipY)
            lineTo(cx - 9f, tipY + 14f)
            lineTo(cx + 9f, tipY + 14f)
            close()
        }
        canvas.drawPath(path, frontPaint)
    }

    private fun colorFor(proximity: Proximity): Int {
        val id = when (proximity) {
            Proximity.VERY_NEAR -> R.color.proximity_very_near
            Proximity.NEAR -> R.color.proximity_near
            Proximity.MID -> R.color.proximity_mid
            Proximity.FAR -> R.color.proximity_far
        }
        return ContextCompat.getColor(context, id)
    }
}
