package org.fossify.gallery.activities

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import androidx.recyclerview.widget.GridLayoutManager
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.dialogs.RadioGroupDialog
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.FileDirItem
import org.fossify.commons.models.RadioItem
import org.fossify.gallery.R
import org.fossify.gallery.adapters.CleanerAdapter
import org.fossify.gallery.databinding.ActivityStorageCleanerBinding
import org.fossify.gallery.extensions.*
import org.fossify.gallery.helpers.*
import org.fossify.gallery.models.*
import java.io.File

class StorageCleanerActivity : SimpleActivity() {

    private val binding by viewBinding(ActivityStorageCleanerBinding::inflate)
    private lateinit var adapter: CleanerAdapter

    private var currentScanner: DuplicateScanner? = null
    private var scanSnapshot: DuplicateScanner.ScanSnapshot? = null
    private var scanResult: CleanerScanResult? = null
    private var isScanning = false

    private var currentMode = CleanerMode.EXACT_DUPLICATES
    private var similarityLevel = SimilarityLevel.NORMAL
    private var largeFileThreshold = LargeFileThreshold.MB_10

    private val selectedPathsByMode = hashMapOf(
        CleanerMode.EXACT_DUPLICATES to LinkedHashSet<String>(),
        CleanerMode.SIMILAR_PHOTOS to LinkedHashSet<String>(),
        CleanerMode.LARGE_FILES to LinkedHashSet<String>()
    )
    private val removedPaths = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        setupEdgeToEdge(
            padTopSystem = listOf(binding.cleanerAppbar),
            padBottomSystem = listOf(binding.cleanerBottomBar)
        )
        setupMaterialScrollListener(binding.cleanerRecycler, binding.cleanerAppbar)
        setupToolbar()
        setupTabsAndControls()
        setupRecycler()
        applyThemeColors()

