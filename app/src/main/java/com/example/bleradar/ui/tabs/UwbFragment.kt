package com.example.bleradar.ui.tabs

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.example.bleradar.databinding.FragmentUwbBinding
import com.example.bleradar.locate.UwbCapability
import kotlin.math.sin

/**
 * Aba UWB / Nearby Ranging.
 * Detecta hardware; se ausente (caso típico do Pi), mostra demo educativa de ToF.
 */
class UwbFragment : Fragment() {

    private var _binding: FragmentUwbBinding? = null
    private val binding get() = _binding!!
    private val handler = Handler(Looper.getMainLooper())
    private var demoStep = 0
    private var hasUwb = false

    private val demoRunnable = object : Runnable {
        override fun run() {
            if (_binding == null || hasUwb) return
            demoStep++
            // Distância “demo” oscilando ~0.3–2.5 m
            val meters = 1.4 + 1.1 * sin(demoStep / 8.0)
            binding.tvUwbDemo.text = buildString {
                appendLine("Demo ToF (simulada — sem chip UWB)")
                appendLine("ranging ≈ ${"%.2f".format(meters)} m")
                appendLine("precisão típica real: 10–30 cm")
                append("API: android.uwb / android.ranging")
            }
            handler.postDelayed(this, 400)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentUwbBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.btnUwbRefresh.setOnClickListener { refresh() }
        refresh()
    }

    private fun refresh() {
        val report = UwbCapability.probe(requireContext())
        hasUwb = report.hasFeature && report.enabled != false
        binding.tvUwbStatus.text = report.summary
        binding.tvUwbDetails.text = report.details
        handler.removeCallbacks(demoRunnable)
        if (!report.hasFeature) {
            handler.post(demoRunnable)
        } else {
            binding.tvUwbDemo.text = if (report.enabled == true) {
                "Chip UWB detectado. Use um peer UWB (tag/fone) com sessão de ranging do fabricante / Play Services."
            } else {
                "Ligue o UWB nas configurações do aparelho para iniciar ranging."
            }
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(demoRunnable)
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null && !hasUwb) handler.post(demoRunnable)
    }

    override fun onDestroyView() {
        handler.removeCallbacks(demoRunnable)
        _binding = null
        super.onDestroyView()
    }
}
