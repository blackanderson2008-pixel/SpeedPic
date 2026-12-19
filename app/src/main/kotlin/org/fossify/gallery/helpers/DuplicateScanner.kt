package org.fossify.gallery.helpers

import android.content.Context
import org.fossify.commons.helpers.FAVORITES
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.getFavoritePaths
import org.fossify.gallery.extensions.mediaHashDB
import org.fossify.gallery.models.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure algorithmic clustering & ranking engine for exact duplicates, similar photos (BK-Tree + Union-Find),
 * and large files. Separated from Android Context for deterministic JVM unit testing.
 */
object DuplicateClusteringEngine {

    data class HashedCandidate(
        val medium: Medium,
        val fullHash: String? = null,
        val dhash: Long? = null,
        val width: Int = 0,
        val height: Int = 0
    )

    fun buildExactGroups(candidates: List<HashedCandidate>): List<CleanerGroup> {
        val byHash = candidates
            .filter { !it.fullHash.isNullOrEmpty() }
            .groupBy { it.fullHash!! }
            .filter { it.value.size >= 2 }

        return byHash.entries.map { (hash, members) ->
            val ranked = rankAndMarkBest(members)
            CleanerGroup(
                id = "exact_$hash",
                mode = CleanerMode.EXACT_DUPLICATES,
                items = ranked
            )
        }.sortedByDescending { it.reclaimableBytes }
    }

    fun buildSimilarGroups(
        candidates: List<HashedCandidate>,
        maxHammingDistance: Int,
        exactGroups: List<CleanerGroup>
    ): List<CleanerGroup> {
        val withHash = candidates.filter { it.dhash != null }
        if (withHash.size < 2) return emptyList()

        // Map each path to its exact duplicate group id (if any) so pure exact-only groups aren't duplicated in Similar tab
        val pathToExactGroupId = HashMap<String, String>()
        exactGroups.forEach { group ->
            group.items.forEach { item ->
                pathToExactGroupId[item.medium.path] = group.id
            }
        }

        val uf = UnionFind(withHash.size)
        val bkTree = BkTree()

        for (i in withHash.indices) {
            val cur = withHash[i]
            val curHash = cur.dhash!!
            val matches = bkTree.search(curHash, maxHammingDistance)
            for (matchIdx in matches) {
                val other = withHash[matchIdx]
                if (ImageHashUtil.areAspectRatiosCompatible(cur.width, cur.height, other.width, other.height)) {
                    uf.union(i, matchIdx)
                }
            }
            bkTree.insert(curHash, i)
        }

        val clusters = HashMap<Int, ArrayList<HashedCandidate>>()
        for (i in withHash.indices) {
            val root = uf.find(i)
            clusters.getOrPut(root) { ArrayList() }.add(withHash[i])
        }

        val result = ArrayList<CleanerGroup>()
        var groupIndex = 0
        for (members in clusters.values) {
            if (members.size < 2) continue

            // Skip if ALL members already belong to the exact same exact-duplicate group
            val exactIds = members.map { pathToExactGroupId[it.medium.path] }.toSet()
            if (exactIds.size == 1 && exactIds.first() != null) {
                continue
            }

            val ranked = rankAndMarkBest(members)
            result.add(
                CleanerGroup(
                    id = "similar_${groupIndex++}_${ranked.first().medium.path.hashCode()}",
                    mode = CleanerMode.SIMILAR_PHOTOS,
                    items = ranked
                )
            )
        }

        return result.sortedByDescending { it.reclaimableBytes }
    }

    fun buildLargeFiles(
        candidates: List<HashedCandidate>,
        minBytes: Long
    ): List<CleanerMediaItem> {
        return candidates
            .filter { it.medium.size >= minBytes }
            .sortedByDescending { it.medium.size }
            .map {
                CleanerMediaItem(
                    medium = it.medium,
                    width = it.width,
                    height = it.height,
                    isRecommendedKeep = false
                )
            }
    }

