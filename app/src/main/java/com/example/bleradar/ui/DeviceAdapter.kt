package com.example.bleradar.ui

import android.content.res.ColorStateList
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.bleradar.R
import com.example.bleradar.databinding.ItemDeviceBinding
import com.example.bleradar.model.BondState
import com.example.bleradar.model.DeviceInfo
import com.example.bleradar.model.DeviceKind
import com.example.bleradar.model.Proximity
import com.example.bleradar.util.SignalUtils
import kotlin.math.roundToInt

class DeviceAdapter(
    private val onPair: (DeviceInfo) -> Unit,
    private val onUnpair: (DeviceInfo) -> Unit,
    private val onServices: (DeviceInfo) -> Unit,
    private val onBattery: (DeviceInfo) -> Unit,
    private val onRssi: (DeviceInfo) -> Unit
) : ListAdapter<DeviceInfo, DeviceAdapter.VH>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemDeviceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding, onPair, onUnpair, onServices, onBattery, onRssi)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(getItem(position))
    }

    class VH(
        private val binding: ItemDeviceBinding,
        private val onPair: (DeviceInfo) -> Unit,
        private val onUnpair: (DeviceInfo) -> Unit,
        private val onServices: (DeviceInfo) -> Unit,
        private val onBattery: (DeviceInfo) -> Unit,
        private val onRssi: (DeviceInfo) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: DeviceInfo) {
            val ctx = binding.root.context
            binding.tvName.text = item.displayName

            val knownKind = item.kind != DeviceKind.UNKNOWN
            binding.tvKind.isVisible = knownKind
            if (knownKind) binding.tvKind.text = item.kind.labelPt.take(8)

            binding.tvAddress.text = buildString {
                append(item.address)
                item.detail?.let {
                    append(" · ")
                    append(it.take(40))
                }
            }
            val extra = buildString {
                item.phyLabel?.let {
                    append("PHY $it")
                    if (item.isCodedPhy) append(" LR")
                }
                item.batteryPercent?.let {
                    if (isNotEmpty()) append(" · ")
                    append("Bat $it%")
                }
            }
            binding.tvDetail.isVisible = extra.isNotBlank()
            binding.tvDetail.text = extra

            binding.tvRssiRaw.text = item.rssiRaw.toString()
            binding.tvRssiSmooth.text = item.rssiSmoothed.roundToInt().toString()
            val meters = SignalUtils.estimateDistanceMeters(item.rssiSmoothed)
            binding.tvProximity.text = "${item.proximity.labelPt.take(5)} · ${SignalUtils.formatDistance(meters)}"
            binding.tvConnection.text = item.bond.labelPt

            val color = ContextCompat.getColor(ctx, colorRes(item.proximity))
            binding.tvProximity.setTextColor(color)
            binding.tvProximity.setBackgroundResource(badgeRes(item.proximity))
            binding.proximityDot.backgroundTintList = ColorStateList.valueOf(color)

            binding.rssiBar.progress = ((item.rssiSmoothed + 100.0) / 70.0 * 100.0)
                .roundToInt()
                .coerceIn(0, 100)
            tintProgress(color)
            bindBondButtons(item)

            binding.btnConnect.setOnClickListener { onPair(item) }
            binding.btnDisconnect.setOnClickListener { onUnpair(item) }
            binding.btnServices.setOnClickListener { onServices(item) }
            binding.btnBattery.setOnClickListener { onBattery(item) }
            binding.btnRssi.setOnClickListener { onRssi(item) }
        }

        private fun bindBondButtons(item: DeviceInfo) {
            val ctx = binding.root.context
            // Controles GATT só com pareado + link
            binding.controlsPanel.isVisible = item.bond == BondState.PAIRED && item.gattConnected

            when (item.bond) {
                BondState.PAIRED -> {
                    binding.btnConnect.isEnabled = false
                    binding.btnConnect.alpha = 0.45f
                    binding.btnDisconnect.isEnabled = true
                    binding.btnDisconnect.alpha = 1f
                    binding.tvConnection.setTextColor(ContextCompat.getColor(ctx, R.color.lime))
                }
                BondState.PAIRING -> {
                    binding.btnConnect.isEnabled = false
                    binding.btnConnect.alpha = 0.45f
                    binding.btnDisconnect.isEnabled = true
                    binding.btnDisconnect.alpha = 1f
                    binding.tvConnection.setTextColor(ContextCompat.getColor(ctx, R.color.amber))
                }
                BondState.FAILED -> {
                    binding.btnConnect.isEnabled = true
                    binding.btnConnect.alpha = 1f
                    binding.btnDisconnect.isEnabled = false
                    binding.btnDisconnect.alpha = 0.45f
                    binding.tvConnection.setTextColor(ContextCompat.getColor(ctx, R.color.danger))
                }
                BondState.UNPAIRED -> {
                    binding.btnConnect.isEnabled = true
                    binding.btnConnect.alpha = 1f
                    binding.btnDisconnect.isEnabled = false
                    binding.btnDisconnect.alpha = 0.45f
                    binding.tvConnection.setTextColor(ContextCompat.getColor(ctx, R.color.mist))
                }
            }
        }

        private fun tintProgress(color: Int) {
            val track = GradientDrawable().apply {
                cornerRadius = 6f
                setColor(0x33203840)
            }
            val fill = GradientDrawable().apply {
                cornerRadius = 6f
                setColor(color)
            }
            val clip = ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL)
            val layers = LayerDrawable(arrayOf(track, clip)).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
            binding.rssiBar.progressDrawable = layers
        }

        private fun colorRes(proximity: Proximity): Int = when (proximity) {
            Proximity.VERY_NEAR -> R.color.proximity_very_near
            Proximity.NEAR -> R.color.proximity_near
            Proximity.MID -> R.color.proximity_mid
            Proximity.FAR -> R.color.proximity_far
        }

        private fun badgeRes(proximity: Proximity): Int = when (proximity) {
            Proximity.VERY_NEAR -> R.drawable.bg_badge_very_near
            Proximity.NEAR -> R.drawable.bg_badge_near
            Proximity.MID -> R.drawable.bg_badge_mid
            Proximity.FAR -> R.drawable.bg_badge_far
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<DeviceInfo>() {
            override fun areItemsTheSame(oldItem: DeviceInfo, newItem: DeviceInfo): Boolean =
                oldItem.address == newItem.address

            override fun areContentsTheSame(oldItem: DeviceInfo, newItem: DeviceInfo): Boolean =
                oldItem == newItem
        }
    }
}
