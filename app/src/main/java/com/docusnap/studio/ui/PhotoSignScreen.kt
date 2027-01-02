package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.docusnap.studio.core.CompressFormatOpt
import com.docusnap.studio.core.CompressedImageResult
import com.docusnap.studio.core.KbResizerEngine
import com.docusnap.studio.core.loadBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

private enum class SignJoinLayout(val label: String, val photoWeight: Float, val isSideBySide: Boolean = false) {
    STANDARD("3:1", 0.75f),
    LARGE_SIGN("2:1", 0.66f),
    TALL_PHOTO("4:1", 0.80f),
    SIDE("Side", 0.50f, isSideBySide = true)
}

private val signJoinKbPresets = listOf(20, 30, 50, 100)

/**
 * Turns greyish/yellowish phone photos of a signature into pure crisp white paper
 * with bold, dark ink strokes (never faded or washed out).
 */
private fun cleanSignatureBitmap(src: Bitmap, inkBoost: Int): Bitmap {
    val w = src.width
    val h = src.height
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)

    // Estimate background brightness from the brighter ~75th-percentile sample
    val step = max(1, pixels.size / 1500)
    val lums = IntArray((pixels.size + step - 1) / step)
    var count = 0
    var i = 0
    while (i < pixels.size && count < lums.size) {
        val c = pixels[i]
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        lums[count++] = (r * 299 + g * 587 + b * 114) / 1000
        i += step
    }
    lums.sort(0, count)
    val paperLum = if (count > 0) lums[(count * 78) / 100].coerceIn(135, 255) else 225
    val whiteCut = (paperLum * 0.86f).roundToInt().coerceIn(115, 232)
    val gamma = when (inkBoost) {
        2 -> 2.15f // Extra dark ink
        1 -> 1.55f // Bold ink
        else -> 1.15f // Natural crisp
    }

    for (idx in pixels.indices) {
        val c = pixels[idx]
        val a = (c ushr 24) and 0xFF
        if (a < 128) {
            pixels[idx] = AndroidColor.WHITE
            continue
        }
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        val lum = (r * 299 + g * 587 + b * 114) / 1000
        if (lum >= whiteCut) {
            pixels[idx] = AndroidColor.WHITE
        } else {
            // Normalize ink relative to paper whiteness and darken smoothly
            val norm = (lum.toFloat() / whiteCut.toFloat()).coerceIn(0f, 1f)
            val darkened = norm.pow(gamma)
            // Preserve blue ink tint subtly when pixels are strongly bluish
            val isBlueInk = b > r + 26 && b > g + 10
            val outR: Int
            val outG: Int
            val outB: Int
            if (isBlueInk) {
                val base = (darkened * 255f).roundToInt().coerceIn(0, 255)
                outR = (base * 0.30f).roundToInt()
                outG = (base * 0.42f).roundToInt()
                outB = min(255, (base * 0.92f + 35f).roundToInt())
            } else {
                val v = (darkened * 230f).roundToInt().coerceIn(0, 255)
                outR = v; outG = v; outB = v
            }
            pixels[idx] = AndroidColor.rgb(outR, outG, outB)
        }
    }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}

/**
 * Draw [src] covering [dst] with smart upper-center bias (so faces & hair stay inside the frame).
 */
private fun drawCoverTopBiased(canvas: AndroidCanvas, src: Bitmap, dst: RectF, paint: Paint) {
    val srcRatio = src.width.toFloat() / src.height.toFloat().coerceAtLeast(1f)
    val dstRatio = dst.width() / dst.height().coerceAtLeast(1f)
    val srcRect = if (srcRatio > dstRatio) {
        val cropW = (src.height * dstRatio).roundToInt().coerceIn(1, src.width)
        val left = (src.width - cropW) / 2
        Rect(left, 0, left + cropW, src.height)
    } else {
        val cropH = (src.width / dstRatio).roundToInt().coerceIn(1, src.height)
        val top = ((src.height - cropH) * 0.25f).roundToInt().coerceIn(0, src.height - cropH)
        Rect(0, top, src.width, top + cropH)
    }
    canvas.drawBitmap(src, srcRect, dst, paint)
}

/**
 * Draw [src] fully inside [dst] with white padding (FIT_CENTER) so signature strokes never clip.
 */
