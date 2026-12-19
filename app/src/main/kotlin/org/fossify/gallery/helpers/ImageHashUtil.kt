package org.fossify.gallery.helpers

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

data class DecodedImageHash(
    val dhash: Long,
    val width: Int,
    val height: Int
)

object ImageHashUtil {
    private const val PARTIAL_CHUNK_BYTES = 16 * 1024 // 16 KB head + 16 KB tail
    private const val FULL_HASH_BUFFER_BYTES = 64 * 1024
    private const val DHASH_WIDTH = 9
    private const val DHASH_HEIGHT = 8
    private const val TARGET_DECODE_DIM = 128

    /**
     * Computes a fast partial SHA-256 hash using file length + first 16KB + last 16KB.
     * For files <= 32KB, hashes the entire file.
     */
    fun computePartialSha256(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        val length = file.length()
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            // Mix file size so collisions across lengths never happen
            for (shift in 56 downTo 0 step 8) {
                digest.update(((length ushr shift) and 0xFF).toByte())
            }

            if (length <= PARTIAL_CHUNK_BYTES * 2L) {
                FileInputStream(file).use { input ->
                    val buffer = ByteArray(PARTIAL_CHUNK_BYTES)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        digest.update(buffer, 0, read)
                    }
                }
            } else {
                RandomAccessFile(file, "r").use { raf ->
                    val head = ByteArray(PARTIAL_CHUNK_BYTES)
                    val headRead = readFullyUpTo(raf, head)
                    digest.update(head, 0, headRead)

                    raf.seek(length - PARTIAL_CHUNK_BYTES)
                    val tail = ByteArray(PARTIAL_CHUNK_BYTES)
                    val tailRead = readFullyUpTo(raf, tail)
                    digest.update(tail, 0, tailRead)
                }
            }
            digest.digest().toHexString()
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Computes full-file SHA-256 with cancellation support.
     */
    fun computeFullSha256(file: File, isCancelled: () -> Boolean = { false }): String? {
        if (!file.exists() || !file.isFile) return null
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(FULL_HASH_BUFFER_BYTES)
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    if (isCancelled()) return null
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().toHexString()
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Computes a 64-bit horizontal difference hash (dHash) and original dimensions for an image file.
     * Uses BitmapFactory subsampling for fast, low-memory decoding.
     */
    fun computeDHash(file: File): DecodedImageHash? {
        if (!file.exists() || !file.isFile) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val origWidth = bounds.outWidth
            val origHeight = bounds.outHeight
            if (origWidth <= 0 || origHeight <= 0) return null

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(origWidth, origHeight, TARGET_DECODE_DIM)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val sampled = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
            val scaled = try {
                Bitmap.createScaledBitmap(sampled, DHASH_WIDTH, DHASH_HEIGHT, true)
            } finally {
                sampled.recycle()
            }

            val gray = IntArray(DHASH_WIDTH * DHASH_HEIGHT)
            try {
                val pixels = IntArray(DHASH_WIDTH * DHASH_HEIGHT)
                scaled.getPixels(pixels, 0, DHASH_WIDTH, 0, 0, DHASH_WIDTH, DHASH_HEIGHT)
                for (i in pixels.indices) {
                    val p = pixels[i]
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    // Integer luminance approximation (Rec. 601)
                    gray[i] = (r * 77 + g * 150 + b * 29) shr 8
                }
            } finally {
                scaled.recycle()
            }

            val hash = computeDHashFromGray9x8(gray)
            DecodedImageHash(hash, origWidth, origHeight)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Reads original image dimensions without allocating pixel memory.
     */
    fun readImageDimensions(file: File): Pair<Int, Int> {
        if (!file.exists() || !file.isFile) return 0 to 0
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val w = max(0, bounds.outWidth)
            val h = max(0, bounds.outHeight)
            w to h
        } catch (_: Throwable) {
            0 to 0
        }
    }

    /**
     * Pure JVM function: computes 64-bit dHash from a 9x8 (72-element) grayscale array.
     */
    fun computeDHashFromGray9x8(gray: IntArray): Long {
        require(gray.size == DHASH_WIDTH * DHASH_HEIGHT) {
            "Expected ${DHASH_WIDTH * DHASH_HEIGHT} grayscale pixels, got ${gray.size}"
        }
        var hash = 0L
        var bitIndex = 0
        for (y in 0 until DHASH_HEIGHT) {
            val rowOffset = y * DHASH_WIDTH
            for (x in 0 until DHASH_WIDTH - 1) {
                if (gray[rowOffset + x] > gray[rowOffset + x + 1]) {
                    hash = hash or (1L shl bitIndex)
                }
                bitIndex++
            }
        }
        return hash
    }

    fun hammingDistance(hashA: Long, hashB: Long): Int {
        return java.lang.Long.bitCount(hashA xor hashB)
    }

    fun areAspectRatiosCompatible(w1: Int, h1: Int, w2: Int, h2: Int, maxRatioDiff: Double = 1.25): Boolean {
        if (w1 <= 0 || h1 <= 0 || w2 <= 0 || h2 <= 0) return true
        val r1 = w1.toDouble() / h1.toDouble()
        val r2 = w2.toDouble() / h2.toDouble()
        val diff = max(r1 / r2, r2 / r1)
        return diff <= maxRatioDiff
    }

    private fun calculateInSampleSize(width: Int, height: Int, targetDim: Int): Int {
        var inSampleSize = 1
        val minDim = min(width, height)
        while ((minDim / (inSampleSize * 2)) >= targetDim) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    private fun readFullyUpTo(raf: RandomAccessFile, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = raf.read(buffer, total, buffer.size - total)
            if (read == -1) break
            total += read
        }
        return total
    }

    private fun ByteArray.toHexString(): String {
        val hexChars = "0123456789abcdef"
        val sb = StringBuilder(size * 2)
        for (byte in this) {
            val v = byte.toInt() and 0xFF
            sb.append(hexChars[v ushr 4])
            sb.append(hexChars[v and 0x0F])
        }
        return sb.toString()
    }
}