    /**
     * Ranks items so the best one to keep comes first and is flagged with isRecommendedKeep = true.
     * Priority: Favorite > Higher Resolution > Larger File Size > Earlier Original Timestamp > Shorter Path
     */
    fun rankAndMarkBest(members: List<HashedCandidate>): List<CleanerMediaItem> {
        val sorted = members.sortedWith(
            compareByDescending<HashedCandidate> { it.medium.isFavorite }
                .thenByDescending { it.width.toLong() * it.height.toLong() }
                .thenByDescending { it.medium.size }
                .thenBy { effectiveTimestamp(it.medium) }
                .thenBy { it.medium.path.length }
                .thenBy { it.medium.path }
        )

        return sorted.mapIndexed { index, candidate ->
            CleanerMediaItem(
                medium = candidate.medium,
                width = candidate.width,
                height = candidate.height,
                isRecommendedKeep = index == 0
            )
        }
    }

    private fun effectiveTimestamp(medium: Medium): Long {
        val ts = if (medium.taken > 0L) medium.taken else medium.modified
        return if (ts > 0L) ts else Long.MAX_VALUE
    }

    private class UnionFind(size: Int) {
        private val parent = IntArray(size) { it }
        private val rank = IntArray(size)

        fun find(x: Int): Int {
            var root = x
            while (parent[root] != root) {
                parent[root] = parent[parent[root]]
                root = parent[root]
            }
            return root
        }

        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra == rb) return
            when {
                rank[ra] < rank[rb] -> parent[ra] = rb
                rank[ra] > rank[rb] -> parent[rb] = ra
                else -> {
                    parent[rb] = ra
                    rank[ra]++
                }
            }
        }
    }

    private class BkTree {
        private class Node(val hash: Long) {
            val indices = ArrayList<Int>(1)
            val children = HashMap<Int, Node>()
        }

        private var root: Node? = null

        fun insert(hash: Long, index: Int) {
            val curRoot = root
            if (curRoot == null) {
                root = Node(hash).apply { indices.add(index) }
                return
            }

            var node: Node = curRoot
            while (true) {
                val dist = ImageHashUtil.hammingDistance(hash, node.hash)
                if (dist == 0) {
                    node.indices.add(index)
                    return
                }
                val child = node.children[dist]
                if (child == null) {
                    node.children[dist] = Node(hash).apply { indices.add(index) }
                    return
                }
                node = child
            }
        }

        fun search(queryHash: Long, maxDistance: Int): List<Int> {
            val curRoot = root ?: return emptyList()
            val results = ArrayList<Int>()
            val stack = ArrayDeque<Node>()
            stack.addLast(curRoot)

            while (stack.isNotEmpty()) {
                val node = stack.removeLast()
                val dist = ImageHashUtil.hammingDistance(queryHash, node.hash)
                if (dist <= maxDistance) {
                    results.addAll(node.indices)
                }
                val low = dist - maxDistance
                val high = dist + maxDistance
                for ((edgeDist, child) in node.children) {
                    if (edgeDist in low..high) {
                        stack.addLast(child)
                    }
                }
            }
            return results
        }
    }
}

/**
 * Coordinates scanning media on device with Room hash caching, progress callbacks, and cancellation.
 */
class DuplicateScanner(private val context: Context) {

    data class ScanSnapshot(
        val candidates: List<DuplicateClusteringEngine.HashedCandidate>,
        val exactGroups: List<CleanerGroup>
    )

    private val cancelled = AtomicBoolean(false)
    private val mediaFetcher = MediaFetcher(context)

    fun cancel() {
        cancelled.set(true)
        mediaFetcher.shouldStop = true
    }

    fun isCancelled(): Boolean = cancelled.get()