private fun drawFitCenter(canvas: AndroidCanvas, src: Bitmap, dst: RectF, paint: Paint, padFrac: Float = 0.08f) {
    val px = dst.width() * padFrac
    val py = dst.height() * padFrac
    val innerW = (dst.width() - px * 2f).coerceAtLeast(10f)
    val innerH = (dst.height() - py * 2f).coerceAtLeast(10f)
    val scale = min(innerW / src.width.toFloat(), innerH / src.height.toFloat())
    val dw = src.width * scale
    val dh = src.height * scale
    val left = dst.centerX() - dw / 2f
    val top = dst.centerY() - dh / 2f
    canvas.drawBitmap(src, null, RectF(left, top, left + dw, top + dh), paint)
}

private fun composePhotoSignBitmap(
    photo: Bitmap?,
    sign: Bitmap?,
    layout: SignJoinLayout,
    cleanSign: Boolean,
    inkBoost: Int,
    borderOn: Boolean
): Bitmap {
    val outW = if (layout.isSideBySide) 1400 else 1050
    val outH = if (layout.isSideBySide) 680 else 1380
    val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bmp)
    canvas.drawColor(AndroidColor.WHITE)

    val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val strokeW = if (borderOn) 6f else 0f
    val pad = if (borderOn) strokeW / 2f else 0f

    val photoDst: RectF
    val signDst: RectF
    if (layout.isSideBySide) {
        val splitX = outW * layout.photoWeight
        photoDst = RectF(pad, pad, splitX - strokeW / 2f, outH - pad)
        signDst = RectF(splitX + strokeW / 2f, pad, outW - pad, outH - pad)
    } else {
        val splitY = outH * layout.photoWeight
        photoDst = RectF(pad, pad, outW - pad, splitY - strokeW / 2f)
        signDst = RectF(pad, splitY + strokeW / 2f, outW - pad, outH - pad)
    }

    val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.parseColor("#CBD5E1")
        textSize = 42f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    if (photo != null) {
        canvas.save()
        canvas.clipRect(photoDst)
        drawCoverTopBiased(canvas, photo, photoDst, imgPaint)
        canvas.restore()
    } else {
        canvas.drawRect(photoDst, Paint().apply { color = AndroidColor.parseColor("#F1F5F9") })
        canvas.drawText("Add Photo", photoDst.centerX(), photoDst.centerY() + 14f, hintPaint)
    }

    if (sign != null) {
        val processed = if (cleanSign) cleanSignatureBitmap(sign, inkBoost) else sign
        canvas.save()
        canvas.clipRect(signDst)
        canvas.drawColor(AndroidColor.WHITE)
        drawFitCenter(canvas, processed, signDst, imgPaint, padFrac = 0.08f)
        canvas.restore()
        if (processed !== sign) processed.recycle()
    } else {
        canvas.drawRect(signDst, Paint().apply { color = AndroidColor.parseColor("#F8FAFC") })
        canvas.drawText("Add Signature", signDst.centerX(), signDst.centerY() + 14f, hintPaint)
    }

    if (borderOn) {
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = AndroidColor.parseColor("#111827")
            strokeWidth = strokeW
        }
        canvas.drawRect(pad, pad, outW - pad, outH - pad, borderPaint)
        if (layout.isSideBySide) {
            val splitX = outW * layout.photoWeight
            canvas.drawLine(splitX, 0f, splitX, outH.toFloat(), borderPaint)
        } else {
            val splitY = outH * layout.photoWeight
            canvas.drawLine(0f, splitY, outW.toFloat(), splitY, borderPaint)
        }
    }

    return bmp
}

