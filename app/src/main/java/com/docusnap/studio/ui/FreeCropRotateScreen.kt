package com.docusnap.studio.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicture
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.docusnap.studio.core.loadBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

private enum class CropAspectOpt(val label: String, val ratio: Float?) {
    FREE("Free", null),
    SQ("1:1", 1f),
    FOUR_FIVE("4:5", 4f / 5f),
    THREE_FOUR("3:4", 3f / 4f),
    SIXTEEN_NINE("16:9", 16f / 9f),
    A4("A4", 210f / 297f)
}

private enum class CropSliderMode(val label: String) {
    NONE(""),
    H_TILT("Horizontal"),
    V_TILT("Vertical"),
    ROTATE_360("0–360°")
}

private enum class CropDragHandle { NONE, TL, TR, BR, BL, MOVE }

/**
 * High-quality anti-aliased transform supporting 90° step rotation + 0..360° free rotation,
 * H/V flip, and zero-centered Horizontal/Vertical skew-tilt while keeping maximum pixel sharpness.
 */
private fun transformBitmapHd(
    src: Bitmap,
    totalRotDeg: Float,
    flipH: Boolean,
    flipV: Boolean,
    hTiltDeg: Float,
    vTiltDeg: Float
): Bitmap {
    val normRot = ((totalRotDeg % 360f) + 360f) % 360f
    val isIdentity = normRot == 0f && !flipH && !flipV && hTiltDeg == 0f && vTiltDeg == 0f
    if (isIdentity) return src

    val m = Matrix()
    val cx = src.width / 2f
    val cy = src.height / 2f
    m.postTranslate(-cx, -cy)
    m.postScale(if (flipH) -1f else 1f, if (flipV) -1f else 1f)
    if (hTiltDeg != 0f || vTiltDeg != 0f) {
        val kx = tan(Math.toRadians(hTiltDeg.toDouble())).toFloat().coerceIn(-0.9f, 0.9f)
        val ky = tan(Math.toRadians(vTiltDeg.toDouble())).toFloat().coerceIn(-0.9f, 0.9f)
        m.postSkew(kx, ky)
    }
    if (normRot != 0f) {
        m.postRotate(normRot)
    }

    val bounds = RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
    m.mapRect(bounds)
    // Cap output safely below OOM (~4096 px max side) while keeping full crisp resolution
    val maxSide = 4096f
    val curMax = maxOf(bounds.width(), bounds.height()).coerceAtLeast(1f)
    val safetyScale = if (curMax > maxSide) maxSide / curMax else 1f
    if (safetyScale < 1f) {
        m.postScale(safetyScale, safetyScale)
        bounds.set(0f, 0f, src.width.toFloat(), src.height.toFloat())
        m.mapRect(bounds)
    }

    val outW = bounds.width().roundToInt().coerceAtLeast(16)
    val outH = bounds.height().roundToInt().coerceAtLeast(16)
    m.postTranslate(-bounds.left, -bounds.top)

    val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val cv = AndroidCanvas(out)
    cv.drawColor(AndroidColor.WHITE)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    cv.drawBitmap(src, m, paint)
    return out
}

private fun saveCroppedJpg(ctx: Context, bmp: Bitmap): Uri {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "Cropped_Photo_${System.currentTimeMillis()}.jpg")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Eprint")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create image")
    try {
        resolver.openOutputStream(uri)?.use { out ->
            // 100% quality so cropped high-res documents/PAN cards stay razor crisp!
            bmp.compress(Bitmap.CompressFormat.JPEG, 100, out)
        } ?: error("Could not open stream")
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}

