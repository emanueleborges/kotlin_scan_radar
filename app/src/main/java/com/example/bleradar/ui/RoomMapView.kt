package com.example.bleradar.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.example.bleradar.R

/** Mapa simples de salas com devices alocados por RSSI máximo entre scanners. */
class RoomMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class RoomHit(val room: String, val count: Int)

    private var rooms: List<RoomHit> = emptyList()
    private var activeRoom: String? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = ContextCompat.getColor(context, R.color.radar_ring)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.paper)
        textSize = 18f
        textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.space_grotesk_bold)
    }
    private val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.mist)
        textSize = 13f
        textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.ibm_plex_mono_regular)
    }

    fun setRooms(list: List<RoomHit>, highlight: String?) {
        rooms = list
        activeRoom = highlight
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (rooms.isEmpty()) {
            canvas.drawText("Nenhuma sala ainda", width / 2f, height / 2f, sub)
            return
        }
        val cols = if (rooms.size <= 2) rooms.size else 2
        val rows = (rooms.size + cols - 1) / cols
        val pad = 10f
        val cellW = (width - pad * (cols + 1)) / cols
        val cellH = (height - pad * (rows + 1)) / rows
        rooms.forEachIndexed { i, room ->
            val c = i % cols
            val r = i / cols
            val left = pad + c * (cellW + pad)
            val top = pad + r * (cellH + pad)
            val rect = RectF(left, top, left + cellW, top + cellH)
            val active = room.room == activeRoom
            fill.color = if (active) 0x403DE7C3 else 0x221A3A48
            canvas.drawRoundRect(rect, 12f, 12f, fill)
            canvas.drawRoundRect(rect, 12f, 12f, stroke)
            canvas.drawText(room.room, rect.centerX(), rect.centerY() - 6f, text)
            canvas.drawText("${room.count} devices", rect.centerX(), rect.centerY() + 16f, sub)
        }
    }
}
