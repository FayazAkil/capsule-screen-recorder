package com.capsule.recorder

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.capsule.recorder.databinding.ItemRecordingBinding

class RecordingsAdapter(
    private val onOpen: (RecordingItem) -> Unit,
    private val onDelete: (RecordingItem) -> Unit
) : RecyclerView.Adapter<RecordingsAdapter.Holder>() {

    private var items: List<RecordingItem> = emptyList()

    @SuppressLint("NotifyDataSetChanged")
    fun submit(newItems: List<RecordingItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    class Holder(val binding: ItemRecordingBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemRecordingBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.binding.tvName.text = item.name
        holder.binding.tvMeta.text = "${formatDuration(item.durationMs)}  ·  ${formatSize(item.sizeBytes)}"
        holder.binding.root.setOnClickListener { onOpen(item) }
        holder.binding.btnDelete.setOnClickListener { onDelete(item) }
    }
}
