package org.fossify.gallery.models

enum class CleanerMode {
    EXACT_DUPLICATES,
    SIMILAR_PHOTOS,
    LARGE_FILES
}

enum class SimilarityLevel(val maxHammingDistance: Int) {
    STRICT(5),
    NORMAL(8),
    LOOSE(12)
}

enum class LargeFileThreshold(val minBytes: Long) {
    MB_10(10L * 1024L * 1024L),
    MB_50(50L * 1024L * 1024L),
    MB_100(100L * 1024L * 1024L)
}

data class CleanerMediaItem(
    val medium: Medium,
    val width: Int = 0,
    val height: Int = 0,
    val isRecommendedKeep: Boolean = false
) {
    val resolutionPixels: Long
        get() = width.toLong() * height.toLong()

    fun resolutionLabel(): String = if (width > 0 && height > 0) "${width}×${height}" else ""
}

data class CleanerGroup(
    val id: String,
    val mode: CleanerMode,
    val items: List<CleanerMediaItem>
) {
    val reclaimableBytes: Long
        get() = items.filter { !it.isRecommendedKeep }.sumOf { it.medium.size }
}

sealed class CleanerListRow {
    data class GroupHeader(
        val groupId: String,
        val count: Int,
        val reclaimableBytes: Long,
        val isExact: Boolean,
        val allRemovableSelected: Boolean
    ) : CleanerListRow()

    data class MediaCard(
        val groupId: String,
        val item: CleanerMediaItem,
        val isSelected: Boolean,
        val isLargeFileMode: Boolean = false
    ) : CleanerListRow()
}

data class CleanerScanResult(
    val totalMediaScanned: Int,
    val exactGroups: List<CleanerGroup>,
    val similarGroups: List<CleanerGroup>,
    val largeFiles: List<CleanerMediaItem>
)

data class CleanerScanProgress(
    val stage: ScanStage,
    val processed: Int,
    val total: Int
)

enum class ScanStage {
    LOADING_MEDIA,
    EXACT_DUPLICATES,
    SIMILAR_PHOTOS,
    FINALIZING
}