@Composable
fun PhotoSignScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var photoBmp by remember { mutableStateOf<Bitmap?>(null) }
    var signBmp by remember { mutableStateOf<Bitmap?>(null) }
    var sourcePhotoName by remember { mutableStateOf("") }
    var layout by remember { mutableStateOf(SignJoinLayout.STANDARD) }
    var cleanSign by remember { mutableStateOf(true) }
    var inkBoost by remember { mutableIntStateOf(1) } // 0 = Natural, 1 = Bold, 2 = Extra
    var borderOn by remember { mutableStateOf(true) }
    var targetKb by remember { mutableIntStateOf(50) }
    var showKbDialog by remember { mutableStateOf(false) }

    var composedRaw by remember { mutableStateOf<Bitmap?>(null) }
    var compressed by remember { mutableStateOf<CompressedImageResult?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    val photoPicker = rememberLauncherForActivityResult(PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val name = PdfToolHelper.queryName(ctx, uri, "Photo.jpg")
                    val bmp = loadBitmap(ctx, uri, 2200)
                    withContext(Dispatchers.Main) {
                        photoBmp = bmp
                        sourcePhotoName = name
                        zoom = 1f; pan = Offset.Zero
                    }
                } catch (_: OutOfMemoryError) {
                    System.gc()
                    withContext(Dispatchers.Main) {
                        EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        EprintNotifier.notifyError(EprintLang.t("Cannot open photo", "फ़ोटो खुल नहीं सकी"))
                    }
                }
            }
        }
    }

    val signPicker = rememberLauncherForActivityResult(PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val bmp = loadBitmap(ctx, uri, 1800)
                    withContext(Dispatchers.Main) {
                        signBmp = bmp
                        zoom = 1f; pan = Offset.Zero
                    }
                } catch (_: OutOfMemoryError) {
                    System.gc()
                    withContext(Dispatchers.Main) {
                        EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        EprintNotifier.notifyError(EprintLang.t("Cannot open sign", "हस्ताक्षर खुल नहीं सके"))
                    }
                }
            }
        }
    }

    // Re-compose & HD-compress whenever any input changes
    LaunchedEffect(photoBmp, signBmp, layout, cleanSign, inkBoost, borderOn, targetKb) {
        if (photoBmp == null && signBmp == null) {
            composedRaw = null
            compressed = null
            return@LaunchedEffect
        }
        delay(55L)
        isBusy = true
        val pair = withContext(Dispatchers.Default) {
            val raw = composePhotoSignBitmap(photoBmp, signBmp, layout, cleanSign, inkBoost, borderOn)
            val comp = KbResizerEngine.compressToTargetKb(
                src = raw,
                targetKb = targetKb,
                prioritizeSharpQuality = true,
                format = CompressFormatOpt.JPG,
                dpi = 300
            )
            raw to comp
        }
        composedRaw = pair.first
        compressed = pair.second
        isBusy = false
    }

    fun saveOutput() {
        val res = compressed ?: return
        isBusy = true
        val outName = PdfToolHelper.buildCleanOutputName(sourcePhotoName, "Sign", res.format.ext, fallbackBase = "Photo")
        scope.launch(Dispatchers.IO) {
            try {
                val uri = KbResizerEngine.saveCompressedImage(ctx, res, outputName = outName)
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyImageSaved(savedUri = uri, mime = res.format.mime)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Save failed", "सेव नहीं हुआ"))
                }
            }
        }
    }

    BackHandler(onBack = onBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                onClick = onBack,
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF142631),
                border = BorderStroke(1.dp, Color(0xFF254454))
            ) {
                Box(Modifier.padding(8.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(EprintLang.t("Photo + Sign Joiner", "फ़ोटो + साइन जॉइनर"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                val res = compressed
                if (res != null) {
                    Text(
                        "${res.width}×${res.height} px • Q${res.qualityUsed}% • 300 DPI",
                        color = Color(0xFF2DD4BF),
                        fontSize = 10.sp
                    )
                }
            }
            if (photoBmp != null || signBmp != null) {
                Button(
                    onClick = { saveOutput() },
                    enabled = !isBusy && compressed != null && photoBmp != null && signBmp != null,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 7.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save HD", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }

        // Preview Canvas (always-on 2-finger pinch-zoom + pan)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val previewBmp = compressed?.previewBitmap ?: composedRaw
            if (photoBmp == null && signBmp == null || previewBmp == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(26.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .background(Brush.linearGradient(listOf(Color(0xFF10B981), Color(0xFF0F766E))), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.ViewAgenda, null, tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    Text(EprintLang.t("Sarkari Photo + Sign Strip", "सरकारी फ़ोटो + साइन स्ट्रिप"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        EprintLang.t(
                            "Join passport photo & clean dark-ink signature into one crisp JPG under exact KB (20 / 30 / 50 / 100 KB).",
                            "पासपोर्ट फ़ोटो और साफ़ डार्क-इंक हस्ताक्षर को सटीक KB (20 / 30 / 50 / 100 KB) में एक ही JPG में जोड़ें।"
                        ),
                        color = Color(0xFF94A3B8),
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { photoPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 13.dp)
                        ) {
                            Icon(Icons.Default.Person, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(EprintLang.t("Add Photo", "फ़ोटो जोड़ें"), fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                        }
                        OutlinedButton(
                            onClick = { signPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF2DD4BF)),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 13.dp)
                        ) {
                            Icon(Icons.Default.Draw, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(EprintLang.t("Add Sign", "साइन जोड़ें"), fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                        }
                    }
                }
            } else {
                val img = remember(previewBmp) { previewBmp.asImageBitmap() }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .pointerInput(previewBmp) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                val vw = size.width.toFloat()
                                val vh = size.height.toFloat()
                                if (vw <= 0f || vh <= 0f) return@awaitEachGesture
                                var didPinch = false
                                do {
                                    val ev = awaitPointerEvent()
                                    val pressed = ev.changes.filter { it.pressed }
                                    if (pressed.size >= 2) {
                                        didPinch = true
                                        val z = ev.calculateZoom()
                                        val p = ev.calculatePan()
                                        val oldZ = zoom
                                        val newZ = (zoom * z).coerceIn(1f, 6f)
                                        val cent = ev.calculateCentroid(useCurrent = true)
                                        val adj = (cent - Offset(vw / 2f, vh / 2f) - pan) * (1f - newZ / oldZ)
                                        zoom = newZ
                                        if (newZ <= 1.01f) {
                                            zoom = 1f; pan = Offset.Zero
                                        } else {
                                            val maxX = vw * (newZ - 1f) * 0.65f + 60f
                                            val maxY = vh * (newZ - 1f) * 0.65f + 60f
                                            pan = Offset(
                                                (pan.x + p.x + adj.x).coerceIn(-maxX, maxX),
                                                (pan.y + p.y + adj.y).coerceIn(-maxY, maxY)
                                            )
                                        }
                                        ev.changes.forEach { it.consume() }
                                    } else if (pressed.size == 1 && !didPinch && zoom > 1.02f) {
                                        val ch = pressed.first()
                                        val d = ch.position - ch.previousPosition
                                        val maxX = vw * (zoom - 1f) * 0.65f + 60f
                                        val maxY = vh * (zoom - 1f) * 0.65f + 60f
                                        pan = Offset(
                                            (pan.x + d.x).coerceIn(-maxX, maxX),
                                            (pan.y + d.y).coerceIn(-maxY, maxY)
                                        )
                                        ch.consume()
                                    }
                                } while (ev.changes.any { it.pressed })
                            }
                        }
                ) {
                    val fit = min(size.width / previewBmp.width.toFloat(), size.height / previewBmp.height.toFloat()) * 0.88f * zoom
                    val dw = previewBmp.width * fit
                    val dh = previewBmp.height * fit
                    withTransform({
                        translate(size.width / 2f + pan.x, size.height / 2f + pan.y)
                    }) {
                        drawImage(
                            image = img,
                            dstOffset = androidx.compose.ui.unit.IntOffset((-dw / 2f).roundToInt(), (-dh / 2f).roundToInt()),
                            dstSize = androidx.compose.ui.unit.IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1))
                        )
                    }
                }

                // Reset Zoom Pill
                if (zoom > 1.05f) {
                    Surface(
                        onClick = { zoom = 1f; pan = Offset.Zero },
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xCC0A141A),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
                    ) {
                        Text(
                            String.format("%.1f× Reset", zoom),
                            color = Color(0xFF2DD4BF),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }

                // Live Size Pill
                compressed?.let { res ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xD80A141A),
                        border = BorderStroke(1.dp, Color(0xFF10B981)),
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)
                    ) {
                        Text(
                            "Output: ${KbResizerEngine.formatSize(res.sizeBytes)}  •  Target ≤ ${targetKb}KB",
                            color = Color(0xFF6EE7B7),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            if (isBusy) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xE60A141A),
                    border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF2DD4BF))
                        Text("Joining & optimizing...", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Bottom Control Panel
        Surface(
            color = Color(0xFF0F202A),
            border = BorderStroke(1.dp, Color(0xFF1E3947))
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Row 1: Replace Photo & Sign buttons
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        onClick = { photoPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (photoBmp != null) Color(0xFF0F766E) else Color(0xFF1A3A4A),
                        border = BorderStroke(1.dp, if (photoBmp != null) Color(0xFF2DD4BF) else Color(0xFF284656)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Person, null, tint = Color.White, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (photoBmp != null) "Change Photo" else "Add Photo", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Surface(
                        onClick = { signPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (signBmp != null) Color(0xFF0F766E) else Color(0xFF1A3A4A),
                        border = BorderStroke(1.dp, if (signBmp != null) Color(0xFF2DD4BF) else Color(0xFF284656)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Draw, null, tint = Color.White, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (signBmp != null) "Change Sign" else "Add Sign", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Row 2: Layout Ratio + Clean Sign + Ink Boost + Border
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SignJoinLayout.entries.forEach { l ->
                        val sel = layout == l
                        Surface(
                            onClick = { layout = l },
                            shape = RoundedCornerShape(8.dp),
                            color = if (sel) Color(0xFF0284C7) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (sel) Color(0xFF7DD3FC) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text(l.label, color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Surface(
                        onClick = { borderOn = !borderOn },
                        shape = RoundedCornerShape(8.dp),
                        color = if (borderOn) Color(0xFF0F766E) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (borderOn) Color(0xFF2DD4BF) else Color(0xFF284656))
                    ) {
                        Text("Border", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp))
                    }
                }

                // Row 3: Auto Clean Signature + Ink Darkness
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = { cleanSign = !cleanSign },
                        shape = RoundedCornerShape(8.dp),
                        color = if (cleanSign) Color(0xFF0F766E) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (cleanSign) Color(0xFF2DD4BF) else Color(0xFF284656))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(Icons.Default.AutoFixHigh, null, tint = Color.White, modifier = Modifier.size(13.dp))
                            Text("Clean Sign", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (cleanSign) {
                        listOf("Natural" to 0, "Bold" to 1, "Dark+" to 2).forEach { (lbl, lvl) ->
                            val sel = inkBoost == lvl
                            Surface(
                                onClick = { inkBoost = lvl },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Color(0xFFF59E0B) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (sel) Color(0xFFFDE68A) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                    Text(lbl, color = if (sel) Color(0xFF1C1917) else Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                // Row 4: Target KB presets + Custom
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    signJoinKbPresets.forEach { kb ->
                        val sel = targetKb == kb
                        Surface(
                            onClick = { targetKb = kb },
                            shape = RoundedCornerShape(8.dp),
                            color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                            border = BorderStroke(if (sel) 1.5.dp else 1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text("${kb}KB", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                            }
                        }
                    }
                    val isCustom = targetKb !in signJoinKbPresets
                    Surface(
                        onClick = { showKbDialog = true },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isCustom) Color(0xFF2DD4BF) else Color(0xFF152A35),
                        border = BorderStroke(if (isCustom) 1.5.dp else 1.dp, if (isCustom) Color(0xFF99F6E4) else Color(0xFF284656)),
                        modifier = Modifier.weight(1.1f)
                    ) {
                        Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                            Text(
                                if (isCustom) "${targetKb}KB ✎" else "Custom",
                                color = if (isCustom) Color(0xFF042F2E) else Color(0xFFCBD5E1),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }

    if (showKbDialog) {
        var kbTxt by remember { mutableStateOf(targetKb.toString()) }
        Dialog(onDismissRequest = { showKbDialog = false }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF13242E),
                border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Target File Size (KB)", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    OutlinedTextField(
                        value = kbTxt,
                        onValueChange = { kbTxt = it.filter { ch -> ch.isDigit() }.take(4) },
                        label = { Text("Enter KB (5 – 2000)", color = Color(0xFF2DD4BF)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF2DD4BF),
                            unfocusedBorderColor = Color(0xFF64748B),
                            focusedContainerColor = Color(0xFF0A141A),
                            unfocusedContainerColor = Color(0xFF0A141A)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showKbDialog = false }, modifier = Modifier.weight(1f)) {
                            Text("Cancel", color = Color(0xFFCBD5E1))
                        }
                        Button(
                            onClick = {
                                val parsed = kbTxt.toIntOrNull()?.coerceIn(5, 2000)
                                if (parsed != null) targetKb = parsed
                                showKbDialog = false
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Set", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