        requestMediaPermissions(enableRationale = true) {
            startScan()
        }
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.cleanerAppbar, NavigationIcon.Arrow)
        applyThemeColors()
    }

    override fun onDestroy() {
        super.onDestroy()
        currentScanner?.cancel()
    }

    private fun setupToolbar() {
        binding.cleanerToolbar.title = getString(R.string.storage_cleaner)
        binding.cleanerToolbar.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.cleaner_rescan -> {
                    startScan()
                    true
                }
                R.id.cleaner_select_recommended -> {
                    selectRecommendedInCurrentMode()
                    true
                }
                R.id.cleaner_deselect_all -> {
                    currentSelectionSet().clear()
                    renderCurrentMode()
                    true
                }
                else -> false
            }
        }
    }

    private fun setupTabsAndControls() {
        binding.cleanerTabExact.setOnClickListener { switchMode(CleanerMode.EXACT_DUPLICATES) }
        binding.cleanerTabSimilar.setOnClickListener { switchMode(CleanerMode.SIMILAR_PHOTOS) }
        binding.cleanerTabLarge.setOnClickListener { switchMode(CleanerMode.LARGE_FILES) }

        binding.cleanerFilterChip.setOnClickListener {
            when (currentMode) {
                CleanerMode.SIMILAR_PHOTOS -> showSimilarityDialog()
                CleanerMode.LARGE_FILES -> showLargeFileThresholdDialog()
                CleanerMode.EXACT_DUPLICATES -> selectRecommendedInCurrentMode()
            }
        }

        binding.cleanerCancelScanBtn.setOnClickListener {
            currentScanner?.cancel()
            isScanning = false
            binding.cleanerProgressContainer.beGone()
            renderCurrentMode()
        }

        binding.cleanerActionButton.setOnClickListener {
            confirmAndCleanSelected()
        }
    }

    private fun setupRecycler() {
        adapter = CleanerAdapter(
            activity = this,
            onToggleItem = { path ->
                val set = currentSelectionSet()
                if (!set.add(path)) {
                    set.remove(path)
                }
                renderCurrentMode()
            },
            onToggleGroup = { groupId ->
                toggleGroupSelection(groupId)
            },
            onPreviewItem = { path ->
                openMediaPreview(path)
            }
        )

        val spanCount = 3
        val layoutManager = GridLayoutManager(this, spanCount).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    return if (adapter.isHeader(position)) spanCount else 1
                }
            }
        }
        binding.cleanerRecycler.layoutManager = layoutManager
        binding.cleanerRecycler.adapter = adapter
    }

    private fun applyThemeColors() {
        val textColor = getProperTextColor()
        val bgColor = getProperBackgroundColor()
        val primaryColor = getProperPrimaryColor()

        binding.cleanerRootContent.setBackgroundColor(bgColor)
        binding.cleanerSummaryText.setTextColor(textColor)
        binding.cleanerProgressText.setTextColor(textColor)
        binding.cleanerCancelScanBtn.setTextColor(textColor)
        binding.cleanerEmptyPlaceholder.setTextColor(textColor)
        binding.cleanerSelectedCount.setTextColor(textColor)
        binding.cleanerReclaimSize.setTextColor(primaryColor)

        val bottomBarBg = if (bgColor.getContrastColor() == Color.WHITE) {
            bgColor.lightenColor(6)
        } else {
            bgColor.darkenColor(4)
        }
        binding.cleanerBottomBar.setBackgroundColor(bottomBarBg)

        if (::adapter.isInitialized) {
            adapter.updateThemeColors()
        }
        updateTabStyles()
        updateBottomBar()
    }

    private fun switchMode(mode: CleanerMode) {
        if (currentMode == mode) return
        currentMode = mode
        updateTabStyles()
        renderCurrentMode()
    }

    private fun startScan() {
        currentScanner?.cancel()
        val scanner = DuplicateScanner(applicationContext)
        currentScanner = scanner
        isScanning = true
        removedPaths.clear()

        binding.cleanerProgressContainer.beVisible()
        binding.cleanerRecycler.beGone()
        binding.cleanerEmptyPlaceholder.beGone()
        binding.cleanerProgressBar.isIndeterminate = true
        binding.cleanerProgressText.text = getString(R.string.cleaner_scanning_loading)
        updateBottomBar()

        ensureBackgroundThread {
            val outcome = scanner.scan(
                similarityLevel = similarityLevel,
                largeFileThreshold = largeFileThreshold
            ) { progress ->
                runOnUiThread {
                    if (!isDestroyed && !isFinishing && currentScanner === scanner) {
                        updateProgressUi(progress)
                    }
                }
            }

            runOnUiThread {
                if (isDestroyed || isFinishing || currentScanner !== scanner) return@runOnUiThread
                isScanning = false
                binding.cleanerProgressContainer.beGone()

                if (outcome != null) {
                    val (result, snapshot) = outcome
                    scanResult = result
                    scanSnapshot = snapshot
                    autoSelectRecommendedDefaults(result)
                    renderCurrentMode()
                } else {
                    renderCurrentMode()
                }
            }
        }
    }

    private fun reclusterFromSnapshot() {
        val snapshot = scanSnapshot ?: return
        val scanner = DuplicateScanner(applicationContext)
        ensureBackgroundThread {
            val updated = scanner.reclusterFromSnapshot(
                snapshot = snapshot,
                similarityLevel = similarityLevel,
                largeFileThreshold = largeFileThreshold,
                removedPaths = removedPaths
            )
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                scanResult = updated
                // Refresh default selection for active mode cleanly
                when (currentMode) {
                    CleanerMode.SIMILAR_PHOTOS -> {
                        val set = selectedPathsByMode[CleanerMode.SIMILAR_PHOTOS]!!
                        set.clear()
                        updated.similarGroups.forEach { group ->
                            group.items.filter { !it.isRecommendedKeep }.forEach { set.add(it.medium.path) }
                        }
                    }
                    CleanerMode.LARGE_FILES -> {
                        val validLarge = updated.largeFiles.mapTo(HashSet()) { it.medium.path }
                        selectedPathsByMode[CleanerMode.LARGE_FILES]!!.retainAll(validLarge)
                    }
                    CleanerMode.EXACT_DUPLICATES -> {
                        val validExact = updated.exactGroups.flatMap { it.items }.mapTo(HashSet()) { it.medium.path }
                        selectedPathsByMode[CleanerMode.EXACT_DUPLICATES]!!.retainAll(validExact)
                    }
                }
                renderCurrentMode()
            }
        }
    }

    private fun autoSelectRecommendedDefaults(result: CleanerScanResult) {
        val exactSet = selectedPathsByMode[CleanerMode.EXACT_DUPLICATES]!!
        exactSet.clear()
        result.exactGroups.forEach { group ->
            group.items.filter { !it.isRecommendedKeep }.forEach { exactSet.add(it.medium.path) }
        }

        val similarSet = selectedPathsByMode[CleanerMode.SIMILAR_PHOTOS]!!
        similarSet.clear()
        result.similarGroups.forEach { group ->
            group.items.filter { !it.isRecommendedKeep }.forEach { similarSet.add(it.medium.path) }
        }

        // Large files are NOT auto-selected so users explicitly choose which big files to remove
        selectedPathsByMode[CleanerMode.LARGE_FILES]!!.clear()
    }

    private fun selectRecommendedInCurrentMode() {
        val result = scanResult ?: return
        val set = currentSelectionSet()
        set.clear()
        when (currentMode) {
            CleanerMode.EXACT_DUPLICATES -> {
                result.exactGroups.forEach { group ->
                    group.items.filter { !it.isRecommendedKeep }.forEach { set.add(it.medium.path) }
                }
            }
            CleanerMode.SIMILAR_PHOTOS -> {
                result.similarGroups.forEach { group ->
                    group.items.filter { !it.isRecommendedKeep }.forEach { set.add(it.medium.path) }
                }
            }
            CleanerMode.LARGE_FILES -> {
                result.largeFiles.forEach { set.add(it.medium.path) }
            }
        }
        renderCurrentMode()
    }

    private fun toggleGroupSelection(groupId: String) {
        val result = scanResult ?: return
        val groups = when (currentMode) {
            CleanerMode.EXACT_DUPLICATES -> result.exactGroups
            CleanerMode.SIMILAR_PHOTOS -> result.similarGroups
            CleanerMode.LARGE_FILES -> return
        }
        val group = groups.firstOrNull { it.id == groupId } ?: return
        val removable = group.items.filter { !it.isRecommendedKeep }.map { it.medium.path }
        val set = currentSelectionSet()
        val allSelected = removable.isNotEmpty() && removable.all { it in set }
        if (allSelected) {
            group.items.forEach { set.remove(it.medium.path) }
        } else {
            removable.forEach { set.add(it) }
        }
        renderCurrentMode()
    }

    private fun updateProgressUi(progress: CleanerScanProgress) {
        when (progress.stage) {
            ScanStage.LOADING_MEDIA -> {
                binding.cleanerProgressBar.isIndeterminate = true
                binding.cleanerProgressText.text = getString(R.string.cleaner_scanning_loading)
            }
            ScanStage.EXACT_DUPLICATES -> {
                if (progress.total > 0) {
                    binding.cleanerProgressBar.isIndeterminate = false
                    binding.cleanerProgressBar.max = progress.total
                    binding.cleanerProgressBar.progress = progress.processed
                    binding.cleanerProgressText.text = getString(
                        R.string.cleaner_scanning_exact,
                        progress.processed,
                        progress.total
                    )
                } else {
                    binding.cleanerProgressBar.isIndeterminate = true
                    binding.cleanerProgressText.text = getString(R.string.cleaner_scanning_loading)
                }
            }
            ScanStage.SIMILAR_PHOTOS -> {
                if (progress.total > 0) {
                    binding.cleanerProgressBar.isIndeterminate = false
                    binding.cleanerProgressBar.max = progress.total
                    binding.cleanerProgressBar.progress = progress.processed
                    binding.cleanerProgressText.text = getString(
                        R.string.cleaner_scanning_similar,
                        progress.processed,
                        progress.total
                    )
                }
            }
            ScanStage.FINALIZING -> {
                binding.cleanerProgressBar.isIndeterminate = true
                binding.cleanerProgressText.text = getString(R.string.cleaner_scanning_finalizing)
            }
        }
    }

    private fun renderCurrentMode() {
        val result = scanResult
        updateTabLabels(result)
        updateTabStyles()

        if (isScanning) {
            binding.cleanerRecycler.beGone()
            binding.cleanerEmptyPlaceholder.beGone()
            binding.cleanerSummaryBar.beGone()
            updateBottomBar()
            return
        }

        if (result == null) {
            binding.cleanerRecycler.beGone()
            binding.cleanerSummaryBar.beGone()
            binding.cleanerEmptyPlaceholder.beVisible()
            binding.cleanerEmptyPlaceholder.text = getString(R.string.cleaner_scan_cancelled)
            updateBottomBar()
            return
        }

        binding.cleanerSummaryBar.beVisible()
        val selected = currentSelectionSet()
        val rows = ArrayList<CleanerListRow>()

        when (currentMode) {
            CleanerMode.EXACT_DUPLICATES -> {
                val totalReclaim = result.exactGroups.sumOf { it.reclaimableBytes }
                binding.cleanerSummaryText.text = getString(
                    R.string.cleaner_summary_groups,
                    result.exactGroups.size,
                    totalReclaim.formatSize()
                )
                binding.cleanerFilterChip.beVisibleIf(result.exactGroups.isNotEmpty())
                binding.cleanerFilterChip.text = getString(R.string.cleaner_select_recommended)
                binding.cleanerFilterChip.setTextColor(getProperPrimaryColor())

                for (group in result.exactGroups) {
                    val removable = group.items.filter { !it.isRecommendedKeep }
                    val allRemovableSelected = removable.isNotEmpty() && removable.all { it.medium.path in selected }
                    rows.add(
                        CleanerListRow.GroupHeader(
                            groupId = group.id,
                            count = group.items.size,
                            reclaimableBytes = group.reclaimableBytes,
                            isExact = true,
                            allRemovableSelected = allRemovableSelected
                        )
                    )
                    for (item in group.items) {
                        rows.add(
                            CleanerListRow.MediaCard(
                                groupId = group.id,
                                item = item,
                                isSelected = item.medium.path in selected,
                                isLargeFileMode = false
                            )
                        )
                    }
                }
            }

            CleanerMode.SIMILAR_PHOTOS -> {
                val totalReclaim = result.similarGroups.sumOf { it.reclaimableBytes }
                binding.cleanerSummaryText.text = getString(
                    R.string.cleaner_summary_groups,
                    result.similarGroups.size,
                    totalReclaim.formatSize()
                )
                binding.cleanerFilterChip.beVisible()
                binding.cleanerFilterChip.text = getString(R.string.cleaner_similarity_chip, getSimilarityLabel(similarityLevel))
                binding.cleanerFilterChip.setTextColor(getProperPrimaryColor())

                for (group in result.similarGroups) {
                    val removable = group.items.filter { !it.isRecommendedKeep }
                    val allRemovableSelected = removable.isNotEmpty() && removable.all { it.medium.path in selected }
                    rows.add(
                        CleanerListRow.GroupHeader(
                            groupId = group.id,
                            count = group.items.size,
                            reclaimableBytes = group.reclaimableBytes,
                            isExact = false,
                            allRemovableSelected = allRemovableSelected
                        )
                    )
                    for (item in group.items) {
                        rows.add(
                            CleanerListRow.MediaCard(
                                groupId = group.id,
                                item = item,
                                isSelected = item.medium.path in selected,
                                isLargeFileMode = false
                            )
                        )
                    }
                }
            }

            CleanerMode.LARGE_FILES -> {
                val totalSize = result.largeFiles.sumOf { it.medium.size }
                binding.cleanerSummaryText.text = getString(
                    R.string.cleaner_summary_large,
                    result.largeFiles.size,
                    totalSize.formatSize()
                )
                binding.cleanerFilterChip.beVisible()
                binding.cleanerFilterChip.text = getString(R.string.cleaner_large_chip, getThresholdLabel(largeFileThreshold))
                binding.cleanerFilterChip.setTextColor(getProperPrimaryColor())

                for (item in result.largeFiles) {
                    rows.add(
                        CleanerListRow.MediaCard(
                            groupId = "large",
                            item = item,
                            isSelected = item.medium.path in selected,
                            isLargeFileMode = true
                        )
                    )
                }
            }
        }

        if (rows.isEmpty()) {
            binding.cleanerRecycler.beGone()
            binding.cleanerEmptyPlaceholder.beVisible()
            binding.cleanerEmptyPlaceholder.text = when (currentMode) {
                CleanerMode.EXACT_DUPLICATES -> getString(R.string.cleaner_no_exact_duplicates)
                CleanerMode.SIMILAR_PHOTOS -> getString(R.string.cleaner_no_similar_photos)
                CleanerMode.LARGE_FILES -> getString(R.string.cleaner_no_large_files, getThresholdLabel(largeFileThreshold))
            }
        } else {
            binding.cleanerEmptyPlaceholder.beGone()
            binding.cleanerRecycler.beVisible()
            adapter.submitRows(rows)
        }

        updateBottomBar()
    }

    private fun updateTabLabels(result: CleanerScanResult?) {
        if (result == null) {
            binding.cleanerTabExact.text = getString(R.string.cleaner_tab_exact)
            binding.cleanerTabSimilar.text = getString(R.string.cleaner_tab_similar)
            binding.cleanerTabLarge.text = getString(R.string.cleaner_tab_large)
        } else {
            binding.cleanerTabExact.text = "${getString(R.string.cleaner_tab_exact)} (${result.exactGroups.size})"
            binding.cleanerTabSimilar.text = "${getString(R.string.cleaner_tab_similar)} (${result.similarGroups.size})"
            binding.cleanerTabLarge.text = "${getString(R.string.cleaner_tab_large)} (${result.largeFiles.size})"
        }
    }

    private fun updateTabStyles() {
        val primaryColor = getProperPrimaryColor()
        val textColor = getProperTextColor()
        val contrastColor = primaryColor.getContrastColor()
        val radiusPx = resources.displayMetrics.density * 18f

        fun styleTab(view: android.widget.TextView, active: Boolean) {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                if (active) {
                    setColor(primaryColor)
                } else {
                    setColor(Color.argb(28, Color.red(textColor), Color.green(textColor), Color.blue(textColor)))
                }
            }
            view.background = bg
            view.setTextColor(if (active) contrastColor else textColor)
        }

        styleTab(binding.cleanerTabExact, currentMode == CleanerMode.EXACT_DUPLICATES)
        styleTab(binding.cleanerTabSimilar, currentMode == CleanerMode.SIMILAR_PHOTOS)
        styleTab(binding.cleanerTabLarge, currentMode == CleanerMode.LARGE_FILES)
    }

    private fun updateBottomBar() {
        val selectedMedia = getSelectedMediaInCurrentMode()
        val count = selectedMedia.size
        val bytes = selectedMedia.sumOf { it.size }

        binding.cleanerSelectedCount.text = getString(R.string.cleaner_selected_count, count)
        binding.cleanerReclaimSize.text = getString(R.string.cleaner_reclaimable_size, bytes.formatSize())

        val useBin = config.useRecycleBin
        binding.cleanerActionButton.text = if (useBin) {
            getString(R.string.cleaner_move_to_recycle_bin)
        } else {
            getString(org.fossify.commons.R.string.delete)
        }

        val primaryColor = getProperPrimaryColor()
        val enabled = count > 0 && !isScanning
        binding.cleanerActionButton.isEnabled = enabled
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = resources.displayMetrics.density * 22f
            setColor(
                if (enabled) primaryColor
                else Color.argb(90, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor))
            )
        }
        binding.cleanerActionButton.background = bg
        binding.cleanerActionButton.setTextColor(primaryColor.getContrastColor())
    }

    private fun showSimilarityDialog() {
        val items = arrayListOf(
            RadioItem(SimilarityLevel.STRICT.ordinal, getString(R.string.cleaner_similarity_strict)),
            RadioItem(SimilarityLevel.NORMAL.ordinal, getString(R.string.cleaner_similarity_normal)),
            RadioItem(SimilarityLevel.LOOSE.ordinal, getString(R.string.cleaner_similarity_loose))
        )
        RadioGroupDialog(this, items, similarityLevel.ordinal) { selected ->
            val level = SimilarityLevel.entries[(selected as Int).coerceIn(0, SimilarityLevel.entries.lastIndex)]
            if (level != similarityLevel) {
                similarityLevel = level
                reclusterFromSnapshot()
            }
        }
    }

    private fun showLargeFileThresholdDialog() {
        val items = arrayListOf(
            RadioItem(LargeFileThreshold.MB_10.ordinal, "≥ 10 MB"),
            RadioItem(LargeFileThreshold.MB_50.ordinal, "≥ 50 MB"),
            RadioItem(LargeFileThreshold.MB_100.ordinal, "≥ 100 MB")
        )
        RadioGroupDialog(this, items, largeFileThreshold.ordinal) { selected ->
            val threshold = LargeFileThreshold.entries[(selected as Int).coerceIn(0, LargeFileThreshold.entries.lastIndex)]
            if (threshold != largeFileThreshold) {
                largeFileThreshold = threshold
                reclusterFromSnapshot()
            }
        }
    }

    private fun confirmAndCleanSelected() {
        val selectedMedia = getSelectedMediaInCurrentMode()
        if (selectedMedia.isEmpty()) return

        val totalSize = selectedMedia.sumOf { it.size }.formatSize()
        val useBin = config.useRecycleBin
        val message = if (useBin) {
            getString(R.string.cleaner_confirm_move_bin, selectedMedia.size, totalSize)
        } else {
            getString(R.string.cleaner_confirm_delete, selectedMedia.size, totalSize)
        }

        handleDeletePasswordProtection {
            ConfirmationDialog(this, message) {
                performCleanup(selectedMedia, useBin)
            }
        }
    }

    private fun performCleanup(mediaToClean: List<Medium>, useRecycleBin: Boolean) {
        val fileDirItems = mediaToClean
            .filter { File(it.path).isFile && it.path.isMediaFile() }
            .map { it.toFileDirItem() } as ArrayList<FileDirItem>

        if (fileDirItems.isEmpty()) return

        if (useRecycleBin) {
            val movingMsg = resources.getQuantityString(
                org.fossify.commons.R.plurals.moving_items_into_bin,
                fileDirItems.size,
                fileDirItems.size
            )
            toast(movingMsg)

            val paths = fileDirItems.map { it.path } as ArrayList<String>
            movePathsInRecycleBin(paths) { success ->
                if (success) {
                    finalizeDeleteFiles(fileDirItems, movedToBin = true)
                } else {
                    toast(org.fossify.commons.R.string.unknown_error_occurred)
                }
            }
        } else {
            val deletingMsg = resources.getQuantityString(
                org.fossify.commons.R.plurals.deleting_items,
                fileDirItems.size,
                fileDirItems.size
            )
            toast(deletingMsg)
            finalizeDeleteFiles(fileDirItems, movedToBin = false)
        }
    }

    private fun finalizeDeleteFiles(fileDirItems: ArrayList<FileDirItem>, movedToBin: Boolean) {
        deleteFiles(fileDirItems) { success ->
            if (!success) {
                toast(org.fossify.commons.R.string.unknown_error_occurred)
                return@deleteFiles
            }

            val deletedPaths = fileDirItems.map { it.path }
            val freedBytes = fileDirItems.sumOf { it.size }
            removedPaths.addAll(deletedPaths)
            selectedPathsByMode.values.forEach { it.removeAll(deletedPaths.toSet()) }

            ensureBackgroundThread {
                try {
                    mediaHashDB.deleteByPaths(deletedPaths)
                } catch (_: Throwable) {
                }
                if (!movedToBin) {
                    deletedPaths.forEach { path ->
                        deleteDBPath(path)
                    }
                }
            }

            toast(getString(R.string.cleaner_freed_toast, deletedPaths.size, freedBytes.formatSize()))
            reclusterFromSnapshot()
        }
    }

    private fun openMediaPreview(path: String) {
        if (!path.isVideoFast()) {
            Intent(this, ViewPagerActivity::class.java).apply {
                putExtra(PATH, path)
                putExtra(SHOW_ALL, false)
                startActivity(this)
            }
            return
        }

        when (config.videoPlayerType) {
            VIDEO_PLAYER_SYSTEM -> openPath(path = path, forceChooser = false)
            VIDEO_PLAYER_APP -> if (config.gestureVideoPlayer) launchGesturePlayer(path) else {
                Intent(this, ViewPagerActivity::class.java).apply {
                    putExtra(PATH, path)
                    putExtra(SHOW_ALL, false)
                    startActivity(this)
                }
            }
            else -> {
                Intent(this, ViewPagerActivity::class.java).apply {
                    putExtra(PATH, path)
                    putExtra(SHOW_ALL, false)
                    startActivity(this)
                }
            }
        }
    }

    private fun currentSelectionSet(): LinkedHashSet<String> = selectedPathsByMode[currentMode]!!

    private fun getSelectedMediaInCurrentMode(): List<Medium> {
        val result = scanResult ?: return emptyList()
        val selected = currentSelectionSet()
        if (selected.isEmpty()) return emptyList()

        val allItemsInMode: List<Medium> = when (currentMode) {
            CleanerMode.EXACT_DUPLICATES -> result.exactGroups.flatMap { it.items }.map { it.medium }
            CleanerMode.SIMILAR_PHOTOS -> result.similarGroups.flatMap { it.items }.map { it.medium }
            CleanerMode.LARGE_FILES -> result.largeFiles.map { it.medium }
        }
        return allItemsInMode.filter { it.path in selected }.distinctBy { it.path }
    }

    private fun getSimilarityLabel(level: SimilarityLevel): String = when (level) {
        SimilarityLevel.STRICT -> getString(R.string.cleaner_similarity_strict_short)
        SimilarityLevel.NORMAL -> getString(R.string.cleaner_similarity_normal_short)
        SimilarityLevel.LOOSE -> getString(R.string.cleaner_similarity_loose_short)
    }

    private fun getThresholdLabel(threshold: LargeFileThreshold): String = when (threshold) {
        LargeFileThreshold.MB_10 -> "10 MB"
        LargeFileThreshold.MB_50 -> "50 MB"
        LargeFileThreshold.MB_100 -> "100 MB"
    }
}
