package com.dlna.tvplayer.ui.library

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.dlna.tvplayer.databinding.ItemLibraryRowBinding
import com.dlna.tvplayer.ui.MediaTitleResolver
import com.dlna.tvplayer.ui.MediaTitleUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 浏览列表适配器：每行可获焦，遥控器上下移动、确认打开。 */
class LibraryAdapter(
    private val titleResolver: MediaTitleResolver,
    private val scope: CoroutineScope,
    private val onClick: (LibraryRow) -> Unit,
) : ListAdapter<LibraryRow, LibraryAdapter.RowHolder>(DIFF) {

    class RowHolder(val binding: ItemLibraryRowBinding) : RecyclerView.ViewHolder(binding.root) {
        var boundKey: String? = null
        var titleJob: Job? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder =
        RowHolder(ItemLibraryRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: RowHolder, position: Int) {
        val row = getItem(position)
        val key = "${row.objectId}|${row.title}"
        holder.boundKey = key
        holder.titleJob?.cancel()
        holder.titleJob = null
        if (row.isContainer) {
            holder.binding.libraryRowTitle.text = row.title
            holder.binding.libraryRowFile.text = ""
            holder.binding.libraryRowFile.visibility = View.GONE
        } else if (row.rawTitleOnly) {
            MediaTitleUi.show(
                holder.binding.libraryRowTitle,
                holder.binding.libraryRowFile,
                MediaTitleUi.rawDisplay(row.title),
            )
        } else {
            MediaTitleUi.show(
                holder.binding.libraryRowTitle,
                holder.binding.libraryRowFile,
                titleResolver.local(row.title),
            )
            holder.titleJob = scope.launch {
                val display = titleResolver.resolve(row.title, allowFetch = true, durationMs = row.durationMs)
                if (holder.boundKey == key) {
                    MediaTitleUi.show(holder.binding.libraryRowTitle, holder.binding.libraryRowFile, display)
                }
            }
        }
        holder.binding.libraryRowSubtitle.text = row.subtitle.orEmpty()
        holder.binding.libraryRowSubtitle.visibility =
            if (row.subtitle.isNullOrBlank()) View.GONE else View.VISIBLE
        holder.binding.root.setOnClickListener { onClick(row) }
    }

    override fun onViewRecycled(holder: RowHolder) {
        holder.titleJob?.cancel()
        holder.titleJob = null
        holder.boundKey = null
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<LibraryRow>() {
            override fun areItemsTheSame(oldItem: LibraryRow, newItem: LibraryRow): Boolean =
                oldItem.objectId == newItem.objectId && oldItem.isContainer == newItem.isContainer

            override fun areContentsTheSame(oldItem: LibraryRow, newItem: LibraryRow): Boolean =
                oldItem == newItem
        }
    }
}
