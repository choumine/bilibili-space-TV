package com.bilibilispacetv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.ImageLoader
import coil.load
import com.bilibilispacetv.databinding.ItemPlaylistVideoBinding
import com.bilibilispacetv.model.VideoItem
import com.bilibilispacetv.util.SpaceIdParser

class PlaylistAdapter(
    private val imageLoader: ImageLoader,
    private val onVideoSelected: (Int) -> Unit,
    private val onNearStartFocused: (Int) -> Unit,
    private val onNearEndFocused: (Int) -> Unit
) : RecyclerView.Adapter<PlaylistAdapter.VideoViewHolder>() {

    private val items: MutableList<VideoItem> = mutableListOf()
    private var playingIndex: Int = -1
    private var hasMoreBefore: Boolean = false

    fun submitData(videos: List<VideoItem>, currentIndex: Int, hasMoreBefore: Boolean = false) {
        items.clear()
        items.addAll(videos)
        playingIndex = currentIndex
        this.hasMoreBefore = hasMoreBefore
        notifyDataSetChanged()
    }

    fun prependItems(newItems: List<VideoItem>, newPlayingIndex: Int, hasMoreBefore: Boolean) {
        if (newItems.isEmpty()) {
            setHasMoreBefore(hasMoreBefore)
            return
        }
        val wasAnchoredMidList = this.hasMoreBefore
        items.addAll(0, newItems)
        playingIndex = newPlayingIndex
        this.hasMoreBefore = hasMoreBefore
        notifyItemRangeInserted(0, newItems.size)
        if (wasAnchoredMidList != hasMoreBefore) {
            notifyItemRangeChanged(newItems.size, items.size - newItems.size)
        }
    }

    fun appendItems(newItems: List<VideoItem>) {
        if (newItems.isEmpty()) return
        val start = items.size
        items.addAll(newItems)
        notifyItemRangeInserted(start, newItems.size)
    }

    fun setHasMoreBefore(hasMoreBefore: Boolean) {
        if (this.hasMoreBefore != hasMoreBefore) {
            this.hasMoreBefore = hasMoreBefore
            if (items.isNotEmpty()) {
                notifyItemRangeChanged(0, items.size)
            }
        }
    }

    fun updatePlayingIndex(newIndex: Int) {
        val oldIndex = playingIndex
        playingIndex = newIndex
        if (oldIndex in items.indices) notifyItemChanged(oldIndex)
        if (newIndex in items.indices) notifyItemChanged(newIndex)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VideoViewHolder {
        val binding = ItemPlaylistVideoBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return VideoViewHolder(binding)
    }

    override fun onBindViewHolder(holder: VideoViewHolder, position: Int) {
        holder.bind(items[position], position, position == playingIndex)
    }

    override fun getItemCount(): Int = items.size

    inner class VideoViewHolder(
        private val binding: ItemPlaylistVideoBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(video: VideoItem, position: Int, isPlaying: Boolean) {
            binding.videoTitle.text = video.title
            binding.videoDurationBadge.text = SpaceIdParser.formatDuration(video.durationSeconds)
            binding.videoPlayingBadge.visibility = if (isPlaying) View.VISIBLE else View.GONE

            val playCount = SpaceIdParser.formatPlayCount(video.playCount)
            val metaParts = buildList {
                if (!hasMoreBefore) add("#${position + 1}")
                if (video.authorName.isNotBlank()) add(video.authorName)
                if (playCount.isNotBlank()) add(playCount)
            }
            binding.videoMeta.text = metaParts.joinToString(" · ")

            if (video.coverUrl.isNotBlank()) {
                binding.videoThumb.load(video.coverUrl, imageLoader) {
                    crossfade(150)
                }
            } else {
                binding.videoThumb.setImageDrawable(null)
            }

            binding.root.isSelected = isPlaying
            binding.root.setOnClickListener {
                val adapterPos = bindingAdapterPosition
                if (adapterPos != RecyclerView.NO_POSITION) {
                    onVideoSelected(adapterPos)
                }
            }
            binding.root.setOnFocusChangeListener { v, hasFocus ->
                v.animate()
                    .scaleX(if (hasFocus) 1.02f else 1.0f)
                    .scaleY(if (hasFocus) 1.02f else 1.0f)
                    .setDuration(120)
                    .start()
                if (hasFocus) {
                    val adapterPos = bindingAdapterPosition
                    if (adapterPos != RecyclerView.NO_POSITION) {
                        if (hasMoreBefore && adapterPos <= 5) {
                            onNearStartFocused(adapterPos)
                        }
                        if (adapterPos >= items.size - 6) {
                            onNearEndFocused(adapterPos)
                        }
                    }
                }
            }
        }
    }
}
