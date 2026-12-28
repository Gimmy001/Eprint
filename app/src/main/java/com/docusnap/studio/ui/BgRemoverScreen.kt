package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.Path as AndroidPath
import android.graphics.RectF
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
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
    AI_BRUSH("AI Brush", Icons.Default.AutoFixHigh),
    COLOR_TAP("Color Tap", Icons.Default.Colorize),
    ERASE("Erase", Icons.Default.CleaningServices),
    RESTORE("Restore", Icons.Default.Healing)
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
    BackHandler(onBack = onBack)

    var originalBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var workingBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var subjectMask by remember { mutableStateOf<FloatArray?>(null) }
    var subjectLayer by remember { mutableStateOf<Bitmap?>(null) }
    var renderVersion by remember { mutableIntStateOf(0) }

    val undoStack = remember { mutableStateListOf<ByteArray>() }
    val redoStack = remember { mutableStateListOf<ByteArray>() }

    var mode by remember { mutableStateOf(BgMode.AI_AUTO) }
    var selectedBackdrop by remember { mutableStateOf(backdropSwatches.first()) }
    var isComparing by remember { mutableStateOf(false) }
    var isProcessing by remember { mutableStateOf(false) }
    var processingLabel by remember { mutableStateOf("") }

    var brushSizePx by remember { mutableFloatStateOf(46f) }
    var softnessPercent by remember { mutableFloatStateOf(20f) }
    var threshold by remember { mutableFloatStateOf(30f) }
    var cursorOffsetDp by remember { mutableFloatStateOf(46f) }

    var scale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var touchAnchor by remember { mutableStateOf<Offset?>(null) }
    var targetRingPos by remember { mutableStateOf<Offset?>(null) }

    fun pushUndoAsync(snap: Bitmap) {
        scope.launch(Dispatchers.Default) {
            val bytes = BgRemoverEngine.compressSnapshot(snap)
            snap.recycle()
            withContext(Dispatchers.Main) {
                undoStack.add(bytes)
                if (undoStack.size > 10) undoStack.removeAt(0)
                redoStack.clear()
            }
        }
    }

    fun runAiCutout(orig: Bitmap, work: Bitmap, autoApply: Boolean) {
        val cachedLayer = subjectLayer
        if (cachedLayer != null) {
            isProcessing = true
            processingLabel = "Applying clean AI cutout..."
            val snap = work.copy(Bitmap.Config.ARGB_8888, false)
            scope.launch(Dispatchers.Default) {
                pushUndoAsync(snap)
                BgRemoverEngine.applySubjectCutout(work, cachedLayer)
                withContext(Dispatchers.Main) {
                    renderVersion++
                    isProcessing = false
                }
            }
            return
        }

        isProcessing = true
        processingLabel = "Removing background with AI..."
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
                        if (autoApply) {
                            val snap = work.copy(Bitmap.Config.ARGB_8888, false)
                            pushUndoAsync(snap)
                            BgRemoverEngine.applySubjectCutout(work, layer)
                        }
                        withContext(Dispatchers.Main) {
                            subjectMask = mask
                            subjectLayer = layer
                            renderVersion++
                            isProcessing = false
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(ctx, "Could not detect subject. Try Color Tap or Erase.", Toast.LENGTH_SHORT).show()
                            isProcessing = false
                        }
                    }
                    segmenter.close()
                }
            }
            .addOnFailureListener {
                Toast.makeText(
                    ctx,
                    "AI model preparing — keep internet ON briefly once, then tap Re-Run AI.",
                    Toast.LENGTH_LONG
                ).show()
                isProcessing = false
                segmenter.close()
            }
    }

    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) {
            isProcessing = true
            processingLabel = "Loading photo..."
            scope.launch(Dispatchers.IO) {
                try {
                    val decoded = loadBitmap(ctx, uri, 1600)
                    val orig = BgRemoverEngine.prepareOriginal(decoded, 1600)
                    val work = BgRemoverEngine.createWorkingCopy(orig)
                    withContext(Dispatchers.Main) {
                        subjectLayer?.recycle()
                        subjectLayer = null
                        subjectMask = null
                        originalBitmap = orig
                        workingBitmap = work
                        undoStack.clear()
                        redoStack.clear()
                        scale = 1f
                        panOffset = Offset.Zero
                        mode = BgMode.AI_AUTO
                        renderVersion++
                        // Auto-start AI cutout immediately for effortless Sharda/AKPrint UX!
                        runAiCutout(orig, work, autoApply = true)
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(ctx, "Could not open this photo.", Toast.LENGTH_SHORT).show()
                        isProcessing = false
                    }
                }
            }
        }
    }

    fun saveResult() {
        val work = workingBitmap ?: return
        isProcessing = true
        processingLabel = if (selectedBackdrop.androidColor == null) "Saving transparent PNG..." else "Saving HD JPG..."
        val bgCol = selectedBackdrop.androidColor
        scope.launch(Dispatchers.IO) {
            try {
                val msg = BgRemoverEngine.saveCutoutToGallery(ctx, work, bgCol)
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    Toast.makeText(ctx, "Could not save file. Check storage space.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val cursorOffsetPx = with(density) { cursorOffsetDp.dp.toPx() }
    val checkerCellPx = with(density) { 14.dp.toPx() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF071318))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    onClick = onBack,
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF13242E),
                    border = BorderStroke(1.dp, Color(0xFF234150))
                ) {
                    Box(Modifier.padding(8.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        "Pro BG Eraser",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (workingBitmap != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(
                                Icons.Default.Shield,
                                null,
                                tint = if (subjectLayer != null) Color(0xFF34D399) else Color(0xFFFBBF24),
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = if (subjectLayer != null) "AI Edge Guard ON • ${String.format("%.1f", scale)}x"
                                else "${String.format("%.1f", scale)}x Zoom",
                                color = if (subjectLayer != null) Color(0xFF34D399) else Color(0xFFCBD5E1),
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }
            if (workingBitmap != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TopIconBox(Icons.AutoMirrored.Filled.Undo, "Undo", enabled = undoStack.isNotEmpty() && !isProcessing) {
                        val cur = workingBitmap ?: return@TopIconBox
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
                    TopIconBox(Icons.AutoMirrored.Filled.Redo, "Redo", enabled = redoStack.isNotEmpty() && !isProcessing) {
                        val cur = workingBitmap ?: return@TopIconBox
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
                    TopIconBox(Icons.Default.RestartAlt, "Reset", tint = Color(0xFFFCA5A5), enabled = !isProcessing) {
                        val orig = originalBitmap ?: return@TopIconBox
                        val cur = workingBitmap ?: return@TopIconBox
                        pushUndoAsync(cur.copy(Bitmap.Config.ARGB_8888, false))
                        workingBitmap = BgRemoverEngine.createWorkingCopy(orig)
                        scale = 1f
                        panOffset = Offset.Zero
                        renderVersion++
                    }
                }
            }
        }

        // Canvas Area
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(16.dp))
                .clipToBounds()
                .background(Color(0xFF0E1D26)),
            contentAlignment = Alignment.Center
        ) {
            val work = workingBitmap
            val orig = originalBitmap
            if (work == null || orig == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(82.dp)
                            .background(
                                Brush.linearGradient(listOf(Color(0xFF0F766E), Color(0xFF06B6D4))),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(40.dp))
                    }
                    Text("Pro BG Eraser", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        "Pick any portrait or product photo. Background removes automatically with hair-clean edge defringe, 3× magnifier loupe & studio backdrop colors.",
                        color = Color(0xFF94A3B8),
                        fontSize = 13.sp
                    )
                    Button(
                        onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Add Gallery", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            } else {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(work, orig, subjectLayer, subjectMask, mode, brushSizePx, softnessPercent, threshold, cursorOffsetPx) {
                            awaitEachGesture {
                                val firstDown = awaitFirstDown(requireUnconsumed = false)
                                val viewW = size.width.toFloat()
                                val viewH = size.height.toFloat()
                                val fitScale = min(viewW / work.width.toFloat(), viewH / work.height.toFloat())

                                fun screenToBitmap(pt: Offset): Offset {
                                    val effScale = fitScale * scale
                                    val left = (viewW - work.width * effScale) / 2f + panOffset.x
                                    val top = (viewH - work.height * effScale) / 2f + panOffset.y
                                    return Offset((pt.x - left) / effScale, (pt.y - top) / effScale)
                                }

                                val effScaleNow = (fitScale * scale).coerceAtLeast(0.05f)
                                val bmpDiameter = (brushSizePx / effScaleNow).coerceIn(1f, 320f)
                                val softFrac = softnessPercent / 100f
                                val activePaint = when (mode) {
                                    BgMode.ERASE, BgMode.AI_BRUSH -> BgRemoverEngine.buildErasePaint(bmpDiameter, softFrac)
                                    BgMode.RESTORE -> BgRemoverEngine.buildRepairPaint(orig, bmpDiameter, softFrac)
                                    else -> null
                                }

                                val path = AndroidPath()
                                val dirty = RectF()
                                var pendingUndo: Bitmap? = null
                                var seedColor: Int? = null
                                var didPinch = false
                                var didPaint = false

                                val startTouch = firstDown.position
                                val startTarget = Offset(startTouch.x, startTouch.y - cursorOffsetPx)
                                var lastBmp = screenToBitmap(startTarget)

                                touchAnchor = startTouch
                                targetRingPos = startTarget

                                if (mode == BgMode.ERASE || mode == BgMode.RESTORE || mode == BgMode.AI_BRUSH) {
                                    pendingUndo = work.copy(Bitmap.Config.ARGB_8888, false)
                                    path.moveTo(lastBmp.x, lastBmp.y)
                                    if (mode == BgMode.AI_BRUSH && subjectLayer == null) {
                                        seedColor = work.getPixel(
                                            lastBmp.x.roundToInt().coerceIn(0, work.width - 1),
                                            lastBmp.y.roundToInt().coerceIn(0, work.height - 1)
                                        )
                                    }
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
                                        val newS = (scale * zoomD).coerceIn(0.5f, 20f)
                                        val centroid = event.calculateCentroid(useCurrent = true)
                                        val maxPanX = (work.width * fitScale * newS) * 0.65f + viewW * 0.25f
                                        val maxPanY = (work.height * fitScale * newS) * 0.65f + viewH * 0.25f
                                        scale = newS
                                        val adj = if (oldS != newS) {
                                            (centroid - Offset(viewW / 2f, viewH / 2f) - panOffset) * (1f - newS / oldS)
                                        } else Offset.Zero
                                        panOffset = Offset(
                                            (panOffset.x + panD.x + adj.x).coerceIn(-maxPanX, maxPanX),
                                            (panOffset.y + panD.y + adj.y).coerceIn(-maxPanY, maxPanY)
                                        )
                                        event.changes.forEach { it.consume() }
                                    } else if (pressed.size == 1 && !didPinch) {
                                        val ch = pressed.first()
                                        val curTouch = ch.position
                                        val curTarget = Offset(curTouch.x, curTouch.y - cursorOffsetPx)
                                        val curBmp = screenToBitmap(curTarget)
                                        touchAnchor = curTouch
                                        targetRingPos = curTarget

                                        if (activePaint != null) {
                                            if (!didPaint) {
                                                pendingUndo?.let { pushUndoAsync(it) }
                                                pendingUndo = null
                                                didPaint = true
                                            }
                                            path.quadTo(lastBmp.x, lastBmp.y, (lastBmp.x + curBmp.x) * 0.5f, (lastBmp.y + curBmp.y) * 0.5f)
                                            path.computeBounds(dirty, true)
                                            when {
                                                mode == BgMode.AI_BRUSH && subjectLayer != null ->
                                                    BgRemoverEngine.drawMagicProtectedStroke(work, path, dirty, activePaint, subjectLayer!!)
                                                mode == BgMode.AI_BRUSH && seedColor != null ->
                                                    BgRemoverEngine.drawColorFallbackErase(
                                                        work, curBmp.x, curBmp.y, bmpDiameter * 0.5f,
                                                        AndroidColor.red(seedColor), AndroidColor.green(seedColor),
                                                        AndroidColor.blue(seedColor), threshold
                                                    )
                                                else -> BgRemoverEngine.drawSmoothStroke(work, path, activePaint)
                                            }
                                            renderVersion++
                                        }
                                        lastBmp = curBmp
                                        ch.consume()
                                    }
                                } while (event.changes.any { it.pressed })

                                pendingUndo?.recycle()

                                if (!didPinch && mode == BgMode.COLOR_TAP) {
                                    val bx = lastBmp.x.roundToInt()
                                    val by = lastBmp.y.roundToInt()
                                    if (bx in 0 until work.width && by in 0 until work.height) {
                                        isProcessing = true
                                        processingLabel = "Removing matching color..."
                                        val snapThr = threshold
                                        val mSnap = subjectMask
                                        val uSnap = work.copy(Bitmap.Config.ARGB_8888, false)
                                        scope.launch(Dispatchers.Default) {
                                            val erased = BgRemoverEngine.autoFloodFillErase(work, bx, by, snapThr, mSnap)
                                            withContext(Dispatchers.Main) {
                                                if (erased > 0) pushUndoAsync(uSnap) else uSnap.recycle()
                                                renderVersion++
                                                isProcessing = false
                                            }
                                        }
                                    }
                                }
                                touchAnchor = null
                                targetRingPos = null
                            }
                        }
                ) {
                    // Backdrop (checkerboard or solid studio color)
                    val bgColor = selectedBackdrop.color
                    if (bgColor != null) {
                        drawRect(bgColor, size = size)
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

                    // Dual-ring cursor offset + 3x circular magnifier loupe!
                    val anchor = touchAnchor
                    val ring = targetRingPos
                    if (anchor != null && ring != null) {
                        if (cursorOffsetPx > 2f) {
                            drawLine(Color(0xFFEF4444).copy(alpha = 0.85f), anchor, ring, strokeWidth = 2.5f)
                            drawCircle(Color.White, 7f, anchor)
                            drawCircle(Color(0xFF06B6D4), 4.5f, anchor)
                        }
                        val visualR = if (mode == BgMode.COLOR_TAP) 18f else (brushSizePx * 0.5f).coerceAtLeast(5f)
                        drawCircle(Color.White.copy(alpha = 0.9f), visualR + 2f, ring, style = Stroke(2.5f))
                        drawCircle(if (mode == BgMode.RESTORE) Color(0xFF10B981) else Color(0xFFEF4444), visualR, ring, style = Stroke(3f))

                        // Crisp 3x Circular Magnifier Crosshair Loupe at top-left or top-right away from finger
                        val loupeR = 54.dp.toPx()
                        val loupeX = if (ring.x > size.width * 0.5f) loupeR + 12.dp.toPx() else size.width - loupeR - 12.dp.toPx()
                        val loupeY = loupeR + 12.dp.toPx()
                        val loupeAt = Offset(loupeX, loupeY)
                        val bx = (ring.x - left) / effScale
                        val by = (ring.y - top) / effScale
                        val loupeScale = effScale * 3f
                        clipPath(Path().apply { addOval(Rect(loupeAt, loupeR)) }) {
                            if (bgColor != null) drawRect(bgColor, size = size) else drawRect(Color(0xFFCBD5E1), size = size)
                            withTransform({
                                translate(loupeAt.x - bx * loupeScale, loupeAt.y - by * loupeScale)
                                scale(loupeScale, loupeScale, Offset.Zero)
                            }) {
                                drawImage(activeImg, filterQuality = FilterQuality.Low)
                            }
                        }
                        drawCircle(Color.White, loupeR, loupeAt, style = Stroke(3.dp.toPx()))
                        val cross = 12.dp.toPx()
                        drawLine(Color(0xFFEF4444), loupeAt - Offset(cross, 0f), loupeAt + Offset(cross, 0f), 1.5.dp.toPx())
                        drawLine(Color(0xFFEF4444), loupeAt - Offset(0f, cross), loupeAt + Offset(0f, cross), 1.5.dp.toPx())
                    }
                }

                // Floating Hold-to-Compare button
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isComparing) Color(0xFFF59E0B) else Color(0xCC0F172A),
                    border = BorderStroke(1.dp, Color(0xFF475569)),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                isComparing = true
                                do { val e = awaitPointerEvent() } while (e.changes.any { it.pressed })
                                isComparing = false
                            }
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.Compare, null, tint = if (isComparing) Color.Black else Color.White, modifier = Modifier.size(15.dp))
                        Text("Compare", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (isComparing) Color.Black else Color.White)
                    }
                }
            }

            if (isProcessing) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xE60B1D26),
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

        // Studio Backdrop Swatches + Tools + Save Bar
        if (workingBitmap != null) {
            Surface(
                color = Color(0xFF0E1D26),
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                border = BorderStroke(1.dp, Color(0xFF1D3542))
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    // Backdrop Swatch Row
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        backdropSwatches.forEach { sw ->
                            val selected = selectedBackdrop == sw
                            Surface(
                                onClick = { selectedBackdrop = sw },
                                shape = RoundedCornerShape(9.dp),
                                color = if (selected) Color(0xFF0F766E) else Color(0xFF172C38),
                                border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) Color(0xFF2DD4BF) else Color(0xFF2B4A5B))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .background(sw.color ?: Color(0xFFCBD5E1))
                                            .border(1.dp, Color.White, CircleShape)
                                    )
                                    Text(sw.label, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                                }
                            }
                        }
                    }

                    // Contextual Mode Controls
                    when (mode) {
                        BgMode.AI_AUTO -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = {
                                        val orig = originalBitmap ?: return@Button
                                        val work = workingBitmap ?: return@Button
                                        runAiCutout(orig, work, autoApply = true)
                                    },
                                    enabled = !isProcessing,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E)),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("Re-Run AI", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                }
                                listOf(1, 2, 3).forEach { lvl ->
                                    Surface(
                                        onClick = {
                                            val work = workingBitmap ?: return@Surface
                                            if (isProcessing) return@Surface
                                            isProcessing = true
                                            processingLabel = "Smoothing edges (Level $lvl)..."
                                            val snap = work.copy(Bitmap.Config.ARGB_8888, false)
                                            scope.launch(Dispatchers.Default) {
                                                pushUndoAsync(snap)
                                                BgRemoverEngine.smoothAndTrimEdges(work, lvl)
                                                withContext(Dispatchers.Main) {
                                                    renderVersion++
                                                    isProcessing = false
                                                }
                                            }
                                        },
                                        shape = RoundedCornerShape(9.dp),
                                        color = Color(0xFF172C38),
                                        border = BorderStroke(1.dp, Color(0xFF33596B)),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                            Text("Smooth $lvl", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                        BgMode.COLOR_TAP -> {
                            BgSlider("Tolerance", threshold, 5f..90f, "${threshold.toInt()}") { threshold = it }
                            BgSlider("Offset", cursorOffsetDp, 0f..90f, "${cursorOffsetDp.toInt()}dp") { cursorOffsetDp = it }
                        }
                        BgMode.AI_BRUSH, BgMode.ERASE, BgMode.RESTORE -> {
                            BgSlider("Size", brushSizePx, 1f..120f, "${brushSizePx.toInt()}px") { brushSizePx = it }
                            BgSlider("Softness", softnessPercent, 0f..50f, "${softnessPercent.toInt()}%") { softnessPercent = it }
                            BgSlider("Offset", cursorOffsetDp, 0f..90f, "${cursorOffsetDp.toInt()}dp") { cursorOffsetDp = it }
                        }
                    }

                    // 5 Boxed Mode Buttons
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        BgMode.entries.forEach { m ->
                            val selected = mode == m
                            Surface(
                                onClick = { mode = m },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) Color(0xFF0F766E) else Color(0xFF152935),
                                border = BorderStroke(1.dp, if (selected) Color(0xFF2DD4BF) else Color(0xFF274454)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(
                                    modifier = Modifier.padding(vertical = 7.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(m.icon, null, tint = if (selected) Color(0xFFFBBF24) else Color(0xFF94A3B8), modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.height(2.dp))
                                    Text(m.label, fontSize = 9.5.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = Color.White, maxLines = 1)
                                }
                            }
                        }
                    }

                    // Bottom Action Bar
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.2.dp, Color(0xFF2DD4BF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Add Gallery", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        Button(
                            onClick = { saveResult() },
                            enabled = !isProcessing,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            modifier = Modifier.weight(1.25f)
                        ) {
                            Icon(Icons.Default.Download, null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (selectedBackdrop.androidColor == null) "Save PNG" else "Save JPG",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopIconBox(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF13242E),
        border = BorderStroke(1.dp, if (enabled) Color(0xFF2C4B5C) else Color(0xFF1B303B))
    ) {
        Box(Modifier.padding(7.dp)) {
            Icon(icon, contentDescription = label, tint = if (enabled) tint else Color(0xFF475569), modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun BgSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    onValueChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(label, color = Color(0xFFCBD5E1), fontSize = 11.sp, modifier = Modifier.width(58.dp), maxLines = 1)
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            modifier = Modifier.weight(1f).height(26.dp),
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF2DD4BF),
                activeTrackColor = Color(0xFF0F766E),
                inactiveTrackColor = Color(0xFF1E3A47)
            )
        )
        Text(valueLabel, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(40.dp), maxLines = 1)
    }
}
