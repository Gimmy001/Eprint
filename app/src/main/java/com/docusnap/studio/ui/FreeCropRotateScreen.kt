package com.docusnap.studio.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicture
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.docusnap.studio.core.loadBitmap
import com.docusnap.studio.core.printPdf
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class CropAspectOpt(val label: String, val ratio: Float?) {
    CUSTOM("Custom", null),
    ORIGINAL("Original", -1f),
    SQ("1:1", 1f),
    FOUR_THREE("4:3", 4f / 3f),
    THREE_FOUR("3:4", 3f / 4f),
    A4("A4", 210f / 297f)
}

private enum class AdjustMode(val label: String, val minDeg: Int, val maxDeg: Int) {
    STRAIGHTEN("Straighten", -45, 45),
    VERTICAL("Vertical", -30, 30),
    HORIZONTAL("Horizontal", -30, 30)
}

private enum class CropDragHandle { NONE, TL, TR, BR, BL, T, B, L, R, MOVE }

/** Apply 90° step rotation and H/V mirror cleanly without any perspective distortion. */
private fun orientBitmap(src: Bitmap, stepRotDeg: Int, flipH: Boolean, flipV: Boolean): Bitmap {
    val norm = ((stepRotDeg % 360) + 360) % 360
    if (norm == 0 && !flipH && !flipV) return src
    val m = Matrix()
    m.postScale(if (flipH) -1f else 1f, if (flipV) -1f else 1f)
    if (norm != 0) m.postRotate(norm.toFloat())
    return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
}

/** Downscale quickly for smooth 60fps real-time slider preview without touching full-res source. */
private fun scaleForPreview(src: Bitmap, maxSide: Int = 1400): Bitmap {
    val curMax = maxOf(src.width, src.height)
    if (curMax <= maxSide) return src
    val r = maxSide.toFloat() / curMax.toFloat()
    return Bitmap.createScaledBitmap(
        src,
        (src.width * r).roundToInt().coerceAtLeast(16),
        (src.height * r).roundToInt().coerceAtLeast(16),
        true
    )
}

/**
 * True Gallery-style 3D perspective keystone (Vertical X-tilt, Horizontal Y-tilt) + Z-Straighten
 * computed via exact 3D rotation projection + Matrix.setPolyToPoly, followed by binary-search
 * minimum auto-zoom so ZERO white corners ever appear at any slider value!
 */
private fun transformPerspectiveHd(
    src: Bitmap,
    straightenDeg: Float,
    verticalDeg: Float,
    horizontalDeg: Float
): Bitmap {
    if (straightenDeg == 0f && verticalDeg == 0f && horizontalDeg == 0f) return src

    val w = src.width.toFloat()
    val h = src.height.toFloat()
    val hw = w * 0.5f
    val hh = h * 0.5f
    val focal = maxOf(w, h) * 2.4f

    val vRad = Math.toRadians(verticalDeg.toDouble())
    val hRad = Math.toRadians(horizontalDeg.toDouble())
    val rRad = Math.toRadians(straightenDeg.toDouble())
    val cosV = cos(vRad); val sinV = sin(vRad)
    val cosH = cos(hRad); val sinH = sin(hRad)
    val cosR = cos(rRad); val sinR = sin(rRad)

    fun projectCorner(x: Float, y: Float): Pair<Float, Float> {
        val xd = x.toDouble()
        val yd = y.toDouble()
        // X-axis tilt (Vertical keystone)
        val y1 = yd * cosV
        val z1 = yd * sinV
        // Y-axis tilt (Horizontal keystone)
        val x2 = xd * cosH + z1 * sinH
        val z2 = -xd * sinH + z1 * cosH
        val y2 = y1
        // Z-axis rotation (Straighten)
        val x3 = x2 * cosR - y2 * sinR
        val y3 = x2 * sinR + y2 * cosR
        val p = focal / (focal + z2.toFloat())
        return (x3.toFloat() * p) to (y3.toFloat() * p)
    }

    val c0 = projectCorner(-hw, -hh)
    val c1 = projectCorner(hw, -hh)
    val c2 = projectCorner(hw, hh)
    val c3 = projectCorner(-hw, hh)

    val srcPts = floatArrayOf(-hw, -hh, hw, -hh, hw, hh, -hw, hh)
    val dstPts = floatArrayOf(
        c0.first, c0.second,
        c1.first, c1.second,
        c2.first, c2.second,
        c3.first, c3.second
    )

    val persp = Matrix()
    if (!persp.setPolyToPoly(srcPts, 0, dstPts, 0, 4)) return src

    // Auto-zoom (minimum exact scale via binary search) so all 4 viewport corners stay inside source!
    val vp = floatArrayOf(-hw, -hh, hw, -hh, hw, hh, -hw, hh)
    val eps = 0.001f * maxOf(hw, hh)
    fun fits(scale: Float): Boolean {
        val test = Matrix(persp)
        test.postScale(scale, scale)
        val inv = Matrix()
        if (!test.invert(inv)) return false
        val mapped = vp.clone()
        inv.mapPoints(mapped)
        for (i in 0 until 4) {
            val mx = mapped[i * 2]
            val my = mapped[i * 2 + 1]
            if (abs(mx) > hw - eps || abs(my) > hh - eps) return false
        }
        return true
    }

    if (!fits(1f)) {
        var lo = 1f
        var hi = 4.5f
        repeat(18) {
            val mid = (lo + hi) * 0.5f
            if (fits(mid)) hi = mid else lo = mid
        }
        persp.postScale(hi, hi)
    }

    val finalM = Matrix()
    finalM.postTranslate(-hw, -hh)
    finalM.postConcat(persp)
    finalM.postTranslate(hw, hh)

    val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    val cv = AndroidCanvas(out)
    cv.drawColor(AndroidColor.BLACK)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    cv.drawBitmap(src, finalM, paint)
    return out
}

