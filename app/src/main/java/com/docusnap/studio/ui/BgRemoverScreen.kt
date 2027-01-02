package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.docusnap.studio.core.BgRemoverEngine
import com.docusnap.studio.core.loadBitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

private enum class BgMode(val label: String, val icon: ImageVector) {
    AI_AUTO("AI Auto", Icons.Default.AutoAwesome),
    AUTO_COLOR("Auto Color", Icons.Default.Colorize),
    MAGIC("Magic", Icons.Default.AutoFixHigh),
    MANUAL("Manual", Icons.Default.CleaningServices),
    REPAIR("Repair", Icons.Default.Healing),
    ZOOM("Zoom", Icons.Default.ZoomIn)
}

private data class BackdropSwatch(
    val label: String,
    val color: Color?,
    val androidColor: Int?
)

private val backdropSwatches = listOf(
    BackdropSwatch("PNG", null, null),
    BackdropSwatch("White", Color.White, AndroidColor.WHITE),
    BackdropSwatch("Sky", Color(0xFF0EA5E9), AndroidColor.rgb(14, 165, 233)),
    BackdropSwatch("Blue", Color(0xFF1D4ED8), AndroidColor.rgb(29, 78, 216)),
    BackdropSwatch("Red", Color(0xFFDC2626), AndroidColor.rgb(220, 38, 38)),
    BackdropSwatch("Teal", Color(0xFF0F766E), AndroidColor.rgb(15, 118, 110)),
    BackdropSwatch("Black", Color(0xFF0A0A0A), AndroidColor.rgb(10, 10, 10))
)