@Composable
fun FreeCropRotateScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var baseBmp by remember { mutableStateOf<Bitmap?>(null) }
    var workingBmp by remember { mutableStateOf<Bitmap?>(null) }
    var stepRotDeg by remember { mutableIntStateOf(0) }
    var freeRotDeg by remember { mutableFloatStateOf(0f) } // 0..360°
    var hTiltDeg by remember { mutableFloatStateOf(0f) }   // -45..0..+45°
    var vTiltDeg by remember { mutableFloatStateOf(0f) }   // -45..0..+45°
    var flipH by remember { mutableStateOf(false) }
    var flipV by remember { mutableStateOf(false) }
    var aspect by remember { mutableStateOf(CropAspectOpt.FREE) }
    var activeSlider by remember { mutableStateOf(CropSliderMode.NONE) }

    // Normalized crop box [0..1] on workingBmp
    var cropL by remember { mutableFloatStateOf(0.05f) }
    var cropT by remember { mutableFloatStateOf(0.05f) }
    var cropR by remember { mutableFloatStateOf(0.95f) }
    var cropB by remember { mutableFloatStateOf(0.95f) }

    var drawerExpanded by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }

    val totalRotDeg = ((stepRotDeg + freeRotDeg) % 360f + 360f) % 360f

    fun applyTransform(resetBox: Boolean = false) {
        val src = baseBmp ?: return
        workingBmp = transformBitmapHd(src, stepRotDeg + freeRotDeg, flipH, flipV, hTiltDeg, vTiltDeg)
        if (resetBox) {
            cropL = 0.05f; cropT = 0.05f; cropR = 0.95f; cropB = 0.95f
        }
    }

    fun applyAspectRatio(opt: CropAspectOpt) {
        aspect = opt
        val bmp = workingBmp ?: return
        val target = opt.ratio ?: return
        val imgRatio = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
        val normRatio = target / imgRatio
        var w = 0.86f
        var h = w / normRatio
        if (h > 0.86f) {
            h = 0.86f
            w = h * normRatio
        }
        cropL = (0.5f - w / 2f).coerceIn(0f, 1f)
        cropR = (0.5f + w / 2f).coerceIn(0f, 1f)
        cropT = (0.5f - h / 2f).coerceIn(0f, 1f)
        cropB = (0.5f + h / 2f).coerceIn(0f, 1f)
    }

    fun loadPickedUri(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            try {
                // Full crisp resolution up to 4096px!
                val bmp = loadBitmap(ctx, uri, 4096)
                withContext(Dispatchers.Main) {
                    baseBmp = bmp
                    workingBmp = bmp
                    stepRotDeg = 0; freeRotDeg = 0f; hTiltDeg = 0f; vTiltDeg = 0f
                    flipH = false; flipV = false
                    aspect = CropAspectOpt.FREE
                    activeSlider = CropSliderMode.NONE
                    cropL = 0.05f; cropT = 0.05f; cropR = 0.95f; cropB = 0.95f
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

    fun buildCroppedBitmap(): Bitmap? {
        val bmp = workingBmp ?: return null
        val x = (cropL * bmp.width).roundToInt().coerceIn(0, bmp.width - 10)
        val y = (cropT * bmp.height).roundToInt().coerceIn(0, bmp.height - 10)
        val w = ((cropR - cropL) * bmp.width).roundToInt().coerceIn(10, bmp.width - x)
        val h = ((cropB - cropT) * bmp.height).roundToInt().coerceIn(10, bmp.height - y)
        return Bitmap.createBitmap(bmp, x, y, w, h)
    }

    fun saveOutput() {
        isBusy = true
        scope.launch(Dispatchers.IO) {
            try {
                val outBmp = buildCroppedBitmap() ?: error("No photo")
                val uri = saveCroppedJpg(ctx, outBmp)
                if (outBmp !== workingBmp) outBmp.recycle()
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
    }

    fun shareOutput() {
        isBusy = true
        scope.launch(Dispatchers.IO) {
            try {
                val outBmp = buildCroppedBitmap() ?: error("No photo")
                val file = File(ctx.cacheDir, "Cropped_Share_${System.currentTimeMillis()}.jpg")
                file.outputStream().use { outBmp.compress(Bitmap.CompressFormat.JPEG, 100, it) }
                if (outBmp !== workingBmp) outBmp.recycle()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, file, "image/jpeg", "Share Cropped Photo")
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError("Share failed")
                }
            }
        }
    }

    BackHandler(onBack = onBack)

    val bmp = workingBmp
    val outWpx = bmp?.let { ((cropR - cropL) * it.width).roundToInt() } ?: 0
    val outHpx = bmp?.let { ((cropB - cropT) * it.height).roundToInt() } ?: 0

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
                Text("Free Crop & Rotate", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                if (bmp != null) {
                    Text("${outWpx}×${outHpx} px • ${aspect.label} • ${totalRotDeg.roundToInt()}°", color = Color(0xFF2DD4BF), fontSize = 10.sp)
                }
            }
        }

        // Crop Workspace
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            if (bmp == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(28.dp)
                ) {
                    Box(
                        modifier = Modifier.size(80.dp).background(Brush.linearGradient(listOf(Color(0xFF0EA5E9), Color(0xFF0284C7))), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.CropRotate, null, tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    Text("Crop, Rotate & Tilt Studio", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        "HD lossless crop with ratio presets, auto-Free corner drag, H/V tilt & 0–360° smooth rotation.",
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
                            Text("Gallery", fontWeight = FontWeight.Bold, fontSize = 14.sp)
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
                            Text("Camera", fontWeight = FontWeight.Bold, fontSize = 14.sp)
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

                                val corners = listOf(
                                    CropDragHandle.TL to Offset(sx(cropL), sy(cropT)),
                                    CropDragHandle.TR to Offset(sx(cropR), sy(cropT)),
                                    CropDragHandle.BR to Offset(sx(cropR), sy(cropB)),
                                    CropDragHandle.BL to Offset(sx(cropL), sy(cropB))
                                )
                                val nearest = corners.minByOrNull { (it.second - down.position).getDistance() }
                                val handle = when {
                                    nearest != null && (nearest.second - down.position).getDistance() < 68f -> nearest.first
                                    down.position.x in sx(cropL)..sx(cropR) && down.position.y in sy(cropT)..sy(cropB) -> CropDragHandle.MOVE
                                    else -> CropDragHandle.NONE
                                }
                                if (handle == CropDragHandle.NONE) return@awaitEachGesture

                                val minFrac = 0.08f
                                var switchedToFree = false
                                do {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.pressed } ?: break
                                    val dx = (ch.position.x - ch.previousPosition.x) / dw
                                    val dy = (ch.position.y - ch.previousPosition.y) / dh
                                    if (handle != CropDragHandle.MOVE && aspect != CropAspectOpt.FREE && !switchedToFree) {
                                        // Automatically highlight "Free" teal pill as soon as user resizes any corner!
                                        aspect = CropAspectOpt.FREE
                                        switchedToFree = true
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

                    val dim = Color(0x99000000)
                    drawRect(dim, Offset(imgL, imgT), Size(dw, (ct - imgT).coerceAtLeast(0f)))
                    drawRect(dim, Offset(imgL, cb), Size(dw, (imgT + dh - cb).coerceAtLeast(0f)))
                    drawRect(dim, Offset(imgL, ct), Size((cl - imgL).coerceAtLeast(0f), (cb - ct).coerceAtLeast(0f)))
                    drawRect(dim, Offset(cr, ct), Size((imgL + dw - cr).coerceAtLeast(0f), (cb - ct).coerceAtLeast(0f)))

                    val gridCol = Color.White.copy(alpha = 0.45f)
                    for (i in 1..2) {
                        val gx = cl + (cr - cl) * (i / 3f)
                        val gy = ct + (cb - ct) * (i / 3f)
                        drawLine(gridCol, Offset(gx, ct), Offset(gx, cb), strokeWidth = 1f)
                        drawLine(gridCol, Offset(cl, gy), Offset(cr, gy), strokeWidth = 1f)
                    }

                    drawRect(Color(0xFF2DD4BF), Offset(cl, ct), Size(cr - cl, cb - ct), style = Stroke(2.4f))

                    val handleLen = 22f
                    val hw = 6f
                    val hc = Color.White
                    drawLine(hc, Offset(cl, ct), Offset(cl + handleLen, ct), strokeWidth = hw)
                    drawLine(hc, Offset(cl, ct), Offset(cl, ct + handleLen), strokeWidth = hw)
                    drawLine(hc, Offset(cr, ct), Offset(cr - handleLen, ct), strokeWidth = hw)
                    drawLine(hc, Offset(cr, ct), Offset(cr, ct + handleLen), strokeWidth = hw)
                    drawLine(hc, Offset(cr, cb), Offset(cr - handleLen, cb), strokeWidth = hw)
                    drawLine(hc, Offset(cr, cb), Offset(cr, cb - handleLen), strokeWidth = hw)
                    drawLine(hc, Offset(cl, cb), Offset(cl + handleLen, cb), strokeWidth = hw)
                    drawLine(hc, Offset(cl, cb), Offset(cl, cb - handleLen), strokeWidth = hw)
                }
            }
        }

        // Expandable ^ Drawer
        if (bmp != null) {
            EprintExpandableDrawer(
                expanded = drawerExpanded,
                onToggle = { drawerExpanded = !drawerExpanded; EprintHaptics.tick(view) },
                drawerLabel = "${aspect.label} • ${totalRotDeg.roundToInt()}° • H${hTiltDeg.roundToInt()}° V${vTiltDeg.roundToInt()}°",
                expandedContent = {
                    // Active Interactive Slider (Horizontal -45..0..+45 | Vertical -45..0..+45 | Rotate 0..360°)
                    if (activeSlider != CropSliderMode.NONE) {
                        val valueLabel = when (activeSlider) {
                            CropSliderMode.H_TILT -> "H: ${if (hTiltDeg > 0) "+" else ""}${hTiltDeg.roundToInt()}°"
                            CropSliderMode.V_TILT -> "V: ${if (vTiltDeg > 0) "+" else ""}${vTiltDeg.roundToInt()}°"
                            CropSliderMode.ROTATE_360 -> "${freeRotDeg.roundToInt()}°"
                            CropSliderMode.NONE -> ""
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF13242E),
                            border = BorderStroke(1.dp, Color(0xFF2DD4BF).copy(alpha = 0.55f))
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    valueLabel,
                                    color = Color(0xFF2DD4BF),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.width(50.dp)
                                )
                                when (activeSlider) {
                                    CropSliderMode.H_TILT -> {
                                        Slider(
                                            value = hTiltDeg,
                                            onValueChange = { hTiltDeg = it; applyTransform(resetBox = false) },
                                            valueRange = -45f..45f,
                                            colors = SliderDefaults.colors(
                                                thumbColor = Color(0xFF2DD4BF),
                                                activeTrackColor = Color(0xFF0F766E),
                                                inactiveTrackColor = Color(0xFF284656)
                                            ),
                                            modifier = Modifier.weight(1f).height(28.dp)
                                        )
                                    }
                                    CropSliderMode.V_TILT -> {
                                        Slider(
                                            value = vTiltDeg,
                                            onValueChange = { vTiltDeg = it; applyTransform(resetBox = false) },
                                            valueRange = -45f..45f,
                                            colors = SliderDefaults.colors(
                                                thumbColor = Color(0xFF2DD4BF),
                                                activeTrackColor = Color(0xFF0F766E),
                                                inactiveTrackColor = Color(0xFF284656)
                                            ),
                                            modifier = Modifier.weight(1f).height(28.dp)
                                        )
                                    }
                                    CropSliderMode.ROTATE_360 -> {
                                        Slider(
                                            value = freeRotDeg,
                                            onValueChange = { freeRotDeg = it; applyTransform(resetBox = false) },
                                            valueRange = 0f..360f,
                                            colors = SliderDefaults.colors(
                                                thumbColor = Color(0xFFF59E0B),
                                                activeTrackColor = Color(0xFFF59E0B),
                                                inactiveTrackColor = Color(0xFF284656)
                                            ),
                                            modifier = Modifier.weight(1f).height(28.dp)
                                        )
                                    }
                                    CropSliderMode.NONE -> Unit
                                }
                                Surface(
                                    onClick = {
                                        when (activeSlider) {
                                            CropSliderMode.H_TILT -> hTiltDeg = 0f
                                            CropSliderMode.V_TILT -> vTiltDeg = 0f
                                            CropSliderMode.ROTATE_360 -> freeRotDeg = 0f
                                            CropSliderMode.NONE -> Unit
                                        }
                                        applyTransform(resetBox = false)
                                        EprintHaptics.tick(view)
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color(0xFF1A3A4A)
                                ) {
                                    Text("0°", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp))
                                }
                            }
                        }
                    }

                    // Slider Toggle Buttons (Horizontal | Vertical | 0-360° Rotate)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf(CropSliderMode.H_TILT, CropSliderMode.V_TILT, CropSliderMode.ROTATE_360).forEach { mode ->
                            val sel = activeSlider == mode
                            Surface(
                                onClick = {
                                    activeSlider = if (sel) CropSliderMode.NONE else mode
                                    EprintHaptics.tick(view)
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 6.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = when (mode) {
                                            CropSliderMode.H_TILT -> Icons.Default.SwapHoriz
                                            CropSliderMode.V_TILT -> Icons.Default.SwapVert
                                            else -> Icons.Default.Rotate90DegreesCw
                                        },
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(mode.label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    // Aspect Ratios (Free lights up teal automatically whenever a corner is dragged!)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        CropAspectOpt.entries.forEach { opt ->
                            val sel = aspect == opt
                            Surface(
                                onClick = { applyAspectRatio(opt); EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                    Text(opt.label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    // Rotate 90° L / R / Flip H / Flip V / Reset
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Surface(
                            onClick = { stepRotDeg = (stepRotDeg + 270) % 360; applyTransform(resetBox = true); EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) { Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) { Icon(Icons.Default.RotateLeft, "Left", tint = Color.White, modifier = Modifier.size(18.dp)) } }
                        Surface(
                            onClick = { stepRotDeg = (stepRotDeg + 90) % 360; applyTransform(resetBox = true); EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) { Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) { Icon(Icons.Default.RotateRight, "Right", tint = Color.White, modifier = Modifier.size(18.dp)) } }
                        Surface(
                            onClick = { flipH = !flipH; applyTransform(resetBox = true); EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (flipH) Color(0xFF0284C7) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (flipH) Color(0xFF7DD3FC) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) { Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) { Text("Flip H", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold) } }
                        Surface(
                            onClick = { flipV = !flipV; applyTransform(resetBox = true); EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (flipV) Color(0xFF0284C7) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (flipV) Color(0xFF7DD3FC) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) { Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) { Text("Flip V", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold) } }
                        Surface(
                            onClick = {
                                stepRotDeg = 0; freeRotDeg = 0f; hTiltDeg = 0f; vTiltDeg = 0f
                                flipH = false; flipV = false; aspect = CropAspectOpt.FREE
                                activeSlider = CropSliderMode.NONE
                                applyTransform(resetBox = true)
                                EprintHaptics.tick(view)
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) { Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) { Text("Reset", color = Color(0xFFCBD5E1), fontSize = 10.sp, fontWeight = FontWeight.Bold) } }
                    }
                },
                primaryContent = {
                    Surface(
                        onClick = { galleryPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF1A3A4A),
                        border = BorderStroke(1.dp, Color(0xFF284656)),
                        modifier = Modifier.size(36.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.PhotoLibrary, "New photo", tint = Color.White, modifier = Modifier.size(18.dp)) } }
                    Button(
                        onClick = { saveOutput() },
                        enabled = !isBusy,
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Save JPG", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Surface(
                        onClick = { if (!isBusy) shareOutput() },
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF1A3A4A),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.size(36.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Share, "Share", tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp)) } }
                }
            )
        }
    }
}