/** Upscale/render cropped bitmap cleanly onto exact 300 DPI A4 dimensions (2480×3508 px). */
private fun fitOntoA4Sheet(bmp: Bitmap, fillFullBleed: Boolean = true): Bitmap {
    val a4W = 2480
    val a4H = 3508
    val out = Bitmap.createBitmap(a4W, a4H, Bitmap.Config.ARGB_8888)
    val cv = AndroidCanvas(out)
    cv.drawColor(AndroidColor.WHITE)
    val pad = if (fillFullBleed) 0f else 88f // ~7.5mm clean white print margin when off
    val availW = a4W - pad * 2f
    val availH = a4H - pad * 2f
    val s = min(availW / bmp.width.toFloat(), availH / bmp.height.toFloat())
    val dw = bmp.width * s
    val dh = bmp.height * s
    val left = (a4W - dw) * 0.5f
    val top = (a4H - dh) * 0.5f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    cv.drawBitmap(bmp, null, android.graphics.RectF(left, top, left + dw, top + dh), paint)
    return out
}

private fun saveCroppedJpg(ctx: Context, bmp: Bitmap, prefix: String = "Cropped_Photo", outputName: String? = null): Uri {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, outputName ?: "${prefix}.jpg")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Eprint")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create image")
    try {
        resolver.openOutputStream(uri)?.use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 100, out)
        } ?: error("Could not open stream")
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}

private fun writeA4PdfLosslessToStream(ctx: Context, out: java.io.OutputStream, bmp: Bitmap) {
    PDFBoxResourceLoader.init(ctx.applicationContext)
    PDDocument().use { doc ->
        val pageW = 595.28f
        val pageH = 841.89f
        val page = PDPage(PDRectangle(pageW, pageH))
        doc.addPage(page)
        val pdImg = LosslessFactory.createFromImage(doc, bmp)
        val s = min(pageW / bmp.width.toFloat(), pageH / bmp.height.toFloat())
        val dw = bmp.width * s
        val dh = bmp.height * s
        val left = (pageW - dw) * 0.5f
        val bottom = (pageH - dh) * 0.5f
        PDPageContentStream(doc, page).use { cs ->
            cs.drawImage(pdImg, left, bottom, dw, dh)
        }
        doc.save(out)
    }
}

private fun saveA4PdfLossless(ctx: Context, bmp: Bitmap, outputName: String? = null): Uri {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, outputName ?: "A4_Print.pdf")
        put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Eprint")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create PDF")
    try {
        resolver.openOutputStream(uri)?.use { out ->
            writeA4PdfLosslessToStream(ctx, out, bmp)
        } ?: error("Could not open stream")
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}

