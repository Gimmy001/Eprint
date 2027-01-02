package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.net.Uri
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
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import com.docusnap.studio.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun KbResizerScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var originalBmp by remember { mutableStateOf<Bitmap?>(null) }
    var originalBytes by remember { mutableLongStateOf(0L) }
    var compressed by remember { mutableStateOf<CompressedImageResult?>(null) }

    var targetKb by remember { mutableIntStateOf(50) }
    var prioritizeSharp by remember { mutableStateOf(true) }
    var format by remember { mutableStateOf(CompressFormatOpt.JPG) }
    var selectedDpi by remember { mutableIntStateOf(300) }
    var customWpx by remember { mutableStateOf<Int?>(null) }
    var customHpx by remember { mutableStateOf<Int?>(null) }

    var showOriginal by remember { mutableStateOf(false) }
    var showKbDialog by remember { mutableStateOf(false) }
    var showResizeDialog by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf("") }

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }

    // Automatically re-compress whenever user tweaks target KB, quality mode, format, DPI, or W×H!
    LaunchedEffect(originalBmp, targetKb, prioritizeSharp, format, selectedDpi, customWpx, customHpx) {
        val src = originalBmp ?: return@LaunchedEffect
        delay(60L)
        isBusy = true
        busyText = "Compressing to ${targetKb} KB..."
        val res = withContext(Dispatchers.Default) {
            KbResizerEngine.compressToTargetKb(
                src = src,
                targetKb = targetKb,
                prioritizeSharpQuality = prioritizeSharp,
                format = format,
                dpi = selectedDpi,
                customWpx = customWpx,
                customHpx = customHpx
            )
        }
        compressed = res
        isBusy = false
    }

    var sourceFileName by remember { mutableStateOf("Photo") }

    fun loadPickedUri(uri: Uri) {
        isBusy = true
        busyText = "Loading photo..."
        scope.launch(Dispatchers.IO) {
            try {
                val pickedName = PdfToolHelper.queryName(ctx, uri, "Photo")
                val sz = KbResizerEngine.queryUriSizeBytes(ctx, uri)
                val bmp = loadBitmap(ctx, uri, 2800)
                withContext(Dispatchers.Main) {
                    sourceFileName = pickedName
                    originalBmp = bmp
                    originalBytes = sz
                    compressed = null
                    customWpx = null
                    customHpx = null
                    zoom = 1f
                    pan = Offset.Zero
                    showOriginal = false
                    isBusy = false
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError("Cannot open image")
                }
            }
        }
    }

    val galleryPicker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) loadPickedUri(uri)
    }

    val cameraLauncher = rememberLauncherForActivityResult(TakePicture()) { ok ->
        val uri = cameraUri
        if (ok && uri != null) loadPickedUri(uri)
    }

    fun launchCamera() {
        try {
            val file = File(ctx.cacheDir, "kb_cam_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            cameraUri = uri
            cameraLauncher.launch(uri)
        } catch (_: Exception) {
            EprintNotifier.notifyError("Camera unavailable")
        }
    }

    fun saveResult() {
        val res = compressed ?: return
        isBusy = true
        busyText = "Saving to Gallery..."
        val outName = PdfToolHelper.buildCleanOutputName(sourceFileName, "Resized", res.format.ext, fallbackBase = "Photo")
        scope.launch(Dispatchers.IO) {
            try {
                val uri = KbResizerEngine.saveCompressedImage(ctx, res, outputName = outName)
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyImageSaved(savedUri = uri, mime = res.format.mime)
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

    BackHandler(onBack = onBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // ============================================================
        // TOP BAR
        // ============================================================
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
                Text(EprintLang.t("Photo Resizer & Compress", "फ़ोटो रीसाइज़र व कंप्रेस"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                val res = compressed
                if (originalBmp != null && res != null) {
                    Text(
                        "${res.width}×${res.height} px • Q${res.qualityUsed}% • ${res.dpi} DPI",
                        color = Color(0xFF2DD4BF),
                        fontSize = 10.sp
                    )
                }
            }
            if (originalBmp != null) {
                Button(
                    onClick = { saveResult() },
                    enabled = !isBusy && compressed != null,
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

        // ============================================================
        // PREVIEW WORKSPACE (Always-on 2-finger pinch-zoom & pan!)
        // ============================================================
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val orig = originalBmp
            val display = if (showOriginal) orig else (compressed?.previewBitmap ?: orig)
            if (orig == null || display == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(28.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .background(Brush.linearGradient(listOf(Color(0xFF06B6D4), Color(0xFF0F766E))), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.PhotoSizeSelectLarge, null, tint = Color.White, modifier = Modifier.size(40.dp))
                    }
                    Text(EprintLang.t("MB to KB HD Compressor", "MB से KB HD कंप्रेसर"), color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        EprintLang.t(
                            "Compress large photos (e.g. 7 MB → 50 KB) with multi-step sharp scaling & high JPEG quality — zero blocky squares, plus exact W×H & DPI.",
                            "बड़ी फ़ोटो (जैसे 7 MB → 50 KB) को साफ़ HD क्वालिटी में कंप्रेस करें — बिना धुंधले हुए, सटीक साइज़ व DPI के साथ।"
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
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(EprintLang.t("Add Gallery", "गैलरी से चुनें"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                        OutlinedButton(
                            onClick = { launchCamera() },
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF2DD4BF)),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp)
                        ) {
                            Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(EprintLang.t("Camera", "कैमरा"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
                }
            } else {
                val img = remember(display) { display.asImageBitmap() }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .pointerInput(orig) {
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
                                        val newZ = (zoom * z).coerceIn(1f, 8f)
                                        val cent = ev.calculateCentroid(useCurrent = true)
                                        val adj = (cent - Offset(vw / 2f, vh / 2f) - pan) * (1f - newZ / oldZ)
                                        zoom = newZ
                                        if (newZ <= 1.01f) {
                                            zoom = 1f
                                            pan = Offset.Zero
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
                    val fit = min(size.width / display.width.toFloat(), size.height / display.height.toFloat()) * 0.94f * zoom
                    val left = (size.width - display.width * fit) * 0.5f + pan.x
                    val top = (size.height - display.height * fit) * 0.5f + pan.y
                    withTransform({ translate(left, top); scale(fit, fit, Offset.Zero) }) {
                        drawImage(img, filterQuality = if (zoom > 1.3f) FilterQuality.Medium else FilterQuality.Low)
                    }
                }

                // Top-left Before / After compare toggle
                Surface(
                    onClick = { showOriginal = !showOriginal },
                    shape = RoundedCornerShape(999.dp),
                    color = if (showOriginal) Color(0xFFF59E0B) else Color(0xDD0A141A),
                    border = BorderStroke(1.dp, if (showOriginal) Color(0xFFFDE68A) else Color(0xFF2DD4BF)),
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                ) {
                    Text(
                        if (showOriginal) "Showing: ORIGINAL" else "Tap to Compare",
                        color = if (showOriginal) Color(0xFF1C1917) else Color(0xFF2DD4BF),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }

                // Top-right Zoom Reset badge when zoomed in
                if (zoom > 1.05f) {
                    Surface(
                        onClick = { zoom = 1f; pan = Offset.Zero },
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xDD0A141A),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                    ) {
                        Text(
                            "${String.format("%.1f", zoom)}× Reset",
                            color = Color(0xFF2DD4BF),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }

                // Bottom-center live size comparison pill
                val res = compressed
                if (res != null) {
                    val savedPct = if (originalBytes > res.sizeBytes && originalBytes > 0L) {
                        (((originalBytes - res.sizeBytes) * 100f) / originalBytes).roundToInt()
                    } else 0
                    val overTarget = res.sizeBytes > targetKb * 1024L
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xE60A141A),
                        border = BorderStroke(1.dp, if (overTarget) Color(0xFFF59E0B) else Color(0xFF10B981).copy(alpha = 0.8f)),
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                if (originalBytes > 0L) KbResizerEngine.formatSize(originalBytes) else "${orig.width}×${orig.height}",
                                color = Color(0xFF94A3B8),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text("→", color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            Text(
                                KbResizerEngine.formatSize(res.sizeBytes),
                                color = if (overTarget) Color(0xFFFBBF24) else Color(0xFF34D399),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            if (overTarget) {
                                Text("> ${targetKb}KB", color = Color(0xFFF87171), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            } else if (savedPct > 0) {
                                Text("(-$savedPct%)", color = Color(0xFFFDE68A), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            if (isBusy) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xEB0A1921),
                    border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp, color = Color(0xFF2DD4BF))
                        Text(busyText, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // ============================================================
        // BOTTOM CONTROLS
        // ============================================================
        if (originalBmp != null) {
            Surface(color = Color(0xFF101F27), border = BorderStroke(1.dp, Color(0xFF1E3745))) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    // Row 1: Target KB presets + Custom KB
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        KbResizerEngine.kbPresets.forEach { kb ->
                            val sel = targetKb == kb
                            Surface(
                                onClick = { targetKb = kb },
                                shape = RoundedCornerShape(9.dp),
                                color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                                border = BorderStroke(if (sel) 1.5.dp else 1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 7.dp)) {
                                    Text("${kb}KB", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                                }
                            }
                        }
                        val isCustomKb = targetKb !in KbResizerEngine.kbPresets
                        Surface(
                            onClick = { showKbDialog = true },
                            shape = RoundedCornerShape(9.dp),
                            color = if (isCustomKb) Color(0xFF2DD4BF) else Color(0xFF152A35),
                            border = BorderStroke(
                                if (isCustomKb) 1.5.dp else 1.dp,
                                if (isCustomKb) Color(0xFF99F6E4) else Color(0xFF284656)
                            ),
                            modifier = Modifier.weight(1.1f)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 7.dp)) {
                                Text(
                                    if (isCustomKb) "${targetKb}KB ✎" else "Custom",
                                    color = if (isCustomKb) Color(0xFF042F2E) else Color(0xFFCBD5E1),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    // Row 2: HD Sharp toggle + Format (JPG | WebP) + Exact W×H Resize + New Photo
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            onClick = { prioritizeSharp = !prioritizeSharp },
                            shape = RoundedCornerShape(9.dp),
                            color = if (prioritizeSharp) Color(0xFF0F766E) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (prioritizeSharp) Color(0xFF2DD4BF) else Color(0xFF284656))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = if (prioritizeSharp) Icons.Default.HighQuality else Icons.Default.AspectRatio,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    if (prioritizeSharp) "HD Sharp" else "Max Size",
                                    color = Color.White,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        CompressFormatOpt.entries.forEach { fmt ->
                            val sel = format == fmt
                            Surface(
                                onClick = { format = fmt },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Color(0xFF0284C7) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (sel) Color(0xFF7DD3FC) else Color(0xFF284656))
                            ) {
                                Text(
                                    fmt.label,
                                    color = Color.White,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                                )
                            }
                        }

                        Surface(
                            onClick = { showResizeDialog = true },
                            shape = RoundedCornerShape(8.dp),
                            color = if (customWpx != null) Color(0xFFF59E0B) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (customWpx != null) Color(0xFFFDE68A) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp)) {
                                Text(
                                    if (customWpx != null && customHpx != null) "${customWpx}×${customHpx}" else "W × H",
                                    color = if (customWpx != null) Color(0xFF1C1917) else Color(0xFFCBD5E1),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }

                        Surface(
                            onClick = { galleryPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656))
                        ) {
                            Box(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.PhotoLibrary, "Change photo", tint = Color.White, modifier = Modifier.size(15.dp))
                            }
                        }
                    }

                    // Row 3: DPI Metadata Tags (72 | 150 | 200 | 300 | 600)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("DPI", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                        KbResizerEngine.dpiOptions.forEach { d ->
                            val sel = selectedDpi == d
                            Surface(
                                onClick = { selectedDpi = d },
                                shape = RoundedCornerShape(7.dp),
                                color = if (sel) Color(0xFFF59E0B) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (sel) Color(0xFFFDE68A) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 5.dp)) {
                                    Text("$d", color = if (sel) Color(0xFF1C1917) else Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.ExtraBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Custom Target KB Dialog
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
                        label = { Text("Enter KB (5 – 5000)", color = Color(0xFF2DD4BF)) },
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
                                val parsed = kbTxt.toIntOrNull()?.coerceIn(5, 5000)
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

    // Exact W × H Pixel Resize Dialog
    if (showResizeDialog) {
        val orig = originalBmp
        var wTxt by remember { mutableStateOf((customWpx ?: orig?.width ?: 600).toString()) }
        var hTxt by remember { mutableStateOf((customHpx ?: orig?.height ?: 800).toString()) }
        Dialog(onDismissRequest = { showResizeDialog = false }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF13242E),
                border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Resize Dimensions (px)", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    Text("Set exact Width × Height in pixels without unwanted cropping.", color = Color(0xFF94A3B8), fontSize = 11.5.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = wTxt,
                            onValueChange = { wTxt = it.filter { ch -> ch.isDigit() }.take(4) },
                            label = { Text("Width px", color = Color(0xFF2DD4BF)) },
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
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = hTxt,
                            onValueChange = { hTxt = it.filter { ch -> ch.isDigit() }.take(4) },
                            label = { Text("Height px", color = Color(0xFF2DD4BF)) },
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
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                customWpx = null
                                customHpx = null
                                showResizeDialog = false
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Auto", color = Color(0xFFFCA5A5)) }
                        Button(
                            onClick = {
                                val wv = wTxt.toIntOrNull()?.coerceIn(16, 4000)
                                val hv = hTxt.toIntOrNull()?.coerceIn(16, 4000)
                                if (wv != null && hv != null) {
                                    customWpx = wv
                                    customHpx = hv
                                }
                                showResizeDialog = false
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) { Text("Set", fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }
    }
}
