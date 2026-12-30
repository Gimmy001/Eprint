package com.docusnap.studio.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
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
import androidx.compose.ui.geometry.Rect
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
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private enum class CropAspectOpt(val label: String, val ratio: Float?) {
    FREE("Free", null),
    SQ("1:1", 1f),
    FOUR_FIVE("4:5", 4f / 5f),
    THREE_FOUR("3:4", 3f / 4f),
    SIXTEEN_NINE("16:9", 16f / 9f),
    A4("A4", 210f / 297f)
}

private enum class CropDragHandle { NONE, TL, TR, BR, BL, MOVE }

private fun rotateFlipBitmap(src: Bitmap, rotationDeg: Int, flipH: Boolean, flipV: Boolean): Bitmap {
    val m = Matrix().apply {
        postRotate(rotationDeg.toFloat())
        postScale(if (flipH) -1f else 1f, if (flipV) -1f else 1f)
    }
    return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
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
            bmp.compress(Bitmap.CompressFormat.JPEG, 96, out)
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
    var rotDeg by remember { mutableIntStateOf(0) }
    var flipH by remember { mutableStateOf(false) }
    var flipV by remember { mutableStateOf(false) }
    var aspect by remember { mutableStateOf(CropAspectOpt.FREE) }

    // Normalized crop box [0..1] on workingBmp
    var cropL by remember { mutableFloatStateOf(0.06f) }
    var cropT by remember { mutableFloatStateOf(0.06f) }
    var cropR by remember { mutableFloatStateOf(0.94f) }
    var cropB by remember { mutableFloatStateOf(0.94f) }

    var drawerExpanded by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }

    fun applyTransform() {
        val src = baseBmp ?: return
        workingBmp = rotateFlipBitmap(src, rotDeg, flipH, flipV)
        cropL = 0.05f; cropT = 0.05f; cropR = 0.95f; cropB = 0.95f
    }

    fun applyAspectRatio(opt: CropAspectOpt) {
        aspect = opt
        val bmp = workingBmp ?: return
        val target = opt.ratio ?: return
        val imgRatio = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
        val normRatio = target / imgRatio // (cropR-cropL) / (cropB-cropT)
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
                val bmp = loadBitmap(ctx, uri, 2600)
                withContext(Dispatchers.Main) {
                    baseBmp = bmp
                    workingBmp = bmp
                    rotDeg = 0; flipH = false; flipV = false
                    aspect = CropAspectOpt.FREE
                    cropL = 0.06f; cropT = 0.06f; cropR = 0.94f; cropB = 0.94f
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { Toast.makeText(ctx, "Could not open image.", Toast.LENGTH_SHORT).show() }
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
            Toast.makeText(ctx, "Camera unavailable.", Toast.LENGTH_SHORT).show()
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
                outBmp.recycle()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintNotifier.notifyImageSaved(savedUri = uri, mime = "image/jpeg")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    Toast.makeText(ctx, "Could not save: ${e.message}", Toast.LENGTH_SHORT).show()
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
                file.outputStream().use { outBmp.compress(Bitmap.CompressFormat.JPEG, 96, it) }
                outBmp.recycle()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, file, "image/jpeg", "Share Cropped Photo")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    Toast.makeText(ctx, "Could not share: ${e.message}", Toast.LENGTH_SHORT).show()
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
                    Text("${outWpx}×${outHpx} px • ${aspect.label} • ${rotDeg}°", color = Color(0xFF2DD4BF), fontSize = 10.sp)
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
                    Text("Crop, Rotate & Flip Studio", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        "Drag the 4 crisp corner handles to crop freely or lock exact ratios (1:1, 4:5, 3:4, 16:9, A4), plus 90° rotate & flip.",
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
                                    nearest != null && (nearest.second - down.position).getDistance() < 64f -> nearest.first
                                    down.position.x in sx(cropL)..sx(cropR) && down.position.y in sy(cropT)..sy(cropB) -> CropDragHandle.MOVE
                                    else -> CropDragHandle.NONE
                                }
                                if (handle == CropDragHandle.NONE) return@awaitEachGesture

                                val minFrac = 0.08f
                                do {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.pressed } ?: break
                                    val dx = (ch.position.x - ch.previousPosition.x) / dw
                                    val dy = (ch.position.y - ch.previousPosition.y) / dh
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
                        dstSize = IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1))
                    )

                    val cl = imgL + cropL * dw
                    val ct = imgT + cropT * dh
                    val cr = imgL + cropR * dw
                    val cb = imgT + cropB * dh

                    // Dimmed mask outside crop box
                    val dim = Color(0x99000000)
                    drawRect(dim, Offset(imgL, imgT), Size(dw, (ct - imgT).coerceAtLeast(0f)))
                    drawRect(dim, Offset(imgL, cb), Size(dw, (imgT + dh - cb).coerceAtLeast(0f)))
                    drawRect(dim, Offset(imgL, ct), Size((cl - imgL).coerceAtLeast(0f), (cb - ct).coerceAtLeast(0f)))
                    drawRect(dim, Offset(cr, ct), Size((imgL + dw - cr).coerceAtLeast(0f), (cb - ct).coerceAtLeast(0f)))

                    // Rule-of-thirds grid lines
                    val gridCol = Color.White.copy(alpha = 0.45f)
                    for (i in 1..2) {
                        val gx = cl + (cr - cl) * (i / 3f)
                        val gy = ct + (cb - ct) * (i / 3f)
                        drawLine(gridCol, Offset(gx, ct), Offset(gx, cb), strokeWidth = 1f)
                        drawLine(gridCol, Offset(cl, gy), Offset(cr, gy), strokeWidth = 1f)
                    }

                    // Crop box outline
                    drawRect(Color(0xFF2DD4BF), Offset(cl, ct), Size(cr - cl, cb - ct), style = Stroke(2.4f))

                    // Bold corner grab handles
                    val handleLen = 22f
                    val hw = 6f
                    val hc = Color.White
                    // TL
                    drawLine(hc, Offset(cl, ct), Offset(cl + handleLen, ct), strokeWidth = hw)
                    drawLine(hc, Offset(cl, ct), Offset(cl, ct + handleLen), strokeWidth = hw)
                    // TR
                    drawLine(hc, Offset(cr, ct), Offset(cr - handleLen, ct), strokeWidth = hw)
                    drawLine(hc, Offset(cr, ct), Offset(cr, ct + handleLen), strokeWidth = hw)
                    // BR
                    drawLine(hc, Offset(cr, cb), Offset(cr - handleLen, cb), strokeWidth = hw)
                    drawLine(hc, Offset(cr, cb), Offset(cr, cb - handleLen), strokeWidth = hw)
                    // BL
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
                drawerLabel = "${aspect.label} • ${rotDeg}° • ${if (flipH || flipV) "Flipped" else "Normal"}",
                expandedContent = {
                    // Aspect Ratios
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
                    // Rotate L / R / Flip H / Flip V / Reset
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Surface(
                            onClick = { rotDeg = (rotDeg + 270) % 360; applyTransform(); EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) { Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) { Icon(Icons.Default.RotateLeft, "Left", tint = Color.White, modifier = Modifier.size(18.dp)) } }
                        Surface(
                            onClick = { rotDeg = (rotDeg + 90) % 360; applyTransform(); EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) { Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) { Icon(Icons.Default.RotateRight, "Right", tint = Color.White, modifier = Modifier.size(18.dp)) } }
                        Surface(
                            onClick = { flipH = !flipH; applyTransform(); EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (flipH) Color(0xFF0284C7) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (flipH) Color(0xFF7DD3FC) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) { Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) { Text("Flip H", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold) } }
                        Surface(
                            onClick = { flipV = !flipV; applyTransform(); EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (flipV) Color(0xFF0284C7) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (flipV) Color(0xFF7DD3FC) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) { Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) { Text("Flip V", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold) } }
                        Surface(
                            onClick = { rotDeg = 0; flipH = false; flipV = false; aspect = CropAspectOpt.FREE; applyTransform(); EprintHaptics.tick(view) },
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
