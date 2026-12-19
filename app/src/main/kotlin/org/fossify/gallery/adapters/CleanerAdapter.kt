package org.fossify.gallery.adapters

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import org.fossify.commons.extensions.*
import org.fossify.gallery.R
import org.fossify.gallery.activities.SimpleActivity
import org.fossify.gallery.databinding.ItemCleanerGroupHeaderBinding
import org.fossify.gallery.databinding.ItemCleanerMediaBinding
import org.fossify.gallery.models.CleanerListRow

class CleanerAdapter(
    private val activity: SimpleActivity,
    private val onToggleItem: (path: String) -> Unit,
    private val onToggleGroup: (groupId: String) -> Unit,
    private val onPreviewItem: (path: String) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var rows: List<CleanerListRow> = emptyList()
    private var primaryColor: Int = activity.getProperPrimaryColor()
    private var textColor: Int = activity.getProperTextColor()

    fun updateThemeColors() {
        primaryColor = activity.getProperPrimaryColor()
        textColor = activity.getProperTextColor()
        notifyDataSetChanged()
    }

    fun submitRows(newRows: List<CleanerListRow>) {
        rows = newRows
        notifyDataSetChanged()
    }

    fun isHeader(position: Int): Boolean {
        return position in rows.indices && rows[position] is CleanerListRow.GroupHeader
    }

    override fun getItemViewType(position: Int): Int {
        return when (rows[position]) {
            is CleanerListRow.GroupHeader -> VIEW_TYPE_HEADER
            is CleanerListRow.MediaCard -> VIEW_TYPE_MEDIA
        }
    }

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> {
                val binding = ItemCleanerGroupHeaderBinding.inflate(inflater, parent, false)
                HeaderViewHolder(binding)
            }
            else -> {
                val binding = ItemCleanerMediaBinding.inflate(inflater, parent, false)
                MediaViewHolder(binding)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is CleanerListRow.GroupHeader -> (holder as HeaderViewHolder).bind(row)
            is CleanerListRow.MediaCard -> (holder as MediaViewHolder).bind(row)
        }
    }

    inner class HeaderViewHolder(
        private val binding: ItemCleanerGroupHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: CleanerListRow.GroupHeader) {
            val typeText = if (row.isExact) {
                activity.getString(R.string.cleaner_group_exact_title, row.count, row.reclaimableBytes.formatSize())
            } else {
                activity.getString(R.string.cleaner_group_similar_title, row.count, row.reclaimableBytes.formatSize())
            }
            binding.cleanerGroupTitle.text = typeText
            binding.cleanerGroupTitle.setTextColor(textColor)

            binding.cleanerGroupToggle.text = if (row.allRemovableSelected) {
                activity.getString(R.string.cleaner_group_deselect)
            } else {
                activity.getString(R.string.cleaner_group_select)
            }
            binding.cleanerGroupToggle.setTextColor(primaryColor)
            binding.cleanerGroupToggle.setOnClickListener {
                onToggleGroup(row.groupId)
            }
        }
    }

    inner class MediaViewHolder(
        private val binding: ItemCleanerMediaBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: CleanerListRow.MediaCard) {
            val item = row.item
            val medium = item.medium

            Glide.with(activity)
                .load(medium.path)
                .signature(medium.getKey())
                .centerCrop()
                .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
                .into(binding.cleanerItemThumbnail)

            // Keep / video badge
            binding.cleanerItemKeepBadge.beVisibleIf(item.isRecommendedKeep && !row.isLargeFileMode)
            val showVideoBadge = medium.isVideo() && !(item.isRecommendedKeep && !row.isLargeFileMode)
            binding.cleanerItemVideoBadge.beVisibleIf(showVideoBadge)
            if (showVideoBadge) {
                binding.cleanerItemVideoBadge.text = if (medium.videoDuration > 0) {
                    medium.videoDuration.getFormattedDuration()
                } else {
                    activity.getString(R.string.videos)
                }
            }

            // Size & resolution
            binding.cleanerItemSize.text = medium.size.formatSize()
            val resLabel = item.resolutionLabel()
            binding.cleanerItemResolution.beVisibleIf(resLabel.isNotEmpty())
            if (resLabel.isNotEmpty()) {
                binding.cleanerItemResolution.text = resLabel
            }

            // Selection state
            binding.cleanerItemSelectedBorder.beVisibleIf(row.isSelected)
            if (row.isSelected) {
                val border = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(Color.argb(40, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)))
                    setStroke(activity.resources.displayMetrics.density.times(3).toInt(), primaryColor)
                }
                binding.cleanerItemSelectedBorder.background = border

                val checkBg = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(primaryColor)
                }
                binding.cleanerItemCheck.background = checkBg
                binding.cleanerItemCheck.setImageResource(R.drawable.ic_cleaner_check_vector)
                binding.cleanerItemCheck.applyColorFilter(primaryColor.getContrastColor())
            } else {
                binding.cleanerItemCheck.setBackgroundResource(R.drawable.cleaner_check_unselected)
                binding.cleanerItemCheck.setImageDrawable(null)
            }

            binding.cleanerItemRoot.setOnClickListener {
                onToggleItem(medium.path)
            }
            binding.cleanerItemRoot.setOnLongClickListener {
                onPreviewItem(medium.path)
                true
            }
            binding.cleanerItemPreviewBtn.setOnClickListener {
                onPreviewItem(medium.path)
            }
        }
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_MEDIA = 1
    }
}
