package com.bilibilispacetv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bilibilispacetv.databinding.ItemSpaceChannelBinding
import com.bilibilispacetv.model.SpaceChannel

class SpaceChannelAdapter(
    private val onPlayClick: (SpaceChannel) -> Unit,
    private val onDeleteClick: (SpaceChannel) -> Unit
) : RecyclerView.Adapter<SpaceChannelAdapter.SpaceViewHolder>() {

    private var channels: List<SpaceChannel> = emptyList()
    private var activeMid: String = ""

    fun submitData(spaces: List<SpaceChannel>, currentMid: String) {
        channels = spaces.toList()
        activeMid = currentMid
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SpaceViewHolder {
        val binding = ItemSpaceChannelBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return SpaceViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SpaceViewHolder, position: Int) {
        val channel = channels[position]
        holder.bind(
            channel = channel,
            isActive = channel.mid == activeMid,
            canDelete = channels.size > 1
        )
    }

    override fun getItemCount(): Int = channels.size

    inner class SpaceViewHolder(
        private val binding: ItemSpaceChannelBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(channel: SpaceChannel, isActive: Boolean, canDelete: Boolean) {
            binding.spaceNameText.text = channel.displayName()
            binding.spaceMidText.text = "Space ID: ${channel.mid}"
            binding.spaceActiveBadge.visibility = if (isActive) View.VISIBLE else View.GONE
            binding.root.isSelected = isActive

            binding.btnPlaySpace.text = if (isActive) "播放中" else "切换"
            binding.btnPlaySpace.setOnClickListener {
                onPlayClick(channel)
            }

            binding.btnDeleteSpace.alpha = if (canDelete) 1.0f else 0.45f
            binding.btnDeleteSpace.setOnClickListener {
                onDeleteClick(channel)
            }
        }
    }
}
