package com.docusnap.studio.core

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class CompressFormatOpt(val label: String, val ext: String, val mime: String) {
    JPG("JPG", "jpg", "image/jpeg"),
    WEBP("WebP", "webp", "image/webp")
}

data class CompressedImageResult(
    val bytes: ByteArray,
    val previewBitmap: Bitmap,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val qualityUsed: Int,
    val format: CompressFormatOpt,
    val dpi: Int
)

object KbResizerEngine {

    val kbPresets = listOf(20, 50, 100, 200)
    val dpiOptions = listOf(72, 150, 200, 300, 600)

    /** Read actual file size in bytes of a picked image URI. */
    fun queryUriSizeBytes(ctx: Context, uri: Uri): Long {
        return try {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    /** Format bytes cleanly for badges (`7.12 MB`, `48.6 KB`, etc.). */
    fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format("%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /**
     * Multi-step progressive bilinear downscaler (far sharper on faces, hair & small text
     * than a single huge scale jump like 4000px -> 700px).
     */
    fun scaleSharpProgressive(src: Bitmap, targetW: Int, targetH: Int): Bitmap {
        val tw = targetW.coerceAtLeast(16)
        val th = targetH.coerceAtLeast(16)
        if (src.width == tw && src.height == th) return src

        var cur = src
        var ownsCur = false
        while (cur.width > tw * 1.45f || cur.height > th * 1.45f) {
            val nw = max(tw, (cur.width * 0.78f).roundToInt())
            val nh = max(th, (cur.height * 0.78f).roundToInt())
            if (nw == cur.width && nh == cur.height) break
            val next = Bitmap.createScaledBitmap(cur, nw, nh, true)
            if (ownsCur) cur.recycle()
            cur = next
            ownsCur = true
        }
        val finalBmp = Bitmap.createScaledBitmap(cur, tw, th, true)
        if (ownsCur && cur != finalBmp) cur.recycle()
        return finalBmp
    }

    /**
     * Quality-First Exact KB Compression:
     * 1) Computes a smart starting resolution so JPEG quality stays HIGH (70-92%) with zero 8x8 blocks.
     * 2) Runs binary search on quality at each scale step to land right under [targetKb].
     * 3) Only gently reduces dimensions if the quality floor is reached.
     */
    fun compressToTargetKb(
        src: Bitmap,
        targetKb: Int,
        prioritizeSharpQuality: Boolean,
        format: CompressFormatOpt,
        dpi: Int,
        customWpx: Int? = null,
        customHpx: Int? = null
    ): CompressedImageResult {
        val safeTargetKb = targetKb.coerceIn(5, 8000)
        val targetBytes = safeTargetKb * 1024L

        // Optional exact W x H resize first (no unwanted cropping)
        val workingBase = if (customWpx != null && customHpx != null && customWpx >= 16 && customHpx >= 16) {
            scaleSharpProgressive(src, customWpx, customHpx)
        } else {
            src
        }

        val ownsWorkingBase = workingBase !== src
        val qualityFloor = when {
            safeTargetKb <= 12 -> 32
            prioritizeSharpQuality -> 68
            else -> 48
        }
        val qualityCeil = 94

        // Smart initial long-edge cap based on target KB (avoids compressing 4000px photos into 50KB at Q12!)
        val hasCustomSize = customWpx != null && customHpx != null
        val startMaxSide = if (hasCustomSize || !prioritizeSharpQuality) {
            max(workingBase.width, workingBase.height)
        } else {
            val recommended = when {
                safeTargetKb <= 20 -> 560
                safeTargetKb <= 35 -> 680
                safeTargetKb <= 55 -> 820
                safeTargetKb <= 80 -> 960
                safeTargetKb <= 120 -> 1180
                safeTargetKb <= 200 -> 1480
                safeTargetKb <= 400 -> 1920
                else -> 2600
            }
            min(max(workingBase.width, workingBase.height), recommended)
        }

        fun encode(bmp: Bitmap, q: Int): ByteArray {
            val baos = ByteArrayOutputStream()
            val fmt = when (format) {
                CompressFormatOpt.JPG -> Bitmap.CompressFormat.JPEG
                CompressFormatOpt.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
            }
            bmp.compress(fmt, q.coerceIn(1, 100), baos)
            val raw = baos.toByteArray()
            return if (format == CompressFormatOpt.JPG) injectJpegDpi(raw, dpi) else raw
        }

        val ratio = startMaxSide.toFloat() / max(workingBase.width, workingBase.height).toFloat().coerceAtLeast(1f)
        var curW = (workingBase.width * ratio.coerceAtMost(1f)).roundToInt().coerceAtLeast(32)
        var curH = (workingBase.height * ratio.coerceAtMost(1f)).roundToInt().coerceAtLeast(32)

        var bestBytes: ByteArray? = null
        var bestQ = qualityFloor
        var bestW = curW
        var bestH = curH

        // Up to 10 progressive scale refinements until hitting <= targetBytes cleanly at HIGH quality
        for (attempt in 0 until 10) {
            val scaled = if (curW == workingBase.width && curH == workingBase.height) {
                workingBase
            } else {
                scaleSharpProgressive(workingBase, curW, curH)
            }

            // First check floor quality — if still too big, downscale gently instead of ruining quality!
            val floorBytes = encode(scaled, qualityFloor)
            if (floorBytes.size <= targetBytes) {
                // Fits cleanly! Binary search highest quality <= targetBytes (ideal: 92–99% of target!)
                var lo = qualityFloor
                var hi = qualityCeil
                var hitBytes = floorBytes
                var hitQ = qualityFloor
                repeat(7) {
                    if (lo > hi) return@repeat
                    val mid = (lo + hi) / 2
                    val cand = encode(scaled, mid)
                    if (cand.size <= targetBytes) {
                        hitBytes = cand
                        hitQ = mid
                        lo = mid + 1
                    } else {
                        hi = mid - 1
                    }
                }
                bestBytes = hitBytes
                bestQ = hitQ
                bestW = scaled.width
                bestH = scaled.height
                if (scaled !== workingBase) scaled.recycle()
                break
            } else {
                bestBytes = floorBytes
                bestQ = qualityFloor
                bestW = scaled.width
                bestH = scaled.height
                if (scaled !== workingBase) scaled.recycle()

                // Shrink by 14% each pass (or stop if tiny / custom size forced)
                if (max(curW, curH) <= 120) break
                val shrink = if (hasCustomSize) 0.90f else 0.86f
                val aspect = workingBase.width.toFloat() / workingBase.height.toFloat().coerceAtLeast(1f)
                val nextLong = (max(curW, curH) * shrink).roundToInt().coerceAtLeast(48)
                if (curW >= curH) {
                    curW = nextLong
                    curH = (curW / aspect).roundToInt().coerceAtLeast(16)
                } else {
                    curH = nextLong
                    curW = (curH * aspect).roundToInt().coerceAtLeast(16)
                }
            }
        }

        val finalBytes = bestBytes ?: encode(workingBase, 75)
        // Final safety pass if target KB is still slightly exceeded (any target size!)
        val finalOutBytes = if (finalBytes.size > targetBytes) {
            var lo = 12
            var hi = qualityFloor
            var cand = finalBytes
            var cq = bestQ
            val tiny = scaleSharpProgressive(workingBase, curW.coerceAtLeast(16), curH.coerceAtLeast(16))
            repeat(6) {
                if (lo > hi) return@repeat
                val mid = (lo + hi) / 2
                val enc = encode(tiny, mid)
                if (enc.size <= targetBytes) {
                    cand = enc; cq = mid; lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            if (cand.size <= targetBytes || cand.size < finalBytes.size) {
                bestW = tiny.width; bestH = tiny.height; bestQ = cq
            }
            if (tiny !== workingBase) tiny.recycle()
            if (cand.size < finalBytes.size) cand else finalBytes
        } else {
            finalBytes
        }

        if (ownsWorkingBase) workingBase.recycle()

        val preview = BitmapFactory.decodeByteArray(finalOutBytes, 0, finalOutBytes.size)
            ?: Bitmap.createScaledBitmap(src, max(16, bestW), max(16, bestH), true)

        return CompressedImageResult(
            bytes = finalOutBytes,
            previewBitmap = preview,
            width = preview.width,
            height = preview.height,
            sizeBytes = finalOutBytes.size.toLong(),
            qualityUsed = bestQ,
            format = format,
            dpi = dpi
        )
    }

    /** Inject real JFIF APP0 DPI density into JPG bytes for strict Sarkari form portals. */
    private fun injectJpegDpi(jpeg: ByteArray, dpi: Int): ByteArray {
        val safeDpi = dpi.coerceIn(72, 2400)
        val hi = ((safeDpi shr 8) and 0xFF).toByte()
        val lo = (safeDpi and 0xFF).toByte()
        if (jpeg.size >= 20 &&
            jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte() &&
            jpeg[2] == 0xFF.toByte() && jpeg[3] == 0xE0.toByte() &&
            jpeg[6] == 'J'.code.toByte() && jpeg[7] == 'F'.code.toByte() &&
            jpeg[8] == 'I'.code.toByte() && jpeg[9] == 'F'.code.toByte()
        ) {
            val out = jpeg.copyOf()
            out[13] = 1
            out[14] = hi; out[15] = lo
            out[16] = hi; out[17] = lo
            return out
        }
        if (jpeg.size >= 2 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) {
            val app0 = byteArrayOf(
                0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
                'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00,
                0x01, 0x01, 0x01, hi, lo, hi, lo, 0x00, 0x00
            )
            return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app0 + jpeg.copyOfRange(2, jpeg.size)
        }
        return jpeg
    }

    /** Save final compressed image permanently to Pictures/Eprint ONLY when user taps Save. */
    fun saveCompressedImage(ctx: Context, result: CompressedImageResult, prefix: String = "Compressed_Img"): String {
        val name = "${prefix}_${result.sizeBytes / 1024}KB_${System.currentTimeMillis()}.${result.format.ext}"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, result.format.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create file")
        try {
            resolver.openOutputStream(uri)?.use { it.write(result.bytes) } ?: error("Could not open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return "Saved ${formatSize(result.sizeBytes)} (${result.width}×${result.height} • Q${result.qualityUsed}%) to Pictures/Eprint"
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