@Composable
fun BgRemoverScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var originalBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var sourceFileName by remember { mutableStateOf("Photo") }
    var workingBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var renderVersion by remember { mutableIntStateOf(0) }

    val undoStack = remember { mutableStateListOf<ByteArray>() }
    val redoStack = remember { mutableStateListOf<ByteArray>() }

    // Step 1 = Editor, Step 2 = Smooth Edge (0..5) + Save
    var isSmoothStep by remember { mutableStateOf(false) }
    var smoothBaseSnapshot by remember { mutableStateOf<Bitmap?>(null) }
    var smoothPreviewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var smoothLevel by remember { mutableIntStateOf(1) }

    var mode by remember { mutableStateOf(BgMode.MAGIC) }
    var selectedBackdrop by remember { mutableStateOf(backdropSwatches.first()) }
    var showBackdropRow by remember { mutableStateOf(false) }
    var isComparing by remember { mutableStateOf(false) }
    var isProcessing by remember { mutableStateOf(false) }
    var processingLabel by remember { mutableStateOf("") }

    // Clean, intuitive tool settings
    var cursorOffsetDp by remember { mutableFloatStateOf(44f) }
    var manualSizePx by remember { mutableFloatStateOf(38f) }
    var softBrush by remember { mutableStateOf(true) }
    var magicSizePx by remember { mutableFloatStateOf(64f) }
    var magicThreshold by remember { mutableFloatStateOf(30f) }
    var autoThreshold by remember { mutableFloatStateOf(28f) }

    // Shared transform state (always centered at 1.0x, up to 30x zoom!)
    var scale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var smoothScale by remember { mutableFloatStateOf(1f) }
    var smoothPan by remember { mutableStateOf(Offset.Zero) }

    var touchAnchor by remember { mutableStateOf<Offset?>(null) }
    var targetRingPos by remember { mutableStateOf<Offset?>(null) }

    BackHandler {
        if (isSmoothStep) {
            isSmoothStep = false
        } else {
            onBack()
        }
    }

    fun pushUndoAsync(snap: Bitmap) {
        scope.launch(Dispatchers.Default) {
            val bytes = BgRemoverEngine.compressSnapshot(snap)
            snap.recycle()
            withContext(Dispatchers.Main) {
                undoStack.add(bytes)
                if (undoStack.size > 16) undoStack.removeAt(0)
                redoStack.clear()
            }
        }
    }

    fun runOptionalAiCutout() {
        val orig = originalBitmap ?: return
        val work = workingBitmap ?: return
        if (isProcessing) return
        isProcessing = true
        processingLabel = "Removing background with AI..."
        val snap = work.copy(Bitmap.Config.ARGB_8888, false)
        val options = SubjectSegmenterOptions.Builder()
            .enableForegroundConfidenceMask()
            .build()
        val segmenter = SubjectSegmentation.getClient(options)
        segmenter.process(InputImage.fromBitmap(orig, 0))
            .addOnSuccessListener { result ->
                scope.launch(Dispatchers.Default) {
                    val buf = result.foregroundConfidenceMask
                    if (buf != null) {
                        val mask = BgRemoverEngine.extractConfidenceArray(buf, orig.width, orig.height)
                        val layer = BgRemoverEngine.buildCleanSubjectLayer(orig, mask)
                        pushUndoAsync(snap)
                        BgRemoverEngine.applySubjectCutout(work, layer)
                        layer.recycle()
                        withContext(Dispatchers.Main) {
                            renderVersion++
                            isProcessing = false
                            // Immediately unlock editing in Magic mode so user can refine freely
                            mode = BgMode.MAGIC
                            EprintNotifier.notifyInfo("AI cutout done")
                        }
                    } else {
                        snap.recycle()
                        withContext(Dispatchers.Main) {
                            EprintNotifier.notifyError("No subject found")
                            isProcessing = false
                        }
                    }
                    segmenter.close()
                }
            }
            .addOnFailureListener {
                snap.recycle()
                EprintNotifier.notifyError("AI model offline")
                isProcessing = false
                segmenter.close()
            }
    }

    fun openSmoothEdgeStep() {
        val work = workingBitmap ?: return
        val base = work.copy(Bitmap.Config.ARGB_8888, false).apply { setHasAlpha(true) }
        smoothBaseSnapshot = base
        smoothPreviewBitmap = null
        smoothLevel = 1
        smoothScale = 1f
        smoothPan = Offset.Zero
        isSmoothStep = true
        isProcessing = true
        processingLabel = "Smoothing edge..."
        scope.launch(Dispatchers.Default) {
            val preview = BgRemoverEngine.smoothEdgeNonDestructive(base, 1)
            withContext(Dispatchers.Main) {
                if (smoothBaseSnapshot === base) {
                    smoothPreviewBitmap = preview
                } else {
                    preview.recycle()
                }
                isProcessing = false
            }
        }
    }

    fun selectSmoothLevel(level: Int) {
        val base = smoothBaseSnapshot ?: return
        smoothLevel = level
        isProcessing = true
        processingLabel = if (level == 0) "Original edge..." else "Smooth level $level..."
        scope.launch(Dispatchers.Default) {
            val preview = BgRemoverEngine.smoothEdgeNonDestructive(base, level)
            withContext(Dispatchers.Main) {
                smoothPreviewBitmap = preview
                isProcessing = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) {
            isProcessing = true
            processingLabel = "Loading photo..."
            scope.launch(Dispatchers.IO) {
                try {
                    val pickedName = PdfToolHelper.queryName(ctx, uri, "Photo")
                    val decoded = loadBitmap(ctx, uri, 1600)
                    val orig = BgRemoverEngine.prepareOriginal(decoded, 1600)
                    val work = BgRemoverEngine.createWorkingCopy(orig)
                    withContext(Dispatchers.Main) {
                        sourceFileName = pickedName
                        originalBitmap = orig
                        workingBitmap = work
                        undoStack.clear()
                        redoStack.clear()
                        isSmoothStep = false
                        smoothBaseSnapshot = null
                        smoothPreviewBitmap = null
                        scale = 1f
                        panOffset = Offset.Zero
                        mode = BgMode.MAGIC
                        renderVersion++
                        isProcessing = false
                    }
                } catch (_: OutOfMemoryError) {
                    System.gc()
                    withContext(Dispatchers.Main) {
                        EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                        isProcessing = false
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        EprintNotifier.notifyError(EprintLang.t("Cannot open image", "फ़ोटो खुल नहीं सकी"))
                        isProcessing = false
                    }
                }
            }
        }
    }

    fun saveFinalResult() {
        val bmp = smoothPreviewBitmap ?: workingBitmap ?: return
        isProcessing = true
        processingLabel = if (selectedBackdrop.androidColor == null) "Saving transparent PNG..." else "Saving HD JPG..."
        val bgCol = selectedBackdrop.androidColor
        val mime = if (bgCol == null) "image/png" else "image/jpeg"
        val ext = if (bgCol == null) "png" else "jpg"
        val outName = PdfToolHelper.buildCleanOutputName(sourceFileName, "NoBG", ext, fallbackBase = "Photo")
        scope.launch(Dispatchers.IO) {
            try {
                val uri = BgRemoverEngine.saveCutoutToGallery(ctx, bmp, bgCol, outName)
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    EprintNotifier.notifyImageSaved(savedUri = uri, mime = mime)
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    EprintNotifier.notifyError(EprintLang.t("Save failed", "सेव नहीं हुआ"))
                }
            }
        }
    }

    val cursorOffsetPx = with(density) { cursorOffsetDp.dp.toPx() }
    val checkerCellPx = with(density) { 12.dp.toPx() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // ============================================================
        // TOP BAR (Minimal & Clean — Cursor Offset Slider right on top!)
        // ============================================================
        if (isSmoothStep) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        onClick = { isSmoothStep = false },
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF142631),
                        border = BorderStroke(1.dp, Color(0xFF254454))
                    ) {
                        Box(Modifier.padding(8.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }
                    Column {
                        Text("Smooth Edge", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            if (smoothLevel == 0) "Level 0 • Original edge" else "Level $smoothLevel • Non-destructive",
                            color = Color(0xFF2DD4BF),
                            fontSize = 10.5.sp
                        )
                    }
                }
                Button(
                    onClick = { saveFinalResult() },
                    enabled = !isProcessing,
                    shape = RoundedCornerShape(11.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.Save, null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (selectedBackdrop.androidColor == null) "Save PNG" else "Save JPG",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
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

                if (workingBitmap == null) {
                    Text(
                        EprintLang.t("Pro BG Eraser", "प्रो BG इरेज़र"),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    // Cursor Offset Slider directly in top bar — works across ALL edit tools!
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Slider(
                            value = cursorOffsetDp,
                            onValueChange = { cursorOffsetDp = it },
                            valueRange = 0f..90f,
                            modifier = Modifier.height(22.dp),
                            colors = SliderDefaults.colors(
                                thumbColor = Color(0xFF2DD4BF),
                                activeTrackColor = Color(0xFF2DD4BF),
                                inactiveTrackColor = Color(0xFF254454)
                            )
                        )
                        Text(
                            "Cursor Offset • ${cursorOffsetDp.roundToInt()}dp",
                            color = Color(0xFFCBD5E1),
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }

                    // Reset
                    Surface(
                        onClick = {
                            val orig = originalBitmap ?: return@Surface
                            val cur = workingBitmap ?: return@Surface
                            pushUndoAsync(cur.copy(Bitmap.Config.ARGB_8888, false))
                            workingBitmap = BgRemoverEngine.createWorkingCopy(orig)
                            scale = 1f
                            panOffset = Offset.Zero
                            renderVersion++
                        },
                        enabled = !isProcessing,
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF142631),
                        border = BorderStroke(1.dp, Color(0xFF254454))
                    ) {
                        Box(Modifier.padding(8.dp)) {
                            Icon(Icons.Default.RestartAlt, "Reset", tint = Color(0xFFFCA5A5), modifier = Modifier.size(18.dp))
                        }
                    }

                    // Done -> Opens Step 2 Smooth Edge (0..5)
                    Button(
                        onClick = { openSmoothEdgeStep() },
                        enabled = !isProcessing,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Done", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                    }
                }
            }
        }

        // ============================================================
        // FULL-HEIGHT CANVAS AREA (NO corner loupe blocking view!)
        // ============================================================
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val work = workingBitmap
            val orig = originalBitmap
            if (work == null || orig == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(28.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .background(
                                Brush.linearGradient(listOf(Color(0xFF0F766E), Color(0xFF06B6D4))),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.AutoFixHigh, null, tint = Color.White, modifier = Modifier.size(40.dp))
                    }
                    Text(EprintLang.t("Pro BG Eraser", "प्रो BG इरेज़र"), color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        EprintLang.t(
                            "Pick any portrait or product photo. Edit freely with Auto Color, edge-smart Magic, smooth Manual, Repair, optional 1-tap AI Auto, and final Smooth Edge (0–5).",
                            "कोई भी फ़ोटो चुनें। ऑटो कलर, मैजिक, स्मूद मैनुअल, रिपेयर, 1-टैप AI ऑटो और स्मूद एज (0–5) से बैकग्राउंड हटाएँ।"
                        ),
                        color = Color(0xFF94A3B8),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 26.dp, vertical = 14.dp)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(EprintLang.t("Add Gallery", "गैलरी से चुनें"), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
            } else if (isSmoothStep) {
                // Step 2: Live Non-Destructive Smooth Edge Preview (with Pinch-Zoom up to 20x!)
                val preview = smoothPreviewBitmap ?: work
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(preview) {
                            var lastTapTime = 0L
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val viewW = size.width.toFloat()
                                val viewH = size.height.toFloat()
                                val fitScale = min(viewW / preview.width.toFloat(), viewH / preview.height.toFloat())
                                var moved = false
                                do {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.size >= 2) {
                                        moved = true
                                        val zoomD = event.calculateZoom()
                                        val panD = event.calculatePan()
                                        val oldS = smoothScale
                                        val newS = (smoothScale * zoomD).coerceIn(1f, 20f)
                                        smoothScale = newS
                                        if (newS <= 1.01f) {
                                            smoothScale = 1f
                                            smoothPan = Offset.Zero
                                        } else {
                                            val centroid = event.calculateCentroid(useCurrent = true)
                                            val adj = (centroid - Offset(viewW / 2f, viewH / 2f) - smoothPan) * (1f - newS / oldS)
                                            val maxX = (preview.width * fitScale * newS - viewW).coerceAtLeast(0f) * 0.5f + viewW * 0.35f
                                            val maxY = (preview.height * fitScale * newS - viewH).coerceAtLeast(0f) * 0.5f + viewH * 0.35f
                                            smoothPan = Offset(
                                                (smoothPan.x + panD.x + adj.x).coerceIn(-maxX, maxX),
                                                (smoothPan.y + panD.y + adj.y).coerceIn(-maxY, maxY)
                                            )
                                        }
                                        event.changes.forEach { it.consume() }
                                    } else if (pressed.size == 1 && smoothScale > 1.01f) {
                                        val ch = pressed.first()
                                        val d = ch.position - ch.previousPosition
                                        if (d.getDistance() > 2f) {
                                            moved = true
                                            val maxX = (preview.width * fitScale * smoothScale - viewW).coerceAtLeast(0f) * 0.5f + viewW * 0.35f
                                            val maxY = (preview.height * fitScale * smoothScale - viewH).coerceAtLeast(0f) * 0.5f + viewH * 0.35f
                                            smoothPan = Offset(
                                                (smoothPan.x + d.x).coerceIn(-maxX, maxX),
                                                (smoothPan.y + d.y).coerceIn(-maxY, maxY)
                                            )
                                            ch.consume()
                                        }
                                    }
                                } while (event.changes.any { it.pressed })

                                if (!moved) {
                                    val now = System.currentTimeMillis()
                                    if (now - lastTapTime < 280L) {
                                        if (smoothScale > 1.2f) {
                                            smoothScale = 1f
                                            smoothPan = Offset.Zero
                                        } else {
                                            smoothScale = 3f
                                            smoothPan = Offset.Zero
                                        }
                                        lastTapTime = 0L
                                    } else {
                                        lastTapTime = now
                                    }
                                    down.consume()
                                }
                            }
                        }
                ) {
                    drawBackdrop(selectedBackdrop.color, checkerCellPx)
                    val fitScale = min(size.width / preview.width.toFloat(), size.height / preview.height.toFloat())
                    val effScale = fitScale * smoothScale
                    val drawnW = preview.width * effScale
                    val drawnH = preview.height * effScale
                    val left = (size.width - drawnW) / 2f + smoothPan.x
                    val top = (size.height - drawnH) / 2f + smoothPan.y
                    val img = (if (isComparing) orig else preview).asImageBitmap()
                    drawImage(
                        image = img,
                        dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                        dstSize = IntSize(drawnW.roundToInt().coerceAtLeast(1), drawnH.roundToInt().coerceAtLeast(1)),
                        filterQuality = FilterQuality.Low
                    )
                }

                // Compare pill on Step 2
                ComparePill(
                    isComparing = isComparing,
                    onComparingChange = { isComparing = it },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp)
                )
            } else {
                // Step 1: Zero-lag Editor Canvas (1x..30x Zoom, NO AI lock, NO corner loupe!)
                var lastZoomTapTime by remember { mutableLongStateOf(0L) }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(
                            work, orig, mode,
                            manualSizePx, softBrush,
                            magicSizePx, magicThreshold,
                            autoThreshold, cursorOffsetPx
                        ) {
                            awaitEachGesture {
                                val firstDown = awaitFirstDown(requireUnconsumed = false)
                                val viewW = size.width.toFloat()
                                val viewH = size.height.toFloat()
                                val fitScale = min(viewW / work.width.toFloat(), viewH / work.height.toFloat())

                                fun screenToBitmap(pt: Offset): Offset {
                                    val effScale = (fitScale * scale).coerceAtLeast(0.05f)
                                    val left = (viewW - work.width * effScale) / 2f + panOffset.x
                                    val top = (viewH - work.height * effScale) / 2f + panOffset.y
                                    return Offset((pt.x - left) / effScale, (pt.y - top) / effScale)
                                }

                                fun clampPan(raw: Offset, s: Float): Offset {
                                    if (s <= 1.01f) return Offset.Zero
                                    val maxX = (work.width * fitScale * s - viewW).coerceAtLeast(0f) * 0.5f + viewW * 0.42f
                                    val maxY = (work.height * fitScale * s - viewH).coerceAtLeast(0f) * 0.5f + viewH * 0.42f
                                    return Offset(raw.x.coerceIn(-maxX, maxX), raw.y.coerceIn(-maxY, maxY))
                                }

                                val effScaleNow = (fitScale * scale).coerceAtLeast(0.05f)
                                val softFrac = if (softBrush) 0.22f else 0f
                                val manualBmpDiam = (manualSizePx / effScaleNow).coerceIn(1f, 300f)
                                val magicBmpRad = ((magicSizePx * 0.5f) / effScaleNow).coerceIn(4f, 120f)
                                val activePaint = when (mode) {
                                    BgMode.MANUAL -> BgRemoverEngine.buildErasePaint(manualBmpDiam, softFrac)
                                    BgMode.REPAIR -> BgRemoverEngine.buildRepairPaint(orig, manualBmpDiam, softFrac)
                                    else -> null
                                }

                                var pendingUndo: Bitmap? = null
                                var didPinch = false
                                var didEdit = false
                                var didMoveZoom = false

                                val startTouch = firstDown.position
                                val useOffset = mode != BgMode.ZOOM && mode != BgMode.AI_AUTO
                                val startTarget = if (useOffset) Offset(startTouch.x, startTouch.y - cursorOffsetPx) else startTouch
                                var lastBmp = screenToBitmap(startTarget)

                                if (useOffset) {
                                    touchAnchor = startTouch
                                    targetRingPos = startTarget
                                }

                                if (mode == BgMode.MANUAL || mode == BgMode.REPAIR || mode == BgMode.MAGIC) {
                                    pendingUndo = work.copy(Bitmap.Config.ARGB_8888, false)
                                }

                                do {
                                    val event = awaitPointerEvent()
                                    val pressed: List<PointerInputChange> = event.changes.filter { it.pressed }
                                    if (pressed.size >= 2) {
                                        didPinch = true
                                        touchAnchor = null
                                        targetRingPos = null
                                        val zoomD = event.calculateZoom()
                                        val panD = event.calculatePan()
                                        val oldS = scale
                                        val newS = (scale * zoomD).coerceIn(1f, 30f)
                                        val centroid = event.calculateCentroid(useCurrent = true)
                                        scale = newS
                                        if (newS <= 1.01f) {
                                            scale = 1f
                                            panOffset = Offset.Zero
                                        } else {
                                            val adj = (centroid - Offset(viewW / 2f, viewH / 2f) - panOffset) * (1f - newS / oldS)
                                            panOffset = clampPan(panOffset + panD + adj, newS)
                                        }
                                        event.changes.forEach { it.consume() }
                                    } else if (pressed.size == 1 && !didPinch) {
                                        val ch = pressed.first()
                                        val curTouch = ch.position
                                        if (mode == BgMode.ZOOM) {
                                            val d = curTouch - ch.previousPosition
                                            if (d.getDistance() > 1.5f) {
                                                didMoveZoom = true
                                                panOffset = clampPan(panOffset + d, scale)
                                            }
                                            ch.consume()
                                        } else if (useOffset) {
                                            val curTarget = Offset(curTouch.x, curTouch.y - cursorOffsetPx)
                                            val curBmp = screenToBitmap(curTarget)
                                            touchAnchor = curTouch
                                            targetRingPos = curTarget

                                            val movedEnough = (curTouch - startTouch).getDistance() > 3f || didEdit
                                            if (movedEnough) {
                                                when (mode) {
                                                    BgMode.MANUAL, BgMode.REPAIR -> {
                                                        activePaint?.let { p ->
                                                            BgRemoverEngine.drawSegment(work, lastBmp.x, lastBmp.y, curBmp.x, curBmp.y, p)
                                                            didEdit = true
                                                            renderVersion++
                                                        }
                                                    }
                                                    BgMode.MAGIC -> {
                                                        if (BgRemoverEngine.magicEraseAlongLine(work, lastBmp.x, lastBmp.y, curBmp.x, curBmp.y, magicBmpRad, magicThreshold)) {
                                                            didEdit = true
                                                            renderVersion++
                                                        }
                                                    }
                                                    else -> Unit
                                                }
                                            }
                                            lastBmp = curBmp
                                            ch.consume()
                                        }
                                    }
                                } while (event.changes.any { it.pressed })

                                // Handle single-finger tap without drag (never fires when user pinched!)
                                if (!didPinch && !didEdit) {
                                    when (mode) {
                                        BgMode.MANUAL, BgMode.REPAIR -> {
                                            activePaint?.let { p ->
                                                BgRemoverEngine.drawSegment(work, lastBmp.x, lastBmp.y, lastBmp.x, lastBmp.y, p)
                                                didEdit = true
                                                renderVersion++
                                            }
                                        }
                                        BgMode.MAGIC -> {
                                            if (BgRemoverEngine.magicEraseAlongLine(work, lastBmp.x, lastBmp.y, lastBmp.x, lastBmp.y, magicBmpRad, magicThreshold)) {
                                                didEdit = true
                                                renderVersion++
                                            }
                                        }
                                        else -> Unit
                                    }
                                }

                                // Commit undo snapshot only when real pixels changed
                                if (pendingUndo != null) {
                                    if (didEdit) pushUndoAsync(pendingUndo) else pendingUndo.recycle()
                                }

                                // Auto Color: lift finger at aimed red crosshair -> AI-free 8-way BFS flood-fill!
                                if (!didPinch && mode == BgMode.AUTO_COLOR) {
                                    val bx = lastBmp.x.roundToInt()
                                    val by = lastBmp.y.roundToInt()
                                    if (bx in 0 until work.width && by in 0 until work.height) {
                                        isProcessing = true
                                        processingLabel = "Erasing similar color..."
                                        val thr = autoThreshold
                                        val uSnap = work.copy(Bitmap.Config.ARGB_8888, false)
                                        scope.launch(Dispatchers.Default) {
                                            val erased = BgRemoverEngine.autoColorFloodFillErase(work, bx, by, thr)
                                            withContext(Dispatchers.Main) {
                                                if (erased > 0) pushUndoAsync(uSnap) else uSnap.recycle()
                                                renderVersion++
                                                isProcessing = false
                                            }
                                        }
                                    }
                                }

                                // Double-tap in Zoom mode toggles 1.0x <-> 3.0x
                                if (mode == BgMode.ZOOM && !didPinch && !didMoveZoom) {
                                    val now = System.currentTimeMillis()
                                    if (now - lastZoomTapTime < 280L) {
                                        if (scale > 1.25f) {
                                            scale = 1f
                                            panOffset = Offset.Zero
                                        } else {
                                            scale = 3.5f
                                            panOffset = Offset.Zero
                                        }
                                        lastZoomTapTime = 0L
                                    } else {
                                        lastZoomTapTime = now
                                    }
                                }

                                touchAnchor = null
                                targetRingPos = null
                            }
                        }
                ) {
                    drawBackdrop(selectedBackdrop.color, checkerCellPx)

                    val fitScale = min(size.width / work.width.toFloat(), size.height / work.height.toFloat())
                    val effScale = fitScale * scale
                    val drawnW = work.width * effScale
                    val drawnH = work.height * effScale
                    val left = (size.width - drawnW) / 2f + panOffset.x
                    val top = (size.height - drawnH) / 2f + panOffset.y

                    val activeImg = (if (isComparing) orig else work).asImageBitmap()
                    if (renderVersion >= 0) {
                        drawImage(
                            image = activeImg,
                            dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                            dstSize = IntSize(drawnW.roundToInt().coerceAtLeast(1), drawnH.roundToInt().coerceAtLeast(1)),
                            filterQuality = FilterQuality.Low
                        )
                    }

                    // Clean cursor ring (NO corner magnifier loupe!)
                    val anchor = touchAnchor
                    val ring = targetRingPos
                    if (anchor != null && ring != null) {
                        if (cursorOffsetPx > 2f) {
                            drawLine(
                                color = Color(0xFFEF4444).copy(alpha = 0.72f),
                                start = anchor,
                                end = ring,
                                strokeWidth = 1.6.dp.toPx()
                            )
                            drawCircle(Color.White, 6.5.dp.toPx(), anchor)
                            drawCircle(Color(0xFFEF4444), 4.dp.toPx(), anchor)
                        }

                        when (mode) {
                            BgMode.MAGIC -> {
                                val outerR = (magicSizePx * 0.5f).coerceAtLeast(10f)
                                val innerR = (outerR * 0.34f).coerceIn(5.dp.toPx(), 16.dp.toPx())
                                // Outer Expectant Magic radius ring
                                drawCircle(Color.Black.copy(alpha = 0.45f), outerR + 1.5f, ring, style = Stroke(2.2.dp.toPx()))
                                drawCircle(Color.White.copy(alpha = 0.92f), outerR, ring, style = Stroke(1.4.dp.toPx()))
                                // Inner sample ring + center red dot
                                drawCircle(Color.White, innerR + 1f, ring, style = Stroke(2.dp.toPx()))
                                drawCircle(Color(0xFFEF4444), innerR, ring, style = Stroke(1.6.dp.toPx()))
                                drawCircle(Color.White, 4.dp.toPx(), ring)
                                drawCircle(Color(0xFFEF4444), 2.5.dp.toPx(), ring)
                            }
                            BgMode.AUTO_COLOR -> {
                                val cr = 22.dp.toPx()
                                drawCircle(Color.White.copy(alpha = 0.85f), cr + 1.5f, ring, style = Stroke(2.6.dp.toPx()))
                                drawCircle(Color(0xFFEF4444), cr, ring, style = Stroke(2.dp.toPx()))
                                drawLine(Color(0xFFEF4444), ring - Offset(cr, 0f), ring + Offset(cr, 0f), 1.6.dp.toPx())
                                drawLine(Color(0xFFEF4444), ring - Offset(0f, cr), ring + Offset(0f, cr), 1.6.dp.toPx())
                                drawCircle(Color.White, 3.5.dp.toPx(), ring)
                                drawCircle(Color(0xFFEF4444), 2.dp.toPx(), ring)
                            }
                            BgMode.MANUAL, BgMode.REPAIR -> {
                                val r = (manualSizePx * 0.5f).coerceAtLeast(4f)
                                val ringColor = if (mode == BgMode.REPAIR) Color(0xFF10B981) else Color(0xFFEF4444)
                                drawCircle(Color.White.copy(alpha = 0.9f), r + 1.5f, ring, style = Stroke(2.dp.toPx()))
                                drawCircle(ringColor, r, ring, style = Stroke(2.dp.toPx()))
                            }
                            else -> Unit
                        }
                    }
                }

                // Subtle zoom indicator top-right while zoomed
                if (scale > 1.05f) {
                    Surface(
                        onClick = { scale = 1f; panOffset = Offset.Zero },
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xCC0A141A),
                        border = BorderStroke(1.dp, Color(0xFF335566)),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                    ) {
                        Text(
                            "${String.format("%.1f", scale)}×",
                            color = Color(0xFF2DD4BF),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                // Floating Hold-to-Compare button (only visible when not actively dragging)
                if (touchAnchor == null) {
                    ComparePill(
                        isComparing = isComparing,
                        onComparingChange = { isComparing = it },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(10.dp)
                    )
                }
            }

            if (isProcessing) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xE80A1921),
                    border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp, color = Color(0xFF2DD4BF))
                        Text(processingLabel, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // ============================================================
        // COMPACT BOTTOM CONTROLS
        // ============================================================
        if (workingBitmap != null) {
            Surface(
                color = Color(0xFF101F27),
                border = BorderStroke(1.dp, Color(0xFF1E3745))
            ) {
                if (isSmoothStep) {
                    // STEP 2: Smooth Edge (0..5) + Backdrop Check
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        BackdropSwatchRow(selectedBackdrop) { selectedBackdrop = it }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Text(
                                "Smooth",
                                color = Color(0xFFCBD5E1),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(end = 2.dp)
                            )
                            (0..5).forEach { lvl ->
                                val active = smoothLevel == lvl
                                Surface(
                                    onClick = { if (!isProcessing) selectSmoothLevel(lvl) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (active) Color(0xFF2DD4BF) else Color(0xFF182F3B),
                                    border = BorderStroke(1.dp, if (active) Color(0xFF5EEAD4) else Color(0xFF2C4D5F)),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(42.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            "$lvl",
                                            color = if (active) Color(0xFF042F2E) else Color.White,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 15.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // STEP 1: Slim Control Row + Optional Magic Strength + 6 Mode Buttons
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AnimatedVisibility(visible = showBackdropRow) {
                            BackdropSwatchRow(selectedBackdrop) {
                                selectedBackdrop = it
                                showBackdropRow = false
                            }
                        }

                        // Compact extra slider ONLY in Magic mode (for edge-stopping strength)
                        if (mode == BgMode.MAGIC) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "Strength",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.width(48.dp)
                                )
                                Slider(
                                    value = magicThreshold,
                                    onValueChange = { magicThreshold = it },
                                    valueRange = 10f..70f,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(22.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color(0xFFF59E0B),
                                        activeTrackColor = Color(0xFFF59E0B),
                                        inactiveTrackColor = Color(0xFF254454)
                                    )
                                )
                                Text(
                                    "${magicThreshold.roundToInt()}",
                                    color = Color(0xFFFBBF24),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(24.dp),
                                    textAlign = TextAlign.End
                                )
                            }
                        }

                        // Main slim action bar: BgColor | Single Context Slider | Undo(n) | Redo(n)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            // BgColor toggle swatch
                            Surface(
                                onClick = { showBackdropRow = !showBackdropRow },
                                shape = RoundedCornerShape(9.dp),
                                color = if (showBackdropRow) Color(0xFF1E3E4F) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (showBackdropRow) Color(0xFF2DD4BF) else Color(0xFF284656))
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(selectedBackdrop.color ?: Color(0xFFCBD5E1))
                                            .border(1.dp, Color.White, RoundedCornerShape(4.dp))
                                    )
                                    Text("BG", color = Color(0xFFCBD5E1), fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }

                            // Contextual middle control
                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                when (mode) {
                                    BgMode.AI_AUTO -> {
                                        Button(
                                            onClick = { runOptionalAiCutout() },
                                            enabled = !isProcessing,
                                            shape = RoundedCornerShape(10.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = Color(0xFF0F766E),
                                                contentColor = Color.White
                                            ),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(38.dp)
                                        ) {
                                            Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Run 1-Tap AI Cutout", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        }
                                    }
                                    BgMode.AUTO_COLOR -> {
                                        CompactToolSlider(
                                            label = "Threshold • ${autoThreshold.roundToInt()}",
                                            value = autoThreshold,
                                            range = 5f..85f,
                                            onChange = { autoThreshold = it }
                                        )
                                    }
                                    BgMode.MAGIC -> {
                                        CompactToolSlider(
                                            label = "Magic Size • ${magicSizePx.roundToInt()}",
                                            value = magicSizePx,
                                            range = 20f..140f,
                                            onChange = { magicSizePx = it }
                                        )
                                    }
                                    BgMode.MANUAL, BgMode.REPAIR -> {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Box(Modifier.weight(1f)) {
                                                CompactToolSlider(
                                                    label = "${if (mode == BgMode.REPAIR) "Repair" else "Manual"} • ${manualSizePx.roundToInt()}",
                                                    value = manualSizePx,
                                                    range = 6f..120f,
                                                    onChange = { manualSizePx = it }
                                                )
                                            }
                                            Surface(
                                                onClick = { softBrush = !softBrush },
                                                shape = RoundedCornerShape(7.dp),
                                                color = if (softBrush) Color(0xFF0F766E) else Color(0xFF1A313E),
                                                border = BorderStroke(1.dp, if (softBrush) Color(0xFF2DD4BF) else Color(0xFF2B4B5C))
                                            ) {
                                                Text(
                                                    if (softBrush) "Soft" else "Sharp",
                                                    color = Color.White,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp)
                                                )
                                            }
                                        }
                                    }
                                    BgMode.ZOOM -> {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "Pinch / Drag (${String.format("%.1f", scale)}×)",
                                                color = Color(0xFFCBD5E1),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Surface(
                                                onClick = { scale = 1f; panOffset = Offset.Zero },
                                                shape = RoundedCornerShape(7.dp),
                                                color = Color(0xFF1A313E),
                                                border = BorderStroke(1.dp, Color(0xFF2B4B5C))
                                            ) {
                                                Text(
                                                    "1×",
                                                    color = Color(0xFF2DD4BF),
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Undo with count badge
                            CountIconButton(
                                icon = Icons.AutoMirrored.Filled.Undo,
                                count = undoStack.size,
                                enabled = undoStack.isNotEmpty() && !isProcessing
                            ) {
                                val cur = workingBitmap ?: return@CountIconButton
                                val prevBytes = undoStack.removeAt(undoStack.lastIndex)
                                val snap = cur.copy(Bitmap.Config.ARGB_8888, false)
                                scope.launch(Dispatchers.Default) {
                                    val redoBytes = BgRemoverEngine.compressSnapshot(snap)
                                    snap.recycle()
                                    val restored = BgRemoverEngine.decodeSnapshot(prevBytes)
                                    withContext(Dispatchers.Main) {
                                        redoStack.add(redoBytes)
                                        if (restored != null) {
                                            workingBitmap = restored
                                            renderVersion++
                                        }
                                    }
                                }
                            }

                            // Redo with count badge
                            CountIconButton(
                                icon = Icons.AutoMirrored.Filled.Redo,
                                count = redoStack.size,
                                enabled = redoStack.isNotEmpty() && !isProcessing
                            ) {
                                val cur = workingBitmap ?: return@CountIconButton
                                val nextBytes = redoStack.removeAt(redoStack.lastIndex)
                                val snap = cur.copy(Bitmap.Config.ARGB_8888, false)
                                scope.launch(Dispatchers.Default) {
                                    val undoBytes = BgRemoverEngine.compressSnapshot(snap)
                                    snap.recycle()
                                    val restored = BgRemoverEngine.decodeSnapshot(nextBytes)
                                    withContext(Dispatchers.Main) {
                                        undoStack.add(undoBytes)
                                        if (restored != null) {
                                            workingBitmap = restored
                                            renderVersion++
                                        }
                                    }
                                }
                            }
                        }

                        // Compact 6-Tab Mode Bar (AI Auto | Auto Color | Magic | Manual | Repair | Zoom)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            BgMode.entries.forEach { m ->
                                val selected = mode == m
                                Surface(
                                    onClick = { mode = m },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) Color(0xFF0F766E) else Color(0xFF152A35),
                                    border = BorderStroke(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) Color(0xFF2DD4BF) else Color(0xFF233F4F)
                                    ),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(vertical = 7.dp, horizontal = 2.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Icon(
                                            m.icon,
                                            contentDescription = m.label,
                                            tint = if (selected) Color(0xFFFEF08A) else Color(0xFFCBD5E1),
                                            modifier = Modifier.size(17.dp)
                                        )
                                        Text(
                                            m.label,
                                            fontSize = 8.5.sp,
                                            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
                                            color = if (selected) Color.White else Color(0xFF94A3B8),
                                            maxLines = 1,
                                            overflow = TextOverflow.Clip
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBackdrop(
    solidColor: Color?,
    checkerCellPx: Float
) {
    if (solidColor != null) {
        drawRect(solidColor, size = size)
    } else {
        val cols = (size.width / checkerCellPx).toInt() + 1
        val rows = (size.height / checkerCellPx).toInt() + 1
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                drawRect(
                    color = if ((r + c) % 2 == 0) Color(0xFFE5E7EB) else Color(0xFF9CA3AF),
                    topLeft = Offset(c * checkerCellPx, r * checkerCellPx),
                    size = Size(checkerCellPx, checkerCellPx)
                )
            }
        }
    }
}

@Composable
private fun BackdropSwatchRow(
    selectedBackdrop: BackdropSwatch,
    onSelect: (BackdropSwatch) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        backdropSwatches.forEach { sw ->
            val selected = selectedBackdrop == sw
            Surface(
                onClick = { onSelect(sw) },
                shape = RoundedCornerShape(8.dp),
                color = if (selected) Color(0xFF0F766E) else Color(0xFF172C38),
                border = BorderStroke(
                    if (selected) 1.5.dp else 1.dp,
                    if (selected) Color(0xFF2DD4BF) else Color(0xFF2B4A5B)
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(13.dp)
                            .clip(CircleShape)
                            .background(sw.color ?: Color(0xFFCBD5E1))
                            .border(1.dp, Color.White, CircleShape)
                    )
                    Text(sw.label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun CompactToolSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.height(22.dp),
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF2DD4BF),
                activeTrackColor = Color(0xFF2DD4BF),
                inactiveTrackColor = Color(0xFF254454)
            )
        )
        Text(label, color = Color(0xFFCBD5E1), fontSize = 9.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun CountIconButton(
    icon: ImageVector,
    count: Int,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(9.dp),
        color = if (enabled) Color(0xFF152A35) else Color(0xFF0E1D25),
        border = BorderStroke(1.dp, if (enabled) Color(0xFF284656) else Color(0xFF192D38))
    ) {
        Column(
            modifier = Modifier
                .width(36.dp)
                .padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (enabled) Color.White else Color(0xFF475569),
                modifier = Modifier.size(16.dp)
            )
            Text(
                if (count > 0) "$count" else "0",
                color = if (enabled) Color(0xFF2DD4BF) else Color(0xFF475569),
                fontSize = 8.5.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ComparePill(
    isComparing: Boolean,
    onComparingChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isComparing) Color(0xFFF59E0B) else Color(0xCC0A141A),
        border = BorderStroke(1.dp, Color(0xFF475569)),
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                onComparingChange(true)
                do { val e = awaitPointerEvent() } while (e.changes.any { it.pressed })
                onComparingChange(false)
            }
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                Icons.Default.Compare,
                null,
                tint = if (isComparing) Color.Black else Color.White,
                modifier = Modifier.size(14.dp)
            )
            Text(
                "Compare",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = if (isComparing) Color.Black else Color.White
            )
        }
    }
}
