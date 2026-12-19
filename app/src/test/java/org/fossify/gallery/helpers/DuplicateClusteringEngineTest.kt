package org.fossify.gallery.helpers

import org.fossify.gallery.models.Medium
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DuplicateClusteringEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun fakeMedium(
        path: String,
        size: Long = 1024L,
        taken: Long = 1000L,
        modified: Long = 1000L,
        isFavorite: Boolean = false
    ) = Medium(
        id = null,
        name = path.substringAfterLast('/'),
        path = path,
        parentPath = path.substringBeforeLast('/'),
        modified = modified,
        taken = taken,
        size = size,
        type = TYPE_IMAGES,
        videoDuration = 0,
        isFavorite = isFavorite,
        deletedTS = 0L,
        mediaStoreId = 0L
    )

    @Test
    fun partialAndFullSha256DistinguishSameSizeDifferentMiddle() {
        val size = 64 * 1024 // 64 KB (> 32 KB so middle bytes aren't in partial hash)
        val bytesA = ByteArray(size) { (it % 251).toByte() }
        val bytesB = bytesA.copyOf()
        bytesB[size / 2] = (bytesB[size / 2].toInt() xor 0xFF).toByte()

        val fileA: File = tempFolder.newFile("a.jpg").apply { writeBytes(bytesA) }
        val fileB: File = tempFolder.newFile("b.jpg").apply { writeBytes(bytesB) }
        val fileACopy: File = tempFolder.newFile("a_copy.jpg").apply { writeBytes(bytesA) }

        // Partial hash matches for all three (same head/tail/length)
        assertEquals(ImageHashUtil.computePartialSha256(fileA), ImageHashUtil.computePartialSha256(fileB))
        assertEquals(ImageHashUtil.computePartialSha256(fileA), ImageHashUtil.computePartialSha256(fileACopy))

        // Full hash distinguishes A vs B, matches A vs A_copy
        val fullA = ImageHashUtil.computeFullSha256(fileA)
        val fullB = ImageHashUtil.computeFullSha256(fileB)
        val fullACopy = ImageHashUtil.computeFullSha256(fileACopy)
        assertNotNull(fullA)
        assertEquals(fullA, fullACopy)
        assertNotEquals(fullA, fullB)
    }

    @Test
    fun dHashAndHammingDistanceWorkCorrectly() {
        // Horizontal gradient decreasing left-to-right => all 64 bits should be 1 (-1L)
        val gradient = IntArray(9 * 8) { idx -> 200 - (idx % 9) * 20 }
        val h1 = ImageHashUtil.computeDHashFromGray9x8(gradient)
        assertEquals(-1L, h1)

        // Flip one pair comparison => Hamming distance 1
        val slightlyModified = gradient.copyOf()
        slightlyModified[0] = 0
        val h2 = ImageHashUtil.computeDHashFromGray9x8(slightlyModified)
        assertEquals(1, ImageHashUtil.hammingDistance(h1, h2))

        // Inverted gradient => all 64 bits should be 0, distance 64
        val inverted = IntArray(9 * 8) { idx -> (idx % 9) * 20 }
        val h3 = ImageHashUtil.computeDHashFromGray9x8(inverted)
        assertEquals(0L, h3)
        assertEquals(64, ImageHashUtil.hammingDistance(h1, h3))
    }

    @Test
    fun rankAndMarkBestFollowsPriorityOrder() {
        val lowRes = DuplicateClusteringEngine.HashedCandidate(
            medium = fakeMedium("/img/low.jpg", size = 500_000, taken = 100),
            width = 1000, height = 1000
        )
        val highResNewer = DuplicateClusteringEngine.HashedCandidate(
            medium = fakeMedium("/img/high_new.jpg", size = 2_000_000, taken = 500),
            width = 4000, height = 3000
        )
        val highResOlder = DuplicateClusteringEngine.HashedCandidate(
            medium = fakeMedium("/img/high_old.jpg", size = 2_000_000, taken = 200),
            width = 4000, height = 3000
        )
        val favLowRes = DuplicateClusteringEngine.HashedCandidate(
            medium = fakeMedium("/img/fav.jpg", size = 300_000, taken = 900, isFavorite = true),
            width = 800, height = 600
        )

        // Favorite wins over everything
        val rankedWithFav = DuplicateClusteringEngine.rankAndMarkBest(listOf(lowRes, highResNewer, highResOlder, favLowRes))
        assertEquals("/img/fav.jpg", rankedWithFav.first().medium.path)
        assertTrue(rankedWithFav.first().isRecommendedKeep)
        assertTrue(rankedWithFav.drop(1).none { it.isRecommendedKeep })

        // Without favorite: highResOlder beats highResNewer (same res & size, earlier taken timestamp)
        val rankedNoFav = DuplicateClusteringEngine.rankAndMarkBest(listOf(lowRes, highResNewer, highResOlder))
        assertEquals("/img/high_old.jpg", rankedNoFav.first().medium.path)
        assertEquals("/img/high_new.jpg", rankedNoFav[1].medium.path)
        assertEquals("/img/low.jpg", rankedNoFav[2].medium.path)
    }

    @Test
    fun similarGroupingUsesBkTreeUnionFindAndExcludesPureExactGroups() {
        val exactHash = "deadbeef"
        val baseDhash = 0x0F0F_0F0F_0F0F_0F0FL

        val exactA = DuplicateClusteringEngine.HashedCandidate(
            medium = fakeMedium("/img/exactA.jpg", size = 3_000_000),
            fullHash = exactHash, dhash = baseDhash, width = 1200, height = 900
        )
        val exactB = DuplicateClusteringEngine.HashedCandidate(
            medium = fakeMedium("/img/exactB.jpg", size = 3_000_000),
            fullHash = exactHash, dhash = baseDhash, width = 1200, height = 900
        )

        // Transitive burst chain: burst1 (0 bits diff) -> burst2 (4 bits diff) -> burst3 (4 bits diff from burst2, 8 from burst1)
        val burstBase = 0x1111_2222_3333_4444L
        val burst1 = DuplicateClusteringEngine.HashedCandidate(
            medium = fakeMedium("/img/b1.jpg", size = 2_000_000),
            dhash = burstBase, width = 1600, height = 1200
        )
        val burst2 = DuplicateClusteringEngine.HashedCandidate(
            medium = fakeMedium("/img/b2.jpg", size = 1_800_000),
            dhash = burstBase xor 0x0FL, width = 1600, height = 1200 // 4 bits diff
        )
        val burst3 = DuplicateClusteringEngine.HashedCandidate(
            medium = fakeMedium("/img/b3.jpg", size = 1_500_000),
            dhash = burstBase xor 0xFFL, width = 1600, height = 1200 // 4 bits from b2, 8 from b1
        )
        // Same hash as burst1 but incompatible portrait aspect ratio -> should NOT merge
        val differentAspect = DuplicateClusteringEngine.HashedCandidate(
            medium = fakeMedium("/img/portrait.jpg", size = 1_500_000),
            dhash = burstBase, width = 900, height = 1600
        )

        val candidates = listOf(exactA, exactB, burst1, burst2, burst3, differentAspect)
        val exactGroups = DuplicateClusteringEngine.buildExactGroups(candidates)
        assertEquals(1, exactGroups.size)
        assertEquals(2, exactGroups.first().items.size)

        // With maxHammingDistance = 5, burst1-burst2-burst3 chain should merge via Union-Find,
        // exactA+exactB pure exact group should be excluded from Similar, and portrait shouldn't join
        val similarGroups = DuplicateClusteringEngine.buildSimilarGroups(
            candidates = candidates,
            maxHammingDistance = 5,
            exactGroups = exactGroups
        )
        assertEquals(1, similarGroups.size)
        val paths = similarGroups.first().items.map { it.medium.path }.toSet()
        assertEquals(setOf("/img/b1.jpg", "/img/b2.jpg", "/img/b3.jpg"), paths)
    }

    @Test
    fun largeFilesFiltersAndSortsDescending() {
        val candidates = listOf(
            DuplicateClusteringEngine.HashedCandidate(fakeMedium("/v/small.mp4", size = 5_000_000)),
            DuplicateClusteringEngine.HashedCandidate(fakeMedium("/v/mid.mp4", size = 25_000_000)),
            DuplicateClusteringEngine.HashedCandidate(fakeMedium("/v/huge.mp4", size = 120_000_000))
        )
        val large = DuplicateClusteringEngine.buildLargeFiles(candidates, minBytes = 10_000_000)
        assertEquals(listOf("/v/huge.mp4", "/v/mid.mp4"), large.map { it.medium.path })
    }
}
