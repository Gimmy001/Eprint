package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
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
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.docusnap.studio.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class MaskHandle {
    NONE, TL, TR, BL, BR, TOP, BOTTOM, LEFT, RIGHT, MOVE
}

@Composable
fun RedactScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var sourceFile by remember { mutableStateOf<File?>(null) }
    var sourceFileName by remember { mutableStateOf("Document") }
    var unlockedFile by remember { mutableStateOf<File?>(null) }
    var pageBmp by remember { mutableStateOf<Bitmap?>(null) }
    var pageCount by remember { mutableIntStateOf(1) }
    var pageIndex by remember { mutableIntStateOf(0) }

    var regions by remember { mutableStateOf<List<RedactRegion>>(emptyList()) }
    val undoStack = remember { mutableStateListOf<List<RedactRegion>>() }
    val redoStack = remember { mutableStateListOf<List<RedactRegion>>() }
    var nextRegionId by remember { mutableIntStateOf(1) }
    var selectedRegionId by remember { mutableStateOf<Int?>(null) }

    var maskStyle by remember { mutableStateOf(RedactMaskStyle.PIXELATE) }
    var maskStrength by remember { mutableFloatStateOf(0.60f) }
    var moveMode by remember { mutableStateOf(false) }

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var drawingRect by remember { mutableStateOf<RectF?>(null) }

    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }

    var showPasswordDialog by remember { mutableStateOf(false) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var showSaveDialog by remember { mutableStateOf(false) }

    // Pre-rendered preview bitmap showing real live Blur / Pixelate / White Strip masks!
    var previewBmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(pageBmp, regions) {
        val base = pageBmp ?: run {
            previewBmp = null
            return@LaunchedEffect
        }
        if (regions.isEmpty()) {
            previewBmp = base
        } else {
            kotlinx.coroutines.delay(90)
            val rendered = withContext(Dispatchers.Default) {
                RedactEngine.renderRedactedBitmap(base, regions)
            }
            previewBmp = rendered
        }
    }

    fun pushUndo(current: List<RedactRegion>) {
        if (undoStack.size >= 25) undoStack.removeAt(0)
        undoStack.add(current)
        redoStack.clear()
    }

    fun doUndo() {
        if (undoStack.isEmpty()) return
        redoStack.add(regions)
        regions = undoStack.removeAt(undoStack.lastIndex)
        if (regions.none { it.id == selectedRegionId }) selectedRegionId = null
    }

    fun doRedo() {
        if (redoStack.isEmpty()) return
        undoStack.add(regions)
        regions = redoStack.removeAt(redoStack.lastIndex)
        if (regions.none { it.id == selectedRegionId }) selectedRegionId = null
    }

    fun applyLoadedPage(page: RenderedPdfPage) {
        pageBmp = page.bitmap
        pageCount = page.pageCount
        pageIndex = page.pageIndex
        unlockedFile = page.unlockedFile
        regions = emptyList()
        undoStack.clear()
        redoStack.clear()
        selectedRegionId = null
        zoom = 1f
        pan = Offset.Zero
    }

    fun loadPdf(file: File, targetPage: Int, password: String?) {
        isBusy = true
        busyLabel = if (password.isNullOrEmpty()) "Opening PDF..." else "Unlocking PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val res = PdfCardSlicerEngine.openAndRenderPage(ctx, file, targetPage, password, 3508)
                withContext(Dispatchers.Main) {
                    applyLoadedPage(res)
                    showPasswordDialog = false
                    passwordError = null
                    isBusy = false
                }
            } catch (_: PdfPasswordRequiredException) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    passwordError = null
                    showPasswordDialog = true
                }
            } catch (_: PdfWrongPasswordException) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    passwordError = EprintLang.t("Wrong password — please check and try again.", "गलत पासवर्ड — फिर से जाँचकर प्रयास करें।")
                    showPasswordDialog = true
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("PDF too large for memory", "PDF मेमोरी के लिए बहुत बड़ी है"))
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Cannot open PDF", "PDF खुल नहीं सकी"))
                }
            }
        }
    }

    fun switchPage(newIdx: Int) {
        val f = unlockedFile ?: return
        if (newIdx !in 0 until pageCount) return
        isBusy = true
        busyLabel = "Loading page ${newIdx + 1}..."
        scope.launch(Dispatchers.IO) {
            try {
                val res = PdfCardSlicerEngine.renderUnlockedPage(f, newIdx, 3508)
                withContext(Dispatchers.Main) {
                    applyLoadedPage(res)
                    isBusy = false
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                    isBusy = false
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    EprintNotifier.notifyError(EprintLang.t("Cannot load page", "पेज लोड नहीं हुआ"))
                    isBusy = false
                }
            }
        }
    }

    fun runAutoHide() {
        val bmp = pageBmp ?: return
        if (isBusy) return
        isBusy = true
        busyLabel = "Scanning QR & ID numbers..."
        val style = maskStyle
        val strength = maskStrength
        val startId = nextRegionId
        scope.launch(Dispatchers.Default) {
            val res = RedactEngine.detectSensitiveRegions(bmp, style, strength, startId)
            withContext(Dispatchers.Main) {
                isBusy = false
                when {
                    res.regions.isNotEmpty() -> {
                        pushUndo(regions)
                        regions = regions + res.regions
                        nextRegionId = (res.regions.maxOfOrNull { it.id } ?: startId) + 1
                        EprintNotifier.notifyInfo("Hidden ${res.regions.size} item(s)")
                    }
                    res.mlKitFailed -> {
                        EprintNotifier.notifyError("Scanner offline")
                    }
                    else -> {
                        EprintNotifier.notifyError("No QR/ID found")
                    }
                }
            }
        }
    }

    fun saveOutput(asPdf: Boolean) {
        val base = pageBmp ?: return
        showSaveDialog = false
        isBusy = true
        busyLabel = if (asPdf) "Saving safe PDF..." else "Saving safe JPG..."
        val snapshot = regions.toList()
        val ext = if (asPdf) "pdf" else "jpg"
        val outName = PdfToolHelper.buildCleanOutputName(sourceFileName, "Masked", ext, fallbackBase = "Document")
        scope.launch(Dispatchers.IO) {
            try {
                val finalBmp = RedactEngine.renderRedactedBitmap(base, snapshot)
                val savedUri = if (asPdf) RedactEngine.saveRedactedPdf(ctx, finalBmp, outName)
                else RedactEngine.saveRedactedJpg(ctx, finalBmp, outName)
                finalBmp.recycle()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifySaved(isPdf = asPdf, savedUri = savedUri)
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

    fun shareSafeCopy() {
        val base = pageBmp ?: return
        showSaveDialog = false
        isBusy = true
        busyLabel = "Preparing safe share..."
        val snapshot = regions.toList()
        scope.launch(Dispatchers.IO) {
            try {
                val finalBmp = RedactEngine.renderRedactedBitmap(base, snapshot)
                val outFile = File(ctx.cacheDir, "Masked_Share_${System.nanoTime()}.jpg")
                outFile.outputStream().use { finalBmp.compress(Bitmap.CompressFormat.JPEG, 100, it) }
                finalBmp.recycle()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintShareHelper.shareCacheFile(ctx, outFile, "image/jpeg", "Share Safe Document")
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

    val pdfPicker = rememberLauncherForActivityResult(OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            isBusy = true
            busyLabel = "Reading PDF..."
            scope.launch(Dispatchers.IO) {
                try {
                    val pickedName = PdfToolHelper.queryName(ctx, uri, "Document.pdf")
                    val temp = PdfCardSlicerEngine.copyUriToTempPdf(ctx, uri, "redact")
                    withContext(Dispatchers.Main) {
                        val prevSrc = sourceFile
                        if (prevSrc != null && prevSrc != temp) try { prevSrc.delete() } catch (_: Exception) {}
                        sourceFileName = pickedName
                        sourceFile = temp
                        loadPdf(temp, 0, null)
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
                        EprintNotifier.notifyError(EprintLang.t("Cannot open PDF", "PDF खुल नहीं सकी"))
                    }
                }
            }
        }
    }

    val imgPicker = rememberLauncherForActivityResult(PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            isBusy = true
            busyLabel = "Loading image..."
            scope.launch(Dispatchers.IO) {
                try {
                    val pickedName = PdfToolHelper.queryName(ctx, uri, "Document")
                    val bmp = loadBitmap(ctx, uri, 3508)
                    withContext(Dispatchers.Main) {
                        try { sourceFile?.delete() } catch (_: Exception) {}
                        try { unlockedFile?.delete() } catch (_: Exception) {}
                        sourceFileName = pickedName
                        sourceFile = null
                        unlockedFile = null
                        pageBmp = bmp
                        pageCount = 1
                        pageIndex = 0
                        regions = emptyList()
                        undoStack.clear()
                        redoStack.clear()
                        selectedRegionId = null
                        zoom = 1f
                        pan = Offset.Zero
                        isBusy = false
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
                        EprintNotifier.notifyError(EprintLang.t("Cannot open image", "फ़ोटो खुल नहीं सकी"))
                    }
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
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

            if (pageBmp == null) {
                Text(EprintLang.t("Mask & Blur Your Documents", "डॉक्यूमेंट मास्क व ब्लर"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.5.sp, modifier = Modifier.weight(1f))
            } else {
                Spacer(Modifier.weight(1f))
                val canUndo = undoStack.isNotEmpty() && !isBusy
                val canRedo = redoStack.isNotEmpty() && !isBusy
                Surface(
                    onClick = { doUndo() },
                    enabled = canUndo,
                    shape = RoundedCornerShape(9.dp),
                    color = if (canUndo) Color(0xFF142631) else Color(0xFF0E1B22),
                    border = BorderStroke(1.dp, if (canUndo) Color(0xFF2DD4BF) else Color(0xFF1E3745))
                ) {
                    Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.Undo, "Undo", tint = if (canUndo) Color.White else Color(0xFF475569), modifier = Modifier.size(17.dp))
                    }
                }
                Surface(
                    onClick = { doRedo() },
                    enabled = canRedo,
                    shape = RoundedCornerShape(9.dp),
                    color = if (canRedo) Color(0xFF142631) else Color(0xFF0E1B22),
                    border = BorderStroke(1.dp, if (canRedo) Color(0xFF2DD4BF) else Color(0xFF1E3745))
                ) {
                    Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.Redo, "Redo", tint = if (canRedo) Color.White else Color(0xFF475569), modifier = Modifier.size(17.dp))
                    }
                }
                if (regions.isNotEmpty()) {
                    Surface(
                        onClick = {
                            pushUndo(regions)
                            regions = emptyList()
                            selectedRegionId = null
                        },
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF142631),
                        border = BorderStroke(1.dp, Color(0xFF475569))
                    ) {
                        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.DeleteSweep, "Clear all", tint = Color(0xFFFCA5A5), modifier = Modifier.size(17.dp))
                        }
                    }
                }
                Button(
                    onClick = { showSaveDialog = true },
                    enabled = !isBusy,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Icon(Icons.Default.Save, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }

        // ============================================================
        // MAIN WORKSPACE
        // ============================================================
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val baseBmp = pageBmp
            val showBmp = previewBmp ?: baseBmp
            if (baseBmp == null || showBmp == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(28.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .background(
                                Brush.radialGradient(
                                    listOf(Color(0xFF2DD4BF).copy(alpha = 0.40f), Color.Transparent)
                                ),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color.Transparent,
                            border = BorderStroke(2.dp, Color(0xFF99F6E4).copy(alpha = 0.9f)),
                            modifier = Modifier
                                .size(76.dp)
                                .background(
                                    Brush.linearGradient(listOf(Color(0xFF00D2A0), Color(0xFF059669))),
                                    CircleShape
                                )
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Security, null, tint = Color.White, modifier = Modifier.size(40.dp))
                            }
                        }
                    }
                    Text(EprintLang.t("Mask & Blur Your Documents", "डॉक्यूमेंट मास्क व ब्लर"), color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
                    Text(
                        EprintLang.t(
                            "Hide QR codes, Aadhaar, VID, PAN, EPIC, Mobile & private details with smooth Blur, Pixelate, or White Strip — 100% offline. Locked PDFs unlock right here.",
                            "QR कोड, आधार, VID, PAN, वोटर ID, मोबाइल व निजी जानकारी को स्मूद ब्लर, पिक्सेलेट या सफेद पट्टी से 100% ऑफ़लाइन छिपाएँ।"
                        ),
                        color = Color(0xFF94A3B8),
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 14.dp)
                        ) {
                            Icon(Icons.Default.PictureAsPdf, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(EprintLang.t("Select PDF", "PDF चुनें"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                        OutlinedButton(
                            onClick = { imgPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF2DD4BF)),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(EprintLang.t("Image", "फ़ोटो"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
                }
            } else {
                val img = remember(showBmp) { showBmp.asImageBitmap() }
                val latestMoveMode by rememberUpdatedState(moveMode)
                val latestMaskStyle by rememberUpdatedState(maskStyle)
                val latestStrength by rememberUpdatedState(maskStrength)
                val latestRegions by rememberUpdatedState(regions)
                val latestSelectedId by rememberUpdatedState(selectedRegionId)
                var editingRect by remember { mutableStateOf<RectF?>(null) }

                fun transform(vw: Float, vh: Float): Pair<Float, Offset> {
                    val s = minOf(vw / showBmp.width, vh / showBmp.height) * 0.94f * zoom
                    return s to Offset((vw - showBmp.width * s) / 2f, (vh - showBmp.height * s) / 2f) + pan
                }

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .pointerInput(baseBmp) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val vw = size.width.toFloat()
                                val vh = size.height.toFloat()
                                if (vw <= 0f || vh <= 0f) return@awaitEachGesture
                                val (s0, o0) = transform(vw, vh)
                                val bw = baseBmp.width.toFloat()
                                val bh = baseBmp.height.toFloat()
                                fun screenToNorm(pt: Offset): Offset {
                                    val bx = ((pt.x - o0.x) / s0) / bw
                                    val by = ((pt.y - o0.y) / s0) / bh
                                    return Offset(bx.coerceIn(0f, 1f), by.coerceIn(0f, 1f))
                                }
                                fun rectToScreen(r: RectF): RectF = RectF(
                                    o0.x + r.left * bw * s0,
                                    o0.y + r.top * bh * s0,
                                    o0.x + r.right * bw * s0,
                                    o0.y + r.bottom * bh * s0
                                )

                                val startPt = down.position
                                val startNorm = screenToNorm(startPt)
                                val cornerGrabPx = 28.dp.toPx()
                                val edgeGrabPx = 20.dp.toPx()

                                var targetEditId: Int? = null
                                var activeHandle = MaskHandle.NONE
                                var origRect: RectF? = null

                                if (!latestMoveMode) {
                                    // 1) Check selected box handles (4 corners + 4 edges + body move) first!
                                    val curSel = latestRegions.firstOrNull { it.id == latestSelectedId }
                                    if (curSel != null) {
                                        val sr = rectToScreen(curSel.rect)
                                        val mx = (sr.left + sr.right) * 0.5f
                                        val my = (sr.top + sr.bottom) * 0.5f
                                        activeHandle = when {
                                            (startPt - Offset(sr.left, sr.top)).getDistance() <= cornerGrabPx -> MaskHandle.TL
                                            (startPt - Offset(sr.right, sr.top)).getDistance() <= cornerGrabPx -> MaskHandle.TR
                                            (startPt - Offset(sr.left, sr.bottom)).getDistance() <= cornerGrabPx -> MaskHandle.BL
                                            (startPt - Offset(sr.right, sr.bottom)).getDistance() <= cornerGrabPx -> MaskHandle.BR
                                            abs(startPt.y - sr.top) <= edgeGrabPx && startPt.x in (sr.left - edgeGrabPx * 0.5f)..(sr.right + edgeGrabPx * 0.5f) -> MaskHandle.TOP
                                            abs(startPt.y - sr.bottom) <= edgeGrabPx && startPt.x in (sr.left - edgeGrabPx * 0.5f)..(sr.right + edgeGrabPx * 0.5f) -> MaskHandle.BOTTOM
                                            abs(startPt.x - sr.left) <= edgeGrabPx && startPt.y in (sr.top - edgeGrabPx * 0.5f)..(sr.bottom + edgeGrabPx * 0.5f) -> MaskHandle.LEFT
                                            abs(startPt.x - sr.right) <= edgeGrabPx && startPt.y in (sr.top - edgeGrabPx * 0.5f)..(sr.bottom + edgeGrabPx * 0.5f) -> MaskHandle.RIGHT
                                            abs(startPt.x - mx) <= cornerGrabPx && abs(startPt.y - sr.top) <= edgeGrabPx -> MaskHandle.TOP
                                            abs(startPt.x - mx) <= cornerGrabPx && abs(startPt.y - sr.bottom) <= edgeGrabPx -> MaskHandle.BOTTOM
                                            abs(startPt.x - sr.left) <= edgeGrabPx && abs(startPt.y - my) <= cornerGrabPx -> MaskHandle.LEFT
                                            abs(startPt.x - sr.right) <= edgeGrabPx && abs(startPt.y - my) <= cornerGrabPx -> MaskHandle.RIGHT
                                            startPt.x in sr.left..sr.right && startPt.y in sr.top..sr.bottom -> MaskHandle.MOVE
                                            else -> MaskHandle.NONE
                                        }
                                        if (activeHandle != MaskHandle.NONE) {
                                            targetEditId = curSel.id
                                            origRect = RectF(curSel.rect)
                                        }
                                    }

                                    // 2) Otherwise check if touching inside any other existing box -> select & allow instant drag!
                                    if (activeHandle == MaskHandle.NONE) {
                                        val hit = latestRegions.lastOrNull { r ->
                                            startNorm.x in r.rect.left..r.rect.right && startNorm.y in r.rect.top..r.rect.bottom
                                        }
                                        if (hit != null) {
                                            targetEditId = hit.id
                                            activeHandle = MaskHandle.MOVE
                                            origRect = RectF(hit.rect)
                                            selectedRegionId = hit.id
                                            maskStyle = hit.style
                                            maskStrength = hit.strength
                                        }
                                    }
                                }

                                var didPinch = false
                                var didEditBox = false
                                var totalDrag = 0f

                                do {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.size >= 2) {
                                        didPinch = true
                                        drawingRect = null
                                        editingRect = null
                                        val z = event.calculateZoom()
                                        val p = event.calculatePan()
                                        val oldZ = zoom
                                        val newZ = (zoom * z).coerceIn(1f, 8f)
                                        val cent = event.calculateCentroid(useCurrent = true)
                                        val adj = (cent - Offset(vw / 2f, vh / 2f) - pan) * (1f - newZ / oldZ)
                                        zoom = newZ
                                        if (newZ <= 1.01f) {
                                            zoom = 1f
                                            pan = Offset.Zero
                                        } else {
                                            val maxX = (bw * minOf(vw / bw, vh / bh) * 0.94f * newZ) * 0.65f + vw * 0.35f
                                            val maxY = (bh * minOf(vw / bw, vh / bh) * 0.94f * newZ) * 0.65f + vh * 0.35f
                                            pan = Offset(
                                                (pan.x + p.x + adj.x).coerceIn(-maxX, maxX),
                                                (pan.y + p.y + adj.y).coerceIn(-maxY, maxY)
                                            )
                                        }
                                        event.changes.forEach { it.consume() }
                                    } else if (pressed.size == 1 && !didPinch) {
                                        val ch = pressed.first()
                                        val d = ch.position - ch.previousPosition
                                        totalDrag += d.getDistance()
                                        if (latestMoveMode) {
                                            val (s, _) = transform(vw, vh)
                                            val maxX = (bw * s) * 0.65f + vw * 0.35f
                                            val maxY = (bh * s) * 0.65f + vh * 0.35f
                                            pan = Offset(
                                                (pan.x + d.x).coerceIn(-maxX, maxX),
                                                (pan.y + d.y).coerceIn(-maxY, maxY)
                                            )
                                        } else if (activeHandle != MaskHandle.NONE && origRect != null && totalDrag > 4f) {
                                            didEditBox = true
                                            val curNorm = screenToNorm(ch.position)
                                            val dx = curNorm.x - startNorm.x
                                            val dy = curNorm.y - startNorm.y
                                            val minW = 0.015f
                                            val minH = 0.012f
                                            var l = origRect.left
                                            var t = origRect.top
                                            var r = origRect.right
                                            var b = origRect.bottom

                                            when (activeHandle) {
                                                MaskHandle.MOVE -> {
                                                    val boxW = r - l
                                                    val boxH = b - t
                                                    l = (l + dx).coerceIn(0f, (1f - boxW).coerceAtLeast(0f))
                                                    t = (t + dy).coerceIn(0f, (1f - boxH).coerceAtLeast(0f))
                                                    r = l + boxW
                                                    b = t + boxH
                                                }
                                                MaskHandle.TL -> {
                                                    l = (l + dx).coerceIn(0f, r - minW)
                                                    t = (t + dy).coerceIn(0f, b - minH)
                                                }
                                                MaskHandle.TR -> {
                                                    r = (r + dx).coerceIn(l + minW, 1f)
                                                    t = (t + dy).coerceIn(0f, b - minH)
                                                }
                                                MaskHandle.BL -> {
                                                    l = (l + dx).coerceIn(0f, r - minW)
                                                    b = (b + dy).coerceIn(t + minH, 1f)
                                                }
                                                MaskHandle.BR -> {
                                                    r = (r + dx).coerceIn(l + minW, 1f)
                                                    b = (b + dy).coerceIn(t + minH, 1f)
                                                }
                                                MaskHandle.TOP -> t = (t + dy).coerceIn(0f, b - minH)
                                                MaskHandle.BOTTOM -> b = (b + dy).coerceIn(t + minH, 1f)
                                                MaskHandle.LEFT -> l = (l + dx).coerceIn(0f, r - minW)
                                                MaskHandle.RIGHT -> r = (r + dx).coerceIn(l + minW, 1f)
                                                MaskHandle.NONE -> Unit
                                            }
                                            editingRect = RectF(l, t, r, b)
                                        } else if (activeHandle == MaskHandle.NONE && totalDrag > 10f) {
                                            val endNorm = screenToNorm(ch.position)
                                            drawingRect = RectF(
                                                min(startNorm.x, endNorm.x),
                                                min(startNorm.y, endNorm.y),
                                                max(startNorm.x, endNorm.x),
                                                max(startNorm.y, endNorm.y)
                                            )
                                        }
                                        ch.consume()
                                    }
                                } while (event.changes.any { it.pressed })

                                val finishedEdit = editingRect
                                val draft = drawingRect
                                editingRect = null
                                drawingRect = null

                                if (!didPinch && !latestMoveMode) {
                                    if (didEditBox && finishedEdit != null && targetEditId != null) {
                                        pushUndo(latestRegions)
                                        regions = latestRegions.map {
                                            if (it.id == targetEditId) it.copy(rect = finishedEdit) else it
                                        }
                                        selectedRegionId = targetEditId
                                    } else if (draft != null && (draft.width() > 0.015f || draft.height() > 0.012f)) {
                                        val safeRect = RectF(
                                            draft.left,
                                            draft.top,
                                            max(draft.right, draft.left + 0.015f),
                                            max(draft.bottom, draft.top + 0.012f)
                                        )
                                        val newReg = RedactRegion(nextRegionId++, safeRect, latestMaskStyle, latestStrength, "Manual")
                                        pushUndo(latestRegions)
                                        regions = latestRegions + newReg
                                        selectedRegionId = newReg.id
                                    } else if (totalDrag <= 12f) {
                                        val hit = latestRegions.lastOrNull { r ->
                                            startNorm.x in r.rect.left..r.rect.right && startNorm.y in r.rect.top..r.rect.bottom
                                        }
                                        if (hit != null) {
                                            selectedRegionId = hit.id
                                            maskStyle = hit.style
                                            maskStrength = hit.strength
                                        } else {
                                            selectedRegionId = null
                                        }
                                    }
                                }
                            }
                        }
                ) {
                    val (s, o) = transform(size.width, size.height)
                    withTransform({ translate(o.x, o.y); scale(s, s, Offset.Zero) }) {
                        drawImage(img, filterQuality = if (zoom > 1.3f) FilterQuality.Medium else FilterQuality.Low)
                    }

                    // Draw movable/resizable box frame with crisp corner circles + center edge bars!
                    val selId = selectedRegionId
                    val activeBox = editingRect ?: regions.firstOrNull { it.id == selId }?.rect
                    if (activeBox != null) {
                        val l = o.x + activeBox.left * showBmp.width * s
                        val t = o.y + activeBox.top * showBmp.height * s
                        val r = o.x + activeBox.right * showBmp.width * s
                        val b = o.y + activeBox.bottom * showBmp.height * s
                        val boxW = r - l
                        val boxH = b - t

                        if (editingRect != null) {
                            drawRect(Color(0x332DD4BF), Offset(l, t), Size(boxW, boxH))
                        }
                        drawRect(
                            color = Color(0xFF2DD4BF),
                            topLeft = Offset(l, t),
                            size = Size(boxW, boxH),
                            style = Stroke(width = 2.4.dp.toPx(), pathEffect = if (editingRect == null) PathEffect.dashPathEffect(floatArrayOf(12f, 8f)) else null)
                        )
                        // Center edge resize bars (top, bottom, left, right)
                        val barHalf = min(10.dp.toPx(), max(4.dp.toPx(), min(boxW, boxH) * 0.25f))
                        val barThick = 3.5.dp.toPx()
                        val mx = (l + r) * 0.5f
                        val my = (t + b) * 0.5f
                        drawLine(Color.White, Offset(mx - barHalf, t), Offset(mx + barHalf, t), barThick, StrokeCap.Round)
                        drawLine(Color.White, Offset(mx - barHalf, b), Offset(mx + barHalf, b), barThick, StrokeCap.Round)
                        drawLine(Color.White, Offset(l, my - barHalf), Offset(l, my + barHalf), barThick, StrokeCap.Round)
                        drawLine(Color.White, Offset(r, my - barHalf), Offset(r, my + barHalf), barThick, StrokeCap.Round)

                        // 4 corner resize handles (white fill + teal border!)
                        val handleR = 7.dp.toPx()
                        listOf(
                            Offset(l, t),
                            Offset(r, t),
                            Offset(l, b),
                            Offset(r, b)
                        ).forEach { pt ->
                            drawCircle(Color.White, handleR, pt)
                            drawCircle(Color(0xFF0F766E), handleR, pt, style = Stroke(2.2.dp.toPx()))
                        }
                    }

                    // Live dashed outline while dragging a brand-new mask box
                    val draft = drawingRect
                    if (draft != null) {
                        val l = o.x + draft.left * showBmp.width * s
                        val t = o.y + draft.top * showBmp.height * s
                        val r = o.x + draft.right * showBmp.width * s
                        val b = o.y + draft.bottom * showBmp.height * s
                        drawRect(Color(0x552DD4BF), Offset(l, t), Size(r - l, b - t))
                        drawRect(Color(0xFF2DD4BF), Offset(l, t), Size(r - l, b - t), style = Stroke(2.dp.toPx()))
                    }
                }

                // Selected box quick-remove chip at top-center
                val selReg = regions.firstOrNull { it.id == selectedRegionId }
                if (selReg != null) {
                    Surface(
                        onClick = {
                            pushUndo(regions)
                            regions = regions.filterNot { it.id == selReg.id }
                            selectedRegionId = null
                        },
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xE67F1D1D),
                        border = BorderStroke(1.dp, Color(0xFFFCA5A5)),
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(Icons.Default.Close, null, tint = Color.White, modifier = Modifier.size(14.dp))
                            Text("Remove ${selReg.label}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Tiny zoom reset pill when zoomed in
                if (zoom > 1.05f) {
                    Surface(
                        onClick = { zoom = 1f; pan = Offset.Zero },
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xDD0A141A),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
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
                        Text(busyLabel, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // ============================================================
        // BOTTOM CONTROLS
        // ============================================================
        if (pageBmp != null) {
            Surface(color = Color(0xFF101F27), border = BorderStroke(1.dp, Color(0xFF1E3745))) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Row 1: Strength slider placed safely ABOVE style buttons (away from Android bottom gesture bar!)
                    if (maskStyle != RedactMaskStyle.WHITE) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Strength", color = Color(0xFFCBD5E1), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Slider(
                                value = maskStrength,
                                onValueChange = { v ->
                                    maskStrength = v
                                    val sid = selectedRegionId
                                    if (sid != null) {
                                        regions = regions.map { if (it.id == sid) it.copy(strength = v) else it }
                                    }
                                },
                                valueRange = 0.2f..1f,
                                modifier = Modifier.weight(1f).height(32.dp),
                                colors = SliderDefaults.colors(
                                    thumbColor = Color(0xFF2DD4BF),
                                    activeTrackColor = Color(0xFF2DD4BF),
                                    inactiveTrackColor = Color(0xFF254454)
                                )
                            )
                            Text("${(maskStrength * 100f).roundToInt()}%", color = Color(0xFF2DD4BF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    // Row 2: Auto Hide + Move toggle + Page switcher + Open new file
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            onClick = { runAutoHide() },
                            shape = RoundedCornerShape(9.dp),
                            color = Color(0xFF0F766E),
                            border = BorderStroke(1.2.dp, Color(0xFF2DD4BF))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Default.AutoFixHigh, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                Text("Auto Hide", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        Surface(
                            onClick = { moveMode = !moveMode },
                            shape = RoundedCornerShape(9.dp),
                            color = if (moveMode) Color(0xFF0284C7) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (moveMode) Color(0xFF7DD3FC) else Color(0xFF284656))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Default.PanTool, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                Text(if (moveMode) "Move" else "Draw", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        if (pageCount > 1) {
                            SmallRedactIconBtn(Icons.Default.ChevronLeft) { switchPage(pageIndex - 1) }
                            Text("${pageIndex + 1}/$pageCount", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            SmallRedactIconBtn(Icons.Default.ChevronRight) { switchPage(pageIndex + 1) }
                        }

                        SmallRedactIconBtn(Icons.Default.FolderOpen) {
                            pdfPicker.launch(arrayOf("application/pdf"))
                        }
                    }

                    // Row 3: Mask Styles (Blur | Pixelate | White Strip)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RedactMaskStyle.entries.forEach { st ->
                            val active = maskStyle == st
                            Surface(
                                onClick = {
                                    maskStyle = st
                                    val sid = selectedRegionId
                                    if (sid != null) {
                                        pushUndo(regions)
                                        regions = regions.map { if (it.id == sid) it.copy(style = st) else it }
                                    }
                                },
                                shape = RoundedCornerShape(9.dp),
                                color = if (active) Color(0xFF0F766E) else Color(0xFF152A35),
                                border = BorderStroke(
                                    if (active) 1.5.dp else 1.dp,
                                    if (active) Color(0xFF2DD4BF) else Color(0xFF284656)
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        when (st) {
                                            RedactMaskStyle.BLUR -> Icons.Default.BlurOn
                                            RedactMaskStyle.PIXELATE -> Icons.Default.GridOn
                                            RedactMaskStyle.WHITE -> Icons.Default.CheckBoxOutlineBlank
                                        },
                                        null,
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(st.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // PDF Unlock Password Dialog (same smooth flow as Slicers!)
    if (showPasswordDialog) {
        var pwd by remember { mutableStateOf("") }
        var showPwd by remember { mutableStateOf(false) }
        Dialog(onDismissRequest = { showPasswordDialog = false }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF13242E),
                border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.LockOpen, null, tint = Color(0xFF2DD4BF))
                        Text("Unlock Protected PDF", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    }
                    Text(
                        "e-Aadhaar: First 4 letters (CAPS) + Birth Year • e-PAN: DDMMYYYY • Or enter your PDF password.",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.5.sp
                    )
                    OutlinedTextField(
                        value = pwd,
                        onValueChange = { pwd = it; passwordError = null },
                        label = { Text("PDF Password", color = Color(0xFF2DD4BF)) },
                        singleLine = true,
                        visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPwd = !showPwd }) {
                                Icon(
                                    if (showPwd) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    null,
                                    tint = Color(0xFFCBD5E1)
                                )
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF2DD4BF),
                            unfocusedBorderColor = Color(0xFF475569),
                            focusedContainerColor = Color(0xFF0A141A),
                            unfocusedContainerColor = Color(0xFF0A141A)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    passwordError?.let {
                        Text(it, color = Color(0xFFFCA5A5), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                if (unlockedFile == null) {
                                    try { sourceFile?.delete() } catch (_: Exception) {}
                                    sourceFile = null
                                }
                                showPasswordDialog = false
                                passwordError = null
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text(EprintLang.t("Cancel", "रद्द करें"), color = Color(0xFFCBD5E1)) }
                        Button(
                            onClick = {
                                val f = sourceFile ?: return@Button
                                if (pwd.isBlank()) passwordError = "Please enter the password."
                                else loadPdf(f, 0, pwd.trim())
                            },
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) { Text("Unlock", fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }
    }

    // Save Format Picker (PDF or JPG)
    if (showSaveDialog) {
        Dialog(onDismissRequest = { showSaveDialog = false }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF13242E),
                border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Save Safe Copy", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                    Text(
                        "All masked areas are flattened permanently so no one can unblur or scan hidden QR codes.",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.5.sp
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { saveOutput(true) },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                            modifier = Modifier.weight(1f).height(46.dp)
                        ) {
                            Icon(Icons.Default.PictureAsPdf, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Save PDF", fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { saveOutput(false) },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7), contentColor = Color.White),
                            modifier = Modifier.weight(1f).height(46.dp)
                        ) {
                            Icon(Icons.Default.Image, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Save JPG", fontWeight = FontWeight.Bold)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { shareSafeCopy() },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                            modifier = Modifier.weight(1f).height(40.dp)
                        ) {
                            Icon(Icons.Default.Share, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Share", color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        TextButton(onClick = { showSaveDialog = false }) {
                            Text("Cancel", color = Color(0xFF94A3B8))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallRedactIconBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(9.dp),
        color = Color(0xFF152A35),
        border = BorderStroke(1.dp, Color(0xFF284656))
    ) {
        Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
    }
}
