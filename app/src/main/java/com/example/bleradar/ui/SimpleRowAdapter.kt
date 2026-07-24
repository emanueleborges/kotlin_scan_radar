package com.example.bleradar.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.bleradar.databinding.ItemSimpleRowBinding

class SimpleRowAdapter : RecyclerView.Adapter<SimpleRowAdapter.VH>() {
    private var rows: List<Pair<String, String>> = emptyList()

    fun submit(list: List<Pair<String, String>>) {
        rows = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemSimpleRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun getItemCount(): Int = rows.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val (a, b) = rows[position]
        holder.b.tvLine1.text = a
        holder.b.tvLine2.text = b
    }

    class VH(val b: ItemSimpleRowBinding) : RecyclerView.ViewHolder(b.root)
}