    fun scan(
        similarityLevel: SimilarityLevel,
        largeFileThreshold: LargeFileThreshold,
        onProgress: (CleanerScanProgress) -> Unit
    ): Pair<CleanerScanResult, ScanSnapshot>? {
        cancelled.set(false)
        mediaFetcher.shouldStop = false

        onProgress(CleanerScanProgress(ScanStage.LOADING_MEDIA, 0, 0))
        val allMedia = loadAllValidMedia()
        if (isCancelled()) return null

        val hashDao = context.mediaHashDB
        val cachedByPath = hashDao.getAll().associateBy { it.fullPath }.toMutableMap()
        val pendingCacheUpdates = ArrayList<MediaHash>()

        fun getOrInitRecord(medium: Medium): MediaHash {
            val existing = cachedByPath[medium.path]
            return if (existing != null && existing.size == medium.size && existing.lastModified == medium.modified) {
                existing
            } else {
                MediaHash(
                    id = existing?.id,
                    fullPath = medium.path,
                    lastModified = medium.modified,
                    size = medium.size
                )
            }
        }

        fun flushCacheBatch(force: Boolean = false) {
            if (pendingCacheUpdates.size >= CACHE_FLUSH_BATCH_SIZE || (force && pendingCacheUpdates.isNotEmpty())) {
                try {
                    hashDao.insertAll(pendingCacheUpdates.toList())
                } catch (_: Throwable) {
                }
                pendingCacheUpdates.clear()
            }
        }

        // Stage 1 & 2 & 3: Exact Duplicates
        val sizeGroups = allMedia.filter { it.size > 0L }.groupBy { it.size }.filter { it.value.size >= 2 }
        val exactCandidatesCount = sizeGroups.values.sumOf { it.size }
        var exactProcessed = 0
        onProgress(CleanerScanProgress(ScanStage.EXACT_DUPLICATES, 0, exactCandidatesCount))

        val recordsByPath = HashMap<String, MediaHash>(allMedia.size)
        for (medium in allMedia) {
            recordsByPath[medium.path] = getOrInitRecord(medium)
        }

        for ((_, sameSizeList) in sizeGroups) {
            if (isCancelled()) {
                flushCacheBatch(force = true)
                return null
            }

            // Stage 2: Partial hash
            val partialGroups = HashMap<String, ArrayList<Medium>>()
            for (medium in sameSizeList) {
                if (isCancelled()) {
                    flushCacheBatch(force = true)
                    return null
                }
                val record = recordsByPath[medium.path]!!
                var partial = record.partialHash
                if (partial == null) {
                    partial = ImageHashUtil.computePartialSha256(File(medium.path))
                    if (partial != null) {
                        record.partialHash = partial
                        cachedByPath[medium.path] = record
                        pendingCacheUpdates.add(record)
                        flushCacheBatch()
                    }
                }
                if (partial != null) {
                    partialGroups.getOrPut(partial) { ArrayList() }.add(medium)
                }
                exactProcessed++
                if (exactProcessed % 10 == 0 || exactProcessed == exactCandidatesCount) {
                    onProgress(CleanerScanProgress(ScanStage.EXACT_DUPLICATES, exactProcessed, exactCandidatesCount))
                }
            }

            // Stage 3: Full hash only on partial collisions
            for (partialCollision in partialGroups.values) {
                if (partialCollision.size < 2) continue
                for (medium in partialCollision) {
                    if (isCancelled()) {
                        flushCacheBatch(force = true)
                        return null
                    }
                    val record = recordsByPath[medium.path]!!
                    if (record.fullHash == null) {
                        val full = ImageHashUtil.computeFullSha256(File(medium.path)) { isCancelled() }
                        if (full != null) {
                            record.fullHash = full
                            if (medium.isImage() && record.width == 0 && record.height == 0) {
                                val (w, h) = ImageHashUtil.readImageDimensions(File(medium.path))
                                record.width = w
                                record.height = h
                            }
                            cachedByPath[medium.path] = record
                            pendingCacheUpdates.add(record)
                            flushCacheBatch()
                        }
                    }
                }
            }
        }

        // Similar Photos: compute dHash for decodable static images
        val imageMedia = allMedia.filter { isEligibleForSimilarScan(it) }
        val totalImages = imageMedia.size
        onProgress(CleanerScanProgress(ScanStage.SIMILAR_PHOTOS, 0, totalImages))

        for (index in imageMedia.indices) {
            if (isCancelled()) {
                flushCacheBatch(force = true)
                return null
            }
            val medium = imageMedia[index]
            val record = recordsByPath[medium.path]!!
            if (record.dhash == null) {
                val decoded = ImageHashUtil.computeDHash(File(medium.path))
                if (decoded != null) {
                    record.dhash = decoded.dhash
                    record.width = decoded.width
                    record.height = decoded.height
                    cachedByPath[medium.path] = record
                    pendingCacheUpdates.add(record)
                    flushCacheBatch()
                }
            }
            if ((index + 1) % 8 == 0 || index + 1 == totalImages) {
                onProgress(CleanerScanProgress(ScanStage.SIMILAR_PHOTOS, index + 1, totalImages))
            }
        }

        flushCacheBatch(force = true)
        if (isCancelled()) return null

        onProgress(CleanerScanProgress(ScanStage.FINALIZING, 0, 1))

        // Prune stale cache entries for deleted files
        val activePaths = allMedia.mapTo(HashSet(allMedia.size)) { it.path }
        val stalePaths = cachedByPath.keys.filter { it !in activePaths }
        if (stalePaths.isNotEmpty()) {
            stalePaths.chunked(500).forEach { chunk ->
                try {
                    hashDao.deleteByPaths(chunk)
                } catch (_: Throwable) {
                }
            }
        }

        val candidates = allMedia.map { medium ->
            val rec = recordsByPath[medium.path]
            DuplicateClusteringEngine.HashedCandidate(
                medium = medium,
                fullHash = rec?.fullHash,
                dhash = rec?.dhash,
                width = rec?.width ?: 0,
                height = rec?.height ?: 0
            )
        }

        val exactGroups = DuplicateClusteringEngine.buildExactGroups(candidates)
        val similarGroups = DuplicateClusteringEngine.buildSimilarGroups(
            candidates = candidates,
            maxHammingDistance = similarityLevel.maxHammingDistance,
            exactGroups = exactGroups
        )
        val largeFiles = DuplicateClusteringEngine.buildLargeFiles(
            candidates = candidates,
            minBytes = largeFileThreshold.minBytes
        )

        val result = CleanerScanResult(
            totalMediaScanned = allMedia.size,
            exactGroups = exactGroups,
            similarGroups = similarGroups,
            largeFiles = largeFiles
        )
        val snapshot = ScanSnapshot(candidates = candidates, exactGroups = exactGroups)
        return result to snapshot
    }