/** Slim centered Gallery-style tick-mark ruler slider with -1 / 0° / +1 step buttons. */
@Composable
private fun CenteredRulerSlider(
    value: Float,
    minDeg: Int,
    maxDeg: Int,
    onChange: (Float) -> Unit,
    onReset: () -> Unit,
    onStepHaptic: () -> Unit
) {
    val span = (maxDeg - minDeg).toFloat().coerceAtLeast(1f)
    val intVal = value.roundToInt().coerceIn(minDeg, maxDeg)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // -1° Button
        Surface(
            onClick = {
                val nv = (intVal - 1).coerceIn(minDeg, maxDeg).toFloat()
                onChange(nv)
                onStepHaptic()
            },
            shape = CircleShape,
            color = Color(0xFF152A35),
            border = BorderStroke(1.dp, Color(0xFF2DD4BF).copy(alpha = 0.6f)),
            modifier = Modifier.size(30.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text("−", color = Color(0xFF2DD4BF), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Slim Tick-Mark Ruler (center = 0°)
        Box(
            modifier = Modifier
                .weight(1f)
                .height(32.dp)
                .pointerInput(minDeg, maxDeg) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        change.consume()
                        val deltaDeg = (dragAmount / size.width.toFloat().coerceAtLeast(1f)) * span
                        val next = (value + deltaDeg).coerceIn(minDeg.toFloat(), maxDeg.toFloat())
                        onChange(next)
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val cy = size.height * 0.52f
                val totalTicks = 30
                val centerX = w * 0.5f

                // Baseline hairline
                drawLine(Color(0xFF284656), Offset(0f, cy), Offset(w, cy), strokeWidth = 1.5f)

                // Active teal segment from center 0° to current position
                val norm = (value - minDeg) / span
                val knobX = norm * w
                drawLine(Color(0xFF2DD4BF), Offset(centerX, cy), Offset(knobX, cy), strokeWidth = 3f)

                // Ruler ticks
                for (i in 0..totalTicks) {
                    val tx = (i.toFloat() / totalTicks) * w
                    val isCenter = i == totalTicks / 2
                    val isMajor = i % 5 == 0
                    val tickH = when {
                        isCenter -> 18f
                        isMajor -> 12f
                        else -> 7f
                    }
                    val tickCol = when {
                        isCenter -> Color(0xFF2DD4BF)
                        isMajor -> Color(0xFF94A3B8)
                        else -> Color(0xFF475569)
                    }
                    drawLine(
                        tickCol,
                        Offset(tx, cy - tickH * 0.5f),
                        Offset(tx, cy + tickH * 0.5f),
                        strokeWidth = if (isCenter) 3f else 1.5f
                    )
                }

                // Slim vertical indicator thumb + tiny top dot
                drawLine(
                    Color(0xFF2DD4BF),
                    Offset(knobX, cy - 12f),
                    Offset(knobX, cy + 12f),
                    strokeWidth = 3.5f,
                    cap = StrokeCap.Round
                )
                drawCircle(Color.White, radius = 3.5f, center = Offset(knobX, cy - 14f))
            }
        }

        // +1° Button
        Surface(
            onClick = {
                val nv = (intVal + 1).coerceIn(minDeg, maxDeg).toFloat()
                onChange(nv)
                onStepHaptic()
            },
            shape = CircleShape,
            color = Color(0xFF152A35),
            border = BorderStroke(1.dp, Color(0xFF2DD4BF).copy(alpha = 0.6f)),
            modifier = Modifier.size(30.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text("+", color = Color(0xFF2DD4BF), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Reset 0° chip
        Surface(
            onClick = { onReset(); onStepHaptic() },
            shape = RoundedCornerShape(7.dp),
            color = if (intVal == 0) Color(0xFF13242E) else Color(0xFF1A3A4A),
            border = BorderStroke(1.dp, if (intVal == 0) Color(0xFF284656) else Color(0xFF2DD4BF).copy(alpha = 0.7f))
        ) {
            Text(
                if (intVal == 0) "0°" else "${if (intVal > 0) "+" else ""}${intVal}°",
                color = if (intVal == 0) Color(0xFF94A3B8) else Color(0xFF2DD4BF),
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 34.dp).padding(horizontal = 5.dp, vertical = 5.dp)
            )
        }
    }
}

@Composable
fun FreeCropRotateScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var baseFullBmp by remember { mutableStateOf<Bitmap?>(null) }
    var orientedFullBmp by remember { mutableStateOf<Bitmap?>(null) }
    var sourceFileName by remember { mutableStateOf("Photo") }
    var orientedPreviewBmp by remember { mutableStateOf<Bitmap?>(null) }
    var displayBmp by remember { mutableStateOf<Bitmap?>(null) }

    var stepRotDeg by remember { mutableIntStateOf(0) }
    var flipH by remember { mutableStateOf(false) }
    var flipV by remember { mutableStateOf(false) }

    var straightenDeg by remember { mutableFloatStateOf(0f) } // -45..0..+45°
    var verticalDeg by remember { mutableFloatStateOf(0f) }   // -30..0..+30°
    var horizontalDeg by remember { mutableFloatStateOf(0f) } // -30..0..+30°

    var activeAdjust by remember { mutableStateOf(AdjustMode.STRAIGHTEN) }
    var showCropRatios by remember { mutableStateOf(true) }
    var aspect by remember { mutableStateOf(CropAspectOpt.ORIGINAL) }

    // Normalized crop box [0..1] on displayBmp
    var cropL by remember { mutableFloatStateOf(0f) }
    var cropT by remember { mutableFloatStateOf(0f) }
    var cropR by remember { mutableFloatStateOf(1f) }
    var cropB by remember { mutableFloatStateOf(1f) }

    var isBusy by remember { mutableStateOf(false) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    var showA4Preview by remember { mutableStateOf(false) }
    var a4PreviewBmp by remember { mutableStateOf<Bitmap?>(null) }
    var a4FullBleed by remember { mutableStateOf(true) }

    fun refreshPreview() {
        val pv = orientedPreviewBmp ?: return
        displayBmp = transformPerspectiveHd(pv, straightenDeg, verticalDeg, horizontalDeg)
    }

    fun rebuildOriented(resetBox: Boolean = false) {
        val src = baseFullBmp ?: return
        val oriented = orientBitmap(src, stepRotDeg, flipH, flipV)
        orientedFullBmp = oriented
        val pv = scaleForPreview(oriented, 1400)
        orientedPreviewBmp = pv
        displayBmp = transformPerspectiveHd(pv, straightenDeg, verticalDeg, horizontalDeg)
        if (resetBox) {
            cropL = 0f; cropT = 0f; cropR = 1f; cropB = 1f
        }
    }

    fun applyAspectRatio(opt: CropAspectOpt) {
        aspect = opt
        val bmp = displayBmp ?: return
        when (opt) {
            CropAspectOpt.CUSTOM -> return
            CropAspectOpt.ORIGINAL -> {
                cropL = 0f; cropT = 0f; cropR = 1f; cropB = 1f
            }
            else -> {
                val target = opt.ratio ?: return
                val imgRatio = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
                val normRatio = target / imgRatio
                var w = 0.94f
                var h = w / normRatio
                if (h > 0.94f) {
                    h = 0.94f
                    w = h * normRatio
                }
                cropL = (0.5f - w / 2f).coerceIn(0f, 1f)
                cropR = (0.5f + w / 2f).coerceIn(0f, 1f)
                cropT = (0.5f - h / 2f).coerceIn(0f, 1f)
                cropB = (0.5f + h / 2f).coerceIn(0f, 1f)
            }
        }
    }

    fun loadPickedUri(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            try {
                val pickedName = PdfToolHelper.queryName(ctx, uri, "Photo")
                val bmp = loadBitmap(ctx, uri, 4096)
                val pv = scaleForPreview(bmp, 1400)
                withContext(Dispatchers.Main) {
                    sourceFileName = pickedName
                    baseFullBmp = bmp
                    orientedFullBmp = bmp
                    orientedPreviewBmp = pv
                    displayBmp = pv
                    stepRotDeg = 0; flipH = false; flipV = false
                    straightenDeg = 0f; verticalDeg = 0f; horizontalDeg = 0f
                    aspect = CropAspectOpt.ORIGINAL
                    activeAdjust = AdjustMode.STRAIGHTEN
                    showCropRatios = true
                    cropL = 0f; cropT = 0f; cropR = 1f; cropB = 1f
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { EprintNotifier.notifyError("Cannot open image") }
            }
        }
    }

    val galleryPicker = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> if (uri != null) loadPickedUri(uri) }
    val cameraLauncher = rememberLauncherForActivityResult(TakePicture()) { ok ->
        val u = cameraUri
        if (ok && u != null) loadPickedUri(u)
    }

    fun launchCamera() {
        try {
            val file = File(ctx.cacheDir, "crop_cam_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            cameraUri = uri
            cameraLauncher.launch(uri)
        } catch (_: Exception) {
            EprintNotifier.notifyError("Camera unavailable")
        }
    }

    /** Render final FULL-RES (up to 4096px) cropped bitmap using the exact same 3D perspective transform. */
    fun buildFullResCropped(): Bitmap? {
        val src = orientedFullBmp ?: return null
        val transformed = transformPerspectiveHd(src, straightenDeg, verticalDeg, horizontalDeg)
        val maxX = (transformed.width - 1).coerceAtLeast(0)
        val maxY = (transformed.height - 1).coerceAtLeast(0)
        val x = (cropL * transformed.width).roundToInt().coerceIn(0, maxX)
        val y = (cropT * transformed.height).roundToInt().coerceIn(0, maxY)
        val w = ((cropR - cropL) * transformed.width).roundToInt().coerceIn(1, (transformed.width - x).coerceAtLeast(1))
        val h = ((cropB - cropT) * transformed.height).roundToInt().coerceIn(1, (transformed.height - y).coerceAtLeast(1))
        val cropped = Bitmap.createBitmap(transformed, x, y, w, h)
        if (transformed !== src && transformed !== cropped) transformed.recycle()
        return cropped
    }

    fun openA4Preview(fullBleed: Boolean = a4FullBleed) {
        isBusy = true
        scope.launch(Dispatchers.IO) {
            try {
                val cropped = buildFullResCropped() ?: error("No photo")
                val sheet = fitOntoA4Sheet(cropped, fillFullBleed = fullBleed)
                if (cropped !== orientedFullBmp) cropped.recycle()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    a4PreviewBmp = sheet
                    showA4Preview = true
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Preview failed", "प्रीव्यू नहीं बना"))
                }
            }
        }
    }

    fun saveOutput(forceA4: Boolean = (aspect == CropAspectOpt.A4)) {
        isBusy = true
        val suffix = if (forceA4) "A4" else "Cropped"
        val outName = PdfToolHelper.buildCleanOutputName(sourceFileName, suffix, "jpg", fallbackBase = "Photo")
        scope.launch(Dispatchers.IO) {
            try {
                val cropped = buildFullResCropped() ?: error("No photo")
                val finalBmp = if (forceA4) fitOntoA4Sheet(cropped, fillFullBleed = a4FullBleed) else cropped
                val uri = saveCroppedJpg(ctx, finalBmp, if (forceA4) "A4_Photo" else "Cropped_Photo", outName)
                if (finalBmp !== cropped) cropped.recycle()
                if (finalBmp !== orientedFullBmp) finalBmp.recycle()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintNotifier.notifyImageSaved(savedUri = uri, mime = "image/jpeg")
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Save failed", "सेव नहीं हुआ"))
                }
            }
        }
    }

    fun shareOutput() {
        isBusy = true
        scope.launch(Dispatchers.IO) {
            try {
                val cropped = buildFullResCropped() ?: error("No photo")
                val finalBmp = if (aspect == CropAspectOpt.A4) fitOntoA4Sheet(cropped, fillFullBleed = a4FullBleed) else cropped
                val file = File(ctx.cacheDir, "Cropped_Share_${System.currentTimeMillis()}.jpg")
                file.outputStream().use { finalBmp.compress(Bitmap.CompressFormat.JPEG, 100, it) }
                if (finalBmp !== cropped) cropped.recycle()
                if (finalBmp !== orientedFullBmp) finalBmp.recycle()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, file, "image/jpeg", "Share Cropped Photo")
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Share failed", "शेयर नहीं हुआ"))
                }
            }
        }
    }

    BackHandler(onBack = onBack)

    val bmp = displayBmp
    val fullBmp = orientedFullBmp
    val outWpx = if (aspect == CropAspectOpt.A4) 2480 else fullBmp?.let { ((cropR - cropL) * it.width).roundToInt() } ?: 0
    val outHpx = if (aspect == CropAspectOpt.A4) 3508 else fullBmp?.let { ((cropB - cropT) * it.height).roundToInt() } ?: 0
    val totalDisplayRot = (((stepRotDeg + straightenDeg.roundToInt()) % 360) + 360) % 360

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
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
                Text(EprintLang.t("Free Crop & Rotate", "फ़्री क्रॉप और रोटेट"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                if (bmp != null) {
                    Text(
                        "${outWpx}×${outHpx} px • ${aspect.label} • ${totalDisplayRot}°" +
                            if (aspect == CropAspectOpt.A4) " • A4 300 DPI" else "",
                        color = Color(0xFF2DD4BF),
                        fontSize = 10.sp
                    )
                }
            }
            if (bmp != null) {
                Surface(
                    onClick = {
                        stepRotDeg = 0; flipH = false; flipV = false
                        straightenDeg = 0f; verticalDeg = 0f; horizontalDeg = 0f
                        aspect = CropAspectOpt.ORIGINAL
                        rebuildOriented(resetBox = true)
                        EprintHaptics.tick(view)
                    },
                    shape = RoundedCornerShape(9.dp),
                    color = Color(0xFF142631),
                    border = BorderStroke(1.dp, Color(0xFF254454))
                ) {
                    Icon(Icons.Default.RestartAlt, "Reset", tint = Color(0xFFCBD5E1), modifier = Modifier.padding(7.dp).size(18.dp))
                }
            }
        }

        // Main Crop Workspace
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(Color(0xFF071015)),
            contentAlignment = Alignment.Center
        ) {
            if (bmp == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(28.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .background(Brush.linearGradient(listOf(Color(0xFF0EA5E9), Color(0xFF0284C7))), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.CropRotate, null, tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    Text(EprintLang.t("Crop, Rotate & Perspective", "क्रॉप, रोटेट और पर्सपेक्टिव"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        EprintLang.t(
                            "Gallery-style 3D Straighten, Vertical & Horizontal tilt (zero white corners), exact A4 300 DPI crop & crisp lossless save.",
                            "गैलरी-स्टाइल 3D सीधा करें, वर्टिकल/हॉरिज़ॉन्टल टिल्ट, सटीक A4 300 DPI क्रॉप और शार्प सेव।"
                        ),
                        color = Color(0xFF94A3B8),
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = { galleryPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 13.dp)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(EprintLang.t("Gallery", "गैलरी"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                        OutlinedButton(
                            onClick = { launchCamera() },
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF2DD4BF)),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 13.dp)
                        ) {
                            Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(EprintLang.t("Camera", "कैमरा"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
                }
            } else {
                val img = remember(bmp) { bmp.asImageBitmap() }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(bmp) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val vw = size.width.toFloat()
                                val vh = size.height.toFloat()
                                val fit = min(vw / bmp.width.toFloat(), vh / bmp.height.toFloat()) * 0.90f
                                val dw = bmp.width * fit
                                val dh = bmp.height * fit
                                val imgL = (vw - dw) / 2f
                                val imgT = (vh - dh) / 2f

                                fun sx(nx: Float) = imgL + nx * dw
                                fun sy(ny: Float) = imgT + ny * dh

                                val cl = sx(cropL); val ct = sy(cropT)
                                val cr = sx(cropR); val cb = sy(cropB)
                                val midX = (cl + cr) * 0.5f
                                val midY = (ct + cb) * 0.5f

                                val corners = listOf(
                                    CropDragHandle.TL to Offset(cl, ct),
                                    CropDragHandle.TR to Offset(cr, ct),
                                    CropDragHandle.BR to Offset(cr, cb),
                                    CropDragHandle.BL to Offset(cl, cb)
                                )
                                val edges = listOf(
                                    CropDragHandle.T to Offset(midX, ct),
                                    CropDragHandle.B to Offset(midX, cb),
                                    CropDragHandle.L to Offset(cl, midY),
                                    CropDragHandle.R to Offset(cr, midY)
                                )
                                val nearCorner = corners.minByOrNull { (it.second - down.position).getDistance() }
                                val nearEdge = edges.minByOrNull { (it.second - down.position).getDistance() }
                                val handle = when {
                                    nearCorner != null && (nearCorner.second - down.position).getDistance() < 64f -> nearCorner.first
                                    nearEdge != null && (nearEdge.second - down.position).getDistance() < 56f -> nearEdge.first
                                    down.position.x in cl..cr && down.position.y in ct..cb -> CropDragHandle.MOVE
                                    else -> CropDragHandle.NONE
                                }
                                if (handle == CropDragHandle.NONE) return@awaitEachGesture

                                val minFrac = 0.08f
                                var switchedToCustom = false
                                do {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.pressed } ?: break
                                    val dx = (ch.position.x - ch.previousPosition.x) / dw
                                    val dy = (ch.position.y - ch.previousPosition.y) / dh
                                    if (handle != CropDragHandle.MOVE && aspect != CropAspectOpt.CUSTOM && !switchedToCustom) {
                                        // Automatically highlight "Custom" teal pill on ANY corner or edge drag!
                                        aspect = CropAspectOpt.CUSTOM
                                        switchedToCustom = true
                                    }
                                    when (handle) {
                                        CropDragHandle.TL -> {
                                            cropL = (cropL + dx).coerceIn(0f, cropR - minFrac)
                                            cropT = (cropT + dy).coerceIn(0f, cropB - minFrac)
                                        }
                                        CropDragHandle.TR -> {
                                            cropR = (cropR + dx).coerceIn(cropL + minFrac, 1f)
                                            cropT = (cropT + dy).coerceIn(0f, cropB - minFrac)
                                        }
                                        CropDragHandle.BR -> {
                                            cropR = (cropR + dx).coerceIn(cropL + minFrac, 1f)
                                            cropB = (cropB + dy).coerceIn(cropT + minFrac, 1f)
                                        }
                                        CropDragHandle.BL -> {
                                            cropL = (cropL + dx).coerceIn(0f, cropR - minFrac)
                                            cropB = (cropB + dy).coerceIn(cropT + minFrac, 1f)
                                        }
                                        CropDragHandle.T -> cropT = (cropT + dy).coerceIn(0f, cropB - minFrac)
                                        CropDragHandle.B -> cropB = (cropB + dy).coerceIn(cropT + minFrac, 1f)
                                        CropDragHandle.L -> cropL = (cropL + dx).coerceIn(0f, cropR - minFrac)
                                        CropDragHandle.R -> cropR = (cropR + dx).coerceIn(cropL + minFrac, 1f)
                                        CropDragHandle.MOVE -> {
                                            val w = cropR - cropL
                                            val h = cropB - cropT
                                            val nl = (cropL + dx).coerceIn(0f, 1f - w)
                                            val nt = (cropT + dy).coerceIn(0f, 1f - h)
                                            cropL = nl; cropR = nl + w
                                            cropT = nt; cropB = nt + h
                                        }
                                        CropDragHandle.NONE -> Unit
                                    }
                                    ch.consume()
                                } while (ev.changes.any { it.pressed })
                            }
                        }
                ) {
                    val fit = min(size.width / bmp.width.toFloat(), size.height / bmp.height.toFloat()) * 0.90f
                    val dw = bmp.width * fit
                    val dh = bmp.height * fit
                    val imgL = (size.width - dw) / 2f
                    val imgT = (size.height - dh) / 2f

                    drawImage(
                        image = img,
                        dstOffset = IntOffset(imgL.roundToInt(), imgT.roundToInt()),
                        dstSize = IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1)),
                        filterQuality = FilterQuality.High
                    )

                    val cl = imgL + cropL * dw
                    val ct = imgT + cropT * dh
                    val cr = imgL + cropR * dw
                    val cb = imgT + cropB * dh
                    val midX = (cl + cr) * 0.5f
                    val midY = (ct + cb) * 0.5f

                    // Dark scrim outside crop box
                    val dim = Color(0xAA000000)
                    drawRect(dim, Offset(imgL, imgT), Size(dw, (ct - imgT).coerceAtLeast(0f)))
                    drawRect(dim, Offset(imgL, cb), Size(dw, (imgT + dh - cb).coerceAtLeast(0f)))
                    drawRect(dim, Offset(imgL, ct), Size((cl - imgL).coerceAtLeast(0f), (cb - ct).coerceAtLeast(0f)))
                    drawRect(dim, Offset(cr, ct), Size((imgL + dw - cr).coerceAtLeast(0f), (cb - ct).coerceAtLeast(0f)))

                    // Rule-of-thirds grid
                    val gridCol = Color.White.copy(alpha = 0.42f)
                    for (i in 1..2) {
                        val gx = cl + (cr - cl) * (i / 3f)
                        val gy = ct + (cb - ct) * (i / 3f)
                        drawLine(gridCol, Offset(gx, ct), Offset(gx, cb), strokeWidth = 1f)
                        drawLine(gridCol, Offset(cl, gy), Offset(cr, gy), strokeWidth = 1f)
                    }

                    // Crop outline (Eprint teal)
                    drawRect(Color(0xFF2DD4BF), Offset(cl, ct), Size(cr - cl, cb - ct), style = Stroke(2.2f))

                    // 4 Corner L-handles + 4 Side Edge midpoint bars (Gallery style!)
                    val cornerLen = 24f
                    val barHalf = 18f
                    val hw = 6f
                    val hc = Color.White
                    drawLine(hc, Offset(cl, ct), Offset(cl + cornerLen, ct), strokeWidth = hw)
                    drawLine(hc, Offset(cl, ct), Offset(cl, ct + cornerLen), strokeWidth = hw)
                    drawLine(hc, Offset(cr, ct), Offset(cr - cornerLen, ct), strokeWidth = hw)
                    drawLine(hc, Offset(cr, ct), Offset(cr, ct + cornerLen), strokeWidth = hw)
                    drawLine(hc, Offset(cr, cb), Offset(cr - cornerLen, cb), strokeWidth = hw)
                    drawLine(hc, Offset(cr, cb), Offset(cr, cb - cornerLen), strokeWidth = hw)
                    drawLine(hc, Offset(cl, cb), Offset(cl + cornerLen, cb), strokeWidth = hw)
                    drawLine(hc, Offset(cl, cb), Offset(cl, cb - cornerLen), strokeWidth = hw)
                    // 4 side midpoint bars
                    drawLine(hc, Offset(midX - barHalf, ct), Offset(midX + barHalf, ct), strokeWidth = hw, cap = StrokeCap.Round)
                    drawLine(hc, Offset(midX - barHalf, cb), Offset(midX + barHalf, cb), strokeWidth = hw, cap = StrokeCap.Round)
                    drawLine(hc, Offset(cl, midY - barHalf), Offset(cl, midY + barHalf), strokeWidth = hw, cap = StrokeCap.Round)
                    drawLine(hc, Offset(cr, midY - barHalf), Offset(cr, midY + barHalf), strokeWidth = hw, cap = StrokeCap.Round)
                }
            }

            if (isBusy) {
                Surface(shape = RoundedCornerShape(12.dp), color = Color(0xE60A141A), border = BorderStroke(1.dp, Color(0xFF2DD4BF))) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF2DD4BF))
                        Text("Processing HD...", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Gallery-Style Clean Bottom Controls (Eprint Dark-Teal Glass Theme!)
        if (bmp != null) {
            Surface(
                color = Color(0xFF0E1D25),
                border = BorderStroke(1.dp, Color(0xFF22424F))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    // Crop Ratios Pill Strip (Custom, Original, 1:1, 4:3, 3:4, A4) + A4 Preview toggle
                    if (showCropRatios) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CropAspectOpt.entries.forEach { opt ->
                                val sel = aspect == opt
                                Surface(
                                    onClick = { applyAspectRatio(opt); EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                                    border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656))
                                ) {
                                    Text(
                                        opt.label,
                                        color = if (sel) Color.White else Color(0xFFCBD5E1),
                                        fontSize = 10.5.sp,
                                        fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                                    )
                                }
                            }
                            if (aspect == CropAspectOpt.A4) {
                                Surface(
                                    onClick = { EprintHaptics.tick(view); openA4Preview() },
                                    shape = RoundedCornerShape(999.dp),
                                    color = Color(0xFF0284C7),
                                    border = BorderStroke(1.dp, Color(0xFF7DD3FC))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(Icons.Default.Visibility, null, tint = Color.White, modifier = Modifier.size(13.dp))
                                        Text("A4 Preview", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.ExtraBold)
                                    }
                                }
                            }
                        }
                    }

                    // Gallery-style Action Icons Row: Rotate 90° | Mirror | Flip V | Crop Ratios
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        @Composable
                        fun ActionIconPill(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(onClick = onClick)
                                    .padding(horizontal = 12.dp, vertical = 3.dp)
                            ) {
                                Icon(icon, label, tint = if (active) Color(0xFF2DD4BF) else Color(0xFFE2E8F0), modifier = Modifier.size(19.dp))
                                Text(label, color = if (active) Color(0xFF2DD4BF) else Color(0xFF94A3B8), fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        ActionIconPill(Icons.Default.RotateRight, "Rotate") {
                            stepRotDeg = (stepRotDeg + 90) % 360
                            aspect = CropAspectOpt.ORIGINAL
                            rebuildOriented(resetBox = true)
                            EprintHaptics.tick(view)
                        }
                        ActionIconPill(Icons.Default.Flip, "Mirror", active = flipH) {
                            flipH = !flipH
                            rebuildOriented(resetBox = false)
                            EprintHaptics.tick(view)
                        }
                        ActionIconPill(Icons.Default.SwapVert, "Flip V", active = flipV) {
                            flipV = !flipV
                            rebuildOriented(resetBox = false)
                            EprintHaptics.tick(view)
                        }
                        ActionIconPill(Icons.Default.Crop, "Crop", active = showCropRatios) {
                            showCropRatios = !showCropRatios
                            EprintHaptics.tick(view)
                        }
                    }

                    // Gallery-style Mode Circles: Straighten | Vertical | Horizontal (teal active ring + live degree!)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AdjustMode.entries.forEach { mode ->
                            val sel = activeAdjust == mode
                            val valueDeg = when (mode) {
                                AdjustMode.STRAIGHTEN -> straightenDeg.roundToInt()
                                AdjustMode.VERTICAL -> verticalDeg.roundToInt()
                                AdjustMode.HORIZONTAL -> horizontalDeg.roundToInt()
                            }
                            Surface(
                                onClick = { activeAdjust = mode; EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                                border = BorderStroke(if (sel) 1.5.dp else 1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 6.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        if (valueDeg != 0) "$valueDeg° " else "",
                                        color = if (sel) Color(0xFF99F6E4) else Color(0xFF2DD4BF),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                    Text(
                                        mode.label,
                                        color = Color.White,
                                        fontSize = 10.5.sp,
                                        fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }

                    // Active Slim Centered Tick-Ruler Slider (-1 | 0° center | +1)
                    val curVal = when (activeAdjust) {
                        AdjustMode.STRAIGHTEN -> straightenDeg
                        AdjustMode.VERTICAL -> verticalDeg
                        AdjustMode.HORIZONTAL -> horizontalDeg
                    }
                    CenteredRulerSlider(
                        value = curVal,
                        minDeg = activeAdjust.minDeg,
                        maxDeg = activeAdjust.maxDeg,
                        onChange = { nv ->
                            when (activeAdjust) {
                                AdjustMode.STRAIGHTEN -> straightenDeg = nv
                                AdjustMode.VERTICAL -> verticalDeg = nv
                                AdjustMode.HORIZONTAL -> horizontalDeg = nv
                            }
                            refreshPreview()
                        },
                        onReset = {
                            when (activeAdjust) {
                                AdjustMode.STRAIGHTEN -> straightenDeg = 0f
                                AdjustMode.VERTICAL -> verticalDeg = 0f
                                AdjustMode.HORIZONTAL -> horizontalDeg = 0f
                            }
                            refreshPreview()
                        },
                        onStepHaptic = { EprintHaptics.tick(view) }
                    )

                    // Slim Bottom Action Bar (Gallery | Save JPG / A4 | Share)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            onClick = { galleryPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            shape = RoundedCornerShape(9.dp),
                            color = Color(0xFF1A3A4A),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.size(38.dp)
                        ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.PhotoLibrary, "New photo", tint = Color.White, modifier = Modifier.size(18.dp)) } }
                        Button(
                            onClick = { saveOutput(forceA4 = (aspect == CropAspectOpt.A4)) },
                            enabled = !isBusy,
                            shape = RoundedCornerShape(9.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            modifier = Modifier.weight(1f).height(38.dp)
                        ) {
                            Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                if (aspect == CropAspectOpt.A4) "Save A4 (300 DPI)" else "Save JPG",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Surface(
                            onClick = { if (!isBusy) shareOutput() },
                            shape = RoundedCornerShape(9.dp),
                            color = Color(0xFF1A3A4A),
                            border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                            modifier = Modifier.size(38.dp)
                        ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Share, "Share", tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp)) } }
                    }
                }
            }
        }
    }

    // Full-Screen A4 Paper Preview Dialog (2-finger pinch-zoom + Margin toggle + Save JPG / PDF / Print)
    val pvBmp = a4PreviewBmp
    if (showA4Preview && pvBmp != null) {
        var pvZoom by remember { mutableFloatStateOf(1f) }
        var pvPan by remember { mutableStateOf(Offset.Zero) }
        val closeA4Preview = {
            showA4Preview = false
            a4PreviewBmp = null
        }
        Dialog(
            onDismissRequest = closeA4Preview,
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0A141A))
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        onClick = closeA4Preview,
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF142631),
                        border = BorderStroke(1.dp, Color(0xFF254454))
                    ) {
                        Box(Modifier.padding(8.dp)) {
                            Icon(Icons.Default.Close, "Close", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("A4 Paper Preview", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("210×297 mm • 2480×3508 px (300 DPI)", color = Color(0xFF2DD4BF), fontSize = 10.sp)
                    }
                    Surface(
                        onClick = {
                            if (!isBusy) {
                                a4FullBleed = !a4FullBleed
                                openA4Preview(fullBleed = a4FullBleed)
                                EprintHaptics.tick(view)
                            }
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = if (a4FullBleed) Color(0xFF0F766E) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                    ) {
                        Text(
                            if (a4FullBleed) "Full Page" else "Margin",
                            color = Color.White,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clipToBounds()
                        .background(Color(0xFF0E1B22))
                        .pointerInput(Unit) {
                            detectTransformGestures { _, panChange, zoomChange, _ ->
                                val nz = (pvZoom * zoomChange).coerceIn(1f, 4f)
                                pvZoom = nz
                                val maxPx = ((nz - 1f) * size.width * 0.5f).coerceAtLeast(0f)
                                val maxPy = ((nz - 1f) * size.height * 0.5f).coerceAtLeast(0f)
                                pvPan = if (nz <= 1.02f) Offset.Zero else Offset(
                                    (pvPan.x + panChange.x).coerceIn(-maxPx, maxPx),
                                    (pvPan.y + panChange.y).coerceIn(-maxPy, maxPy)
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .padding(16.dp)
                            .aspectRatio(210f / 297f)
                            .graphicsLayer(
                                scaleX = pvZoom,
                                scaleY = pvZoom,
                                translationX = pvPan.x,
                                translationY = pvPan.y
                            )
                            .background(Color.White)
                            .border(1.dp, Color(0xFFCBD5E1))
                    ) {
                        Image(
                            bitmap = remember(pvBmp) { pvBmp.asImageBitmap() },
                            contentDescription = "A4 preview",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = !isBusy,
                        onClick = {
                            isBusy = true
                            scope.launch(Dispatchers.IO) {
                                try {
                                    val outName = PdfToolHelper.buildCleanOutputName(sourceFileName, "A4", "jpg", fallbackBase = "Photo")
                                    val uri = saveCroppedJpg(ctx, pvBmp, "A4_Photo", outName)
                                    withContext(Dispatchers.Main) {
                                        isBusy = false
                                        EprintHaptics.confirm(view)
                                        EprintNotifier.notifyImageSaved(savedUri = uri, mime = "image/jpeg")
                                    }
                                } catch (_: Exception) {
                                    withContext(Dispatchers.Main) {
                                        isBusy = false
                                        EprintNotifier.notifyError("Save failed")
                                    }
                                }
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(42.dp)
                    ) {
                        Text("Save JPG", fontWeight = FontWeight.ExtraBold, fontSize = 11.5.sp)
                    }
                    Button(
                        enabled = !isBusy,
                        onClick = {
                            isBusy = true
                            scope.launch(Dispatchers.IO) {
                                try {
                                    val outName = PdfToolHelper.buildCleanOutputName(sourceFileName, "A4", "pdf", fallbackBase = "Photo")
                                    val uri = saveA4PdfLossless(ctx, pvBmp, outName)
                                    withContext(Dispatchers.Main) {
                                        isBusy = false
                                        EprintHaptics.confirm(view)
                                        EprintNotifier.notifyPdfSaved(savedUri = uri)
                                    }
                                } catch (_: Exception) {
                                    withContext(Dispatchers.Main) {
                                        isBusy = false
                                        EprintNotifier.notifyError("PDF save failed")
                                    }
                                }
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(42.dp)
                    ) {
                        Text("Save PDF", fontWeight = FontWeight.ExtraBold, fontSize = 11.5.sp)
                    }
                    Button(
                        enabled = !isBusy,
                        onClick = {
                            try {
                                EprintHaptics.confirm(view)
                                printPdf(ctx, 300) { out -> writeA4PdfLosslessToStream(ctx, out, pvBmp) }
                            } catch (_: Exception) {
                                EprintNotifier.notifyError("Print unavailable")
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(42.dp)
                    ) {
                        Text("Print A4", fontWeight = FontWeight.ExtraBold, fontSize = 11.5.sp)
                    }
                }
            }
        }
    }
}