    fun reclusterFromSnapshot(
        snapshot: ScanSnapshot,
        similarityLevel: SimilarityLevel,
        largeFileThreshold: LargeFileThreshold,
        removedPaths: Set<String> = emptySet()
    ): CleanerScanResult {
        val activeCandidates = if (removedPaths.isEmpty()) {
            snapshot.candidates
        } else {
            snapshot.candidates.filter { it.medium.path !in removedPaths }
        }
        val exactGroups = DuplicateClusteringEngine.buildExactGroups(activeCandidates)
        val similarGroups = DuplicateClusteringEngine.buildSimilarGroups(
            candidates = activeCandidates,
            maxHammingDistance = similarityLevel.maxHammingDistance,
            exactGroups = exactGroups
        )
        val largeFiles = DuplicateClusteringEngine.buildLargeFiles(
            candidates = activeCandidates,
            minBytes = largeFileThreshold.minBytes
        )
        return CleanerScanResult(
            totalMediaScanned = activeCandidates.size,
            exactGroups = exactGroups,
            similarGroups = similarGroups,
            largeFiles = largeFiles
        )
    }

    private fun loadAllValidMedia(): ArrayList<Medium> {
        val foldersToScan = mediaFetcher.getFoldersToScan().filter {
            it != RECYCLE_BIN && it != FAVORITES && !context.config.isFolderProtected(it)
        }
        val favoritePaths = context.getFavoritePaths()
        val lastModifieds = mediaFetcher.getLastModifieds()
        val dateTakens = mediaFetcher.getDateTakens()

        val seenPaths = HashSet<String>()
        val result = ArrayList<Medium>()

        for (folder in foldersToScan) {
            if (isCancelled()) return result
            val files = mediaFetcher.getFilesFrom(
                curPath = folder,
                isPickImage = false,
                isPickVideo = false,
                getProperDateTaken = true,
                getProperLastModified = true,
                getProperFileSize = true,
                favoritePaths = favoritePaths,
                getVideoDurations = true,
                lastModifieds = lastModifieds,
                dateTakens = HashMap(dateTakens),
                android11Files = null
            )
            for (medium in files) {
                if (!medium.getIsInRecycleBin() && seenPaths.add(medium.path)) {
                    val file = File(medium.path)
                    if (file.exists() && file.isFile) {
                        if (medium.size <= 0L) {
                            medium.size = file.length()
                        }
                        if (medium.modified <= 0L) {
                            medium.modified = file.lastModified()
                        }
                        result.add(medium)
                    }
                }
            }
        }
        return result
    }

    private fun isEligibleForSimilarScan(medium: Medium): Boolean {
        return medium.isImage() && !medium.isSVG() && !medium.isRaw() && !medium.isGIF()
    }

    companion object {
        private const val CACHE_FLUSH_BATCH_SIZE = 40
    }
}
