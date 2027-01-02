package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.graphics.Paint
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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.docusnap.studio.core.*
import com.docusnap.studio.scan.rememberScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private enum class SlotTarget { FRONT, BACK, NEW_DOC }

@Composable
fun MultiCardScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    // Up to 5 completely isolated A4 sheets (Page 1..5); Page 1 can never be deleted!
    val sheets = remember { mutableStateListOf<SnapshotStateList<MultiDocRow>>(mutableStateListOf()) }
    var activeSheetIdx by remember { mutableIntStateOf(0) }
    val safeSheetIdx = activeSheetIdx.coerceIn(0, (sheets.size - 1).coerceAtLeast(0))
    val rows: SnapshotStateList<MultiDocRow> = sheets[safeSheetIdx]
    var nextId by remember { mutableLongStateOf(1L) }
    var selectedDocId by remember { mutableStateOf<Long?>(null) }

    var cutLines by remember { mutableStateOf(true) }
    var roundCorners by remember { mutableStateOf(true) }
    var largeFill by remember { mutableStateOf(false) }
    var dpi by remember { mutableIntStateOf(300) }
    var drawerExpanded by remember { mutableStateOf(false) }

    var showAddDialog by remember { mutableStateOf(false) }
    var showSlotDialogFor by remember { mutableStateOf<SlotTarget?>(null) }
    var pendingTarget by remember { mutableStateOf(SlotTarget.NEW_DOC) }
    var croppingBitmap by remember { mutableStateOf<Bitmap?>(null) }

    // PDF auto-slice state (reuses PdfCardSlicerEngine cleanly!)
    var pendingPdfType by remember { mutableStateOf(SlicerCardType.AADHAAR) }
    var lockedPdfFile by remember { mutableStateOf<File?>(null) }
    var showPasswordDialog by remember { mutableStateOf(false) }
    var passwordInput by remember { mutableStateOf("") }
    var passwordError by remember { mutableStateOf<String?>(null) }

    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }

    // Preview Zoom/Pan + Drag Magnetic Guides (invisible unless snapped during active drag!)
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var isDraggingDoc by remember { mutableStateOf(false) }
    var snapGuideX by remember { mutableStateOf<Float?>(null) } // A4 px X when snapped
    var snapGuideY by remember { mutableStateOf<Float?>(null) } // A4 px Y when snapped
    var snapGuideColor by remember { mutableStateOf(Color(0xFFFF4D4F)) } // Coral-red Photoshop guide

    fun assignBitmap(bmp: Bitmap, target: SlotTarget, secondBack: Bitmap? = null, customLabel: String? = null) {
        val g = MultiCardSheetEngine.geometry(largeFill)
        if (target == SlotTarget.NEW_DOC || selectedDocId == null || rows.none { it.id == selectedDocId }) {
            if (rows.size >= MAX_MULTI_DOCS) {
                EprintNotifier.notifyError("Max $MAX_MULTI_DOCS docs on A4")
                return
            }
            val id = nextId++
            val slotIdx = rows.size.coerceAtMost(MAX_MULTI_DOCS - 1)
            val newRow = MultiDocRow(
                id = id,
                label = customLabel ?: "Doc ${rows.size + 1}",
                front = bmp,
                back = secondBack,
                x = g.centerX,
                y = g.rowSlotYs[slotIdx]
            )
            rows.add(newRow)
            selectedDocId = id
        } else {
            val idx = rows.indexOfFirst { it.id == selectedDocId }
            if (idx >= 0) {
                val cur = rows[idx]
                rows[idx] = if (target == SlotTarget.BACK) cur.copy(back = bmp) else cur.copy(front = bmp)
            }
        }
    }

    val scanner = rememberScanner { uri ->
        scope.launch(Dispatchers.IO) {
            try {
                val bmp = loadBitmap(ctx, uri, 2200)
                withContext(Dispatchers.Main) { assignBitmap(bmp, pendingTarget) }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    EprintNotifier.notifyError("Cannot open image")
                }
            }
        }
    }

    val galleryPicker = rememberLauncherForActivityResult(PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val bmp = loadBitmap(ctx, uri, 2400)
                    withContext(Dispatchers.Main) { croppingBitmap = bmp }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        EprintNotifier.notifyError("Cannot open image")
                    }
                }
            }
        }
    }

    fun slicePdfAuto(file: File, type: SlicerCardType, password: String?) {
        isBusy = true
        busyLabel = "Auto-slicing ${type.name.lowercase().replaceFirstChar { it.uppercase() }} PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val page = PdfCardSlicerEngine.openAndRenderPage(
                    ctx = ctx,
                    sourceFile = file,
                    pageIndex = 0,
                    password = password,
                    maxLongSidePx = 3508
                )
                val (frontQuad, backQuad) = try {
                    PdfCardSlicerEngine.detectCardQuads(page.bitmap, type)
                } catch (e: Exception) {
                    page.bitmap.recycle()
                    throw e
                }
                val frontBmp: Bitmap?
                val backBmp: Bitmap?
                try {
                    frontBmp = PdfCardSlicerEngine.sliceCardFromPdfVector(
                        page.unlockedFile, 0, page.bitmap.width, page.bitmap.height, frontQuad, dpi
                    )
                    backBmp = PdfCardSlicerEngine.sliceCardFromPdfVector(
                        page.unlockedFile, 0, page.bitmap.width, page.bitmap.height, backQuad, dpi
                    )
                } finally {
                    page.bitmap.recycle()
                }
                withContext(Dispatchers.Main) {
                    isBusy = false
                    showPasswordDialog = false
                    passwordError = null
                    passwordInput = ""
                    lockedPdfFile = null
                    if (frontBmp != null) {
                        val lbl = when (type) {
                            SlicerCardType.AADHAAR -> "Aadhaar"
                            SlicerCardType.PAN -> "e-PAN"
                            SlicerCardType.VOTER -> "e-Voter"
                        }
                        assignBitmap(frontBmp, SlotTarget.NEW_DOC, secondBack = backBmp, customLabel = lbl)
                    } else {
                        backBmp?.recycle()
                        EprintNotifier.notifyError("Auto-slice failed")
                    }
                }
            } catch (_: PdfPasswordRequiredException) {
                withContext(Dispatchers.Main) {
                    val prev = lockedPdfFile
                    if (prev != null && prev != file) try { prev.delete() } catch (_: Exception) {}
                    isBusy = false
                    lockedPdfFile = file
                    passwordError = null
                    showPasswordDialog = true
                }
            } catch (_: PdfWrongPasswordException) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    passwordError = EprintLang.t("Wrong password — please try again.", "गलत पासवर्ड — फिर प्रयास करें।")
                    showPasswordDialog = true
                }
            } catch (_: OutOfMemoryError) {
                try { file.delete() } catch (_: Exception) {}
                System.gc()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    showPasswordDialog = false
                    lockedPdfFile = null
                    EprintNotifier.notifyError(EprintLang.t("PDF too large for memory", "PDF मेमोरी के लिए बहुत बड़ी है"))
                }
            } catch (_: Exception) {
                try { file.delete() } catch (_: Exception) {}
                withContext(Dispatchers.Main) {
                    isBusy = false
                    showPasswordDialog = false
                    lockedPdfFile = null
                    EprintNotifier.notifyError(EprintLang.t("Cannot open PDF", "PDF खुल नहीं सकी"))
                }
            }
        }
    }

    val pdfPicker = rememberLauncherForActivityResult(OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            isBusy = true
            busyLabel = "Opening PDF..."
            scope.launch(Dispatchers.IO) {
                try {
                    val tmp = PdfCardSlicerEngine.copyUriToTempPdf(ctx, uri, "multi")
                    slicePdfAuto(tmp, pendingPdfType, null)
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

    fun switchSheet(index: Int) {
        val clamped = index.coerceIn(0, (sheets.size - 1).coerceAtLeast(0))
        activeSheetIdx = clamped
        selectedDocId = sheets[clamped].firstOrNull()?.id
        zoom = 1f
        pan = Offset.Zero
        snapGuideX = null
        snapGuideY = null
        isDraggingDoc = false
    }

    fun addSheet() {
        if (sheets.size >= MAX_MULTI_SHEETS) {
            EprintNotifier.notifyError("Max $MAX_MULTI_SHEETS sheets")
            return
        }
        sheets.add(mutableStateListOf())
        switchSheet(sheets.lastIndex)
        EprintHaptics.confirm(view)
    }

    fun deleteSheet(index: Int) {
        // Page 1 (index 0) is strictly protected and can never be deleted!
        if (index <= 0 || index >= sheets.size) return
        sheets.removeAt(index)
        val fallback = (index - 1).coerceIn(0, (sheets.size - 1).coerceAtLeast(0))
        switchSheet(fallback)
        EprintHaptics.tick(view)
    }

    // Re-align helper when toggling Large Fill vs Exact CR-80
    fun toggleLargeFill() {
        largeFill = !largeFill
        sheets.forEach { sheet ->
            val aligned = MultiCardSheetEngine.autoAlignRows(sheet.toList(), largeFill)
            sheet.clear()
            sheet.addAll(aligned)
        }
    }

    fun exportJpg() {
        val allPages = sheets.map { it.toList() }
        val nonEmptyCount = allPages.count { it.isNotEmpty() }
        if (nonEmptyCount == 0) return
        isBusy = true
        busyLabel = if (nonEmptyCount > 1) "Saving $nonEmptyCount pages (${dpi} DPI)..." else "Saving ${dpi} DPI JPG..."
        scope.launch(Dispatchers.IO) {
            try {
                val uri = MultiCardSheetEngine.saveMultiPageJpg(ctx, allPages, cutLines, roundCorners, largeFill, dpi)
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

    fun exportPdf() {
        val allPages = sheets.map { it.toList() }
        val nonEmptyCount = allPages.count { it.isNotEmpty() }
        if (nonEmptyCount == 0) return
        isBusy = true
        busyLabel = if (nonEmptyCount > 1) "Saving $nonEmptyCount-page PDF..." else "Saving A4 PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val uri = MultiCardSheetEngine.saveMultiPagePdf(ctx, allPages, cutLines, roundCorners, largeFill)
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintNotifier.notifyPdfSaved(savedUri = uri)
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

    fun sharePdf() {
        val allPages = sheets.map { it.toList() }
        if (allPages.none { it.isNotEmpty() }) return
        isBusy = true
        busyLabel = "Preparing PDF to share..."
        scope.launch(Dispatchers.IO) {
            try {
                val file = MultiCardSheetEngine.writeMultiPagePdfToCache(ctx, allPages, cutLines, roundCorners, largeFill)
                withContext(Dispatchers.Main) {
                    isBusy = false
                    if (file != null) {
                        EprintHaptics.confirm(view)
                        EprintShareHelper.shareCacheFile(ctx, file, "application/pdf", "Share A4 PDF")
                    }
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

    fun printNow() {
        val allPages = sheets.map { it.toList() }
        if (allPages.none { it.isNotEmpty() }) return
        try {
            MultiCardSheetEngine.printMultiPageSheet(ctx, allPages, cutLines, roundCorners, largeFill)
        } catch (e: Exception) {
            EprintNotifier.notifyError("Print failed")
        }
    }

    // Reuse existing CropScreen cleanly with zoom loupe!
    val cropSrc = croppingBitmap
    if (cropSrc != null) {
        CropScreen(
            source = cropSrc,
            onCancel = { croppingBitmap = null },
            onAuto = {
                croppingBitmap = null
                scanner()
            },
            onDone = { cropped ->
                croppingBitmap = null
                assignBitmap(cropped, pendingTarget)
            }
        )
        return
    }

    BackHandler(onBack = onBack)

    val selectedRow = rows.firstOrNull { it.id == selectedDocId } ?: rows.firstOrNull()
    val g = remember(largeFill) { MultiCardSheetEngine.geometry(largeFill) }
    val hasAnyDocs = sheets.any { it.isNotEmpty() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Clean Spacious Top Bar (Page switcher & Add Sheet live cleanly in the ^ drawer!)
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
                Text(
                    EprintLang.t("Multi-Card Sheet", "मल्टी-कार्ड शीट"),
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 15.sp,
                    maxLines = 1
                )
                Text(
                    EprintLang.t(
                        "Page ${safeSheetIdx + 1}/${sheets.size}  •  ${rows.size}/$MAX_MULTI_DOCS Docs  •  ${if (largeFill) "Large" else "CR-80"}",
                        "पेज ${safeSheetIdx + 1}/${sheets.size}  •  ${rows.size}/$MAX_MULTI_DOCS कार्ड  •  ${if (largeFill) "बड़ा" else "CR-80"}"
                    ),
                    color = Color(0xFF2DD4BF),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            if (rows.isNotEmpty()) {
                Surface(
                    onClick = {
                        val aligned = MultiCardSheetEngine.autoAlignRows(rows.toList(), largeFill)
                        rows.clear()
                        rows.addAll(aligned)
                        snapGuideX = null; snapGuideY = null
                        EprintHaptics.tick(view)
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF142631),
                    border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.AutoAwesomeMosaic, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(14.dp))
                        Text("Align", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Interactive A4 Workspace (2-finger Pinch-Zoom + 1-finger Free Drag with Soft Magnetic Guides!)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            if (rows.isEmpty()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(28.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(82.dp)
                            .background(Brush.linearGradient(listOf(Color(0xFF14B8A6), Color(0xFF0F766E))), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.GridView, null, tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    Text(EprintLang.t("Multiple IDs on One A4", "एक A4 शीट पर कई ID कार्ड"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        EprintLang.t(
                            "Place up to 4 Front+Back documents (Aadhaar, PAN, Voter, DL) on a single 300 DPI A4 sheet with invisible Photoshop-style magnetic snap guides.",
                            "एक ही 300 DPI A4 शीट पर 4 फ्रंट+बैक कार्ड (आधार, PAN, वोटर, DL) मैग्नेटिक स्नैप गाइड के साथ सजाकर प्रिंट करें।"
                        ),
                        color = Color(0xFF94A3B8),
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = { showAddDialog = true },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
                    ) {
                        Icon(Icons.Default.AddCircleOutline, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(EprintLang.t("Add First Document", "पहला कार्ड जोड़ें"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            } else {
                val imageBmpCache = remember { java.util.WeakHashMap<Bitmap, ImageBitmap>() }
                val bmpMap = rows.associate { r ->
                    val fImg = r.front?.let { imageBmpCache.getOrPut(it) { it.asImageBitmap() } }
                    val bImg = r.back?.let { imageBmpCache.getOrPut(it) { it.asImageBitmap() } }
                    r.id to (fImg to bImg)
                }

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .pointerInput(safeSheetIdx, rows.size, largeFill) {
                            awaitEachGesture {
                                val firstDown = awaitFirstDown(requireUnconsumed = false)
                                val vw = size.width.toFloat()
                                val vh = size.height.toFloat()
                                if (vw <= 0f || vh <= 0f) return@awaitEachGesture

                                fun computeSheetRect(curZoom: Float, curPan: Offset): Triple<Float, Float, Float> {
                                    val fit = min(vw / A4W.toFloat(), vh / A4H.toFloat()) * 0.93f * curZoom
                                    val left = vw / 2f + curPan.x - (A4W * fit) / 2f
                                    val top = vh / 2f + curPan.y - (A4H * fit) / 2f
                                    return Triple(left, top, fit)
                                }

                                val (initLeft, initTop, initScale) = computeSheetRect(zoom, pan)
                                val downA4X = (firstDown.position.x - initLeft) / initScale
                                val downA4Y = (firstDown.position.y - initTop) / initScale

                                val cg = MultiCardSheetEngine.geometry(largeFill)
                                val hitIdx = rows.indexOfLast { r ->
                                    val w = if (r.back != null) cg.pairW else cg.cardW
                                    downA4X in (r.x - 40f)..(r.x + w + 40f) &&
                                        downA4Y in (r.y - 40f)..(r.y + cg.cardH + 40f)
                                }

                                val draggingId = if (hitIdx >= 0) rows[hitIdx].id else null
                                var dragGrabOffsetX = 0f
                                var dragGrabOffsetY = 0f
                                if (hitIdx >= 0) {
                                    selectedDocId = rows[hitIdx].id
                                    dragGrabOffsetX = downA4X - rows[hitIdx].x
                                    dragGrabOffsetY = downA4Y - rows[hitIdx].y
                                }

                                var didPinch = false
                                do {
                                    val ev = awaitPointerEvent()
                                    val pressed = ev.changes.filter { it.pressed }
                                    if (pressed.size >= 2) {
                                        didPinch = true
                                        isDraggingDoc = false
                                        snapGuideX = null
                                        snapGuideY = null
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
                                            val maxX = vw * (newZ - 1f) * 0.65f + 80f
                                            val maxY = vh * (newZ - 1f) * 0.65f + 80f
                                            pan = Offset(
                                                (pan.x + p.x + adj.x).coerceIn(-maxX, maxX),
                                                (pan.y + p.y + adj.y).coerceIn(-maxY, maxY)
                                            )
                                        }
                                        ev.changes.forEach { it.consume() }
                                    } else if (pressed.size == 1 && !didPinch) {
                                        val ch = pressed.first()
                                        if (draggingId != null) {
                                            val curIdx = rows.indexOfFirst { it.id == draggingId }
                                            if (curIdx >= 0) {
                                                isDraggingDoc = true
                                                val (sLeft, sTop, sScale) = computeSheetRect(zoom, pan)
                                                val rawX = (ch.position.x - sLeft) / sScale - dragGrabOffsetX
                                                val rawY = (ch.position.y - sTop) / sScale - dragGrabOffsetY
                                                val curRow = rows[curIdx]
                                                val activeW = if (curRow.back != null) cg.pairW else cg.cardW

                                                // Photoshop-style soft magnetic invisible guides!
                                                val snapThresh = 36f // ~3 mm soft pull
                                                var targetX = rawX
                                                var guideX: Float? = null
                                                val rowCenterX = rawX + activeW / 2f
                                                val pageCenterX = A4W / 2f
                                                if (abs(rowCenterX - pageCenterX) < snapThresh) {
                                                    targetX = pageCenterX - activeW / 2f
                                                    guideX = pageCenterX
                                                }

                                                var targetY = rawY
                                                var guideY: Float? = null
                                                var guideCol = Color(0xFFFF4D4F)

                                                // Invisible 4 balanced horizontal row slots
                                                for (slotY in cg.rowSlotYs) {
                                                    if (abs(rawY - slotY) < snapThresh) {
                                                        targetY = slotY
                                                        guideY = slotY
                                                        guideCol = Color(0xFFFF4D4F)
                                                        break
                                                    }
                                                }
                                                // Neighbor row edge alignment (if not already snapped to slot)
                                                if (guideY == null) {
                                                    for (other in rows) {
                                                        if (other.id == draggingId) continue
                                                        if (abs(rawY - other.y) < snapThresh) {
                                                            targetY = other.y
                                                            guideY = other.y
                                                            guideCol = Color(0xFF2DD4BF)
                                                            break
                                                        }
                                                    }
                                                }

                                                val (cx, cy) = MultiCardSheetEngine.clampRow(curRow, targetX, targetY, largeFill)
                                                rows[curIdx] = curRow.copy(x = cx, y = cy)
                                                if ((guideX != null && guideX != snapGuideX) || (guideY != null && guideY != snapGuideY)) {
                                                    EprintHaptics.tick(view)
                                                }
                                                snapGuideX = guideX
                                                snapGuideY = guideY
                                                snapGuideColor = guideCol
                                                ch.consume()
                                            }
                                        } else if (zoom > 1.02f) {
                                            val d = ch.position - ch.previousPosition
                                            val maxX = vw * (zoom - 1f) * 0.65f + 80f
                                            val maxY = vh * (zoom - 1f) * 0.65f + 80f
                                            pan = Offset(
                                                (pan.x + d.x).coerceIn(-maxX, maxX),
                                                (pan.y + d.y).coerceIn(-maxY, maxY)
                                            )
                                            ch.consume()
                                        }
                                    }
                                } while (ev.changes.any { it.pressed })

                                // Hide magnetic guides instantly once user lifts finger!
                                isDraggingDoc = false
                                snapGuideX = null
                                snapGuideY = null
                            }
                        }
                ) {
                    val fit = min(size.width / A4W.toFloat(), size.height / A4H.toFloat()) * 0.93f * zoom
                    val sheetW = A4W * fit
                    val sheetH = A4H * fit
                    val sLeft = size.width / 2f + pan.x - sheetW / 2f
                    val sTop = size.height / 2f + pan.y - sheetH / 2f

                    // White A4 Paper
                    drawRect(color = Color.White, topLeft = Offset(sLeft, sTop), size = Size(sheetW, sheetH))

                    val rPx = if (roundCorners) g.cornerRadius * fit else 0f
                    val dashEffect = PathEffect.dashPathEffect(floatArrayOf(12f * fit.coerceAtLeast(0.4f), 8f * fit.coerceAtLeast(0.4f)))

                    // Draw each document row
                    rows.forEach { row ->
                        val imgs = bmpMap[row.id]
                        val fImg = imgs?.first
                        val bImg = imgs?.second
                        val rx = sLeft + row.x * fit
                        val ry = sTop + row.y * fit
                        val cw = g.cardW * fit
                        val ch = g.cardH * fit

                        fun drawOne(img: ImageBitmap, lx: Float, ly: Float) {
                            val clipPath = Path().apply {
                                addRoundRect(
                                    androidx.compose.ui.geometry.RoundRect(
                                        lx, ly, lx + cw, ly + ch,
                                        CornerRadius(rPx, rPx)
                                    )
                                )
                            }
                            drawContext.canvas.save()
                            drawContext.canvas.clipPath(clipPath)
                            drawImage(
                                image = img,
                                dstOffset = IntOffset(lx.roundToInt(), ly.roundToInt()),
                                dstSize = IntSize(cw.roundToInt().coerceAtLeast(1), ch.roundToInt().coerceAtLeast(1))
                            )
                            drawContext.canvas.restore()
                            if (cutLines) {
                                drawRoundRect(
                                    color = Color(0xFF64748B),
                                    topLeft = Offset(lx, ly),
                                    size = Size(cw, ch),
                                    cornerRadius = CornerRadius(rPx, rPx),
                                    style = Stroke(width = 1.2f, pathEffect = dashEffect)
                                )
                            }
                        }

                        if (fImg != null) drawOne(fImg, rx, ry)
                        if (bImg != null) drawOne(bImg, rx + (g.cardW + g.gapX) * fit, ry)

                        // Soft selection box ONLY on-screen (never printed)
                        if (selectedRow?.id == row.id) {
                            val pairWidthPx = (if (bImg != null) g.pairW else g.cardW) * fit
                            drawRoundRect(
                                color = Color(0xFF0D9488),
                                topLeft = Offset(rx - 4f, ry - 4f),
                                size = Size(pairWidthPx + 8f, ch + 8f),
                                cornerRadius = CornerRadius((rPx + 4f), (rPx + 4f)),
                                style = Stroke(width = if (isDraggingDoc) 2.5f else 1.6f)
                            )
                        }
                    }

                    // Photoshop-style flashing magnetic guide lines (ONLY visible while snapped during drag!)
                    snapGuideX?.let { gx ->
                        val sx = sLeft + gx * fit
                        drawLine(
                            color = snapGuideColor,
                            start = Offset(sx, sTop),
                            end = Offset(sx, sTop + sheetH),
                            strokeWidth = 2.2f
                        )
                    }
                    snapGuideY?.let { gy ->
                        val sy = sTop + gy * fit
                        drawLine(
                            color = snapGuideColor,
                            start = Offset(sLeft, sy),
                            end = Offset(sLeft + sheetW, sy),
                            strokeWidth = 2.2f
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
                        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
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
            }

            if (isBusy) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xE60A141A),
                    border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF2DD4BF))
                        Text(busyLabel, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Bottom Controls
        // Sleek Collapsible Bottom Control Drawer (^ / v)
        // Always visible: [+ Add] [JPG] [PDF] [Print] [Share]
        // Inside ^ drawer: Sheets (1..5 + Add Sheet + safe Del), Selected Doc tools, Cut/Round/CR-80, DPI
        EprintExpandableDrawer(
            expanded = drawerExpanded,
            onToggle = {
                drawerExpanded = !drawerExpanded
                EprintHaptics.tick(view)
            },
            drawerLabel = "Sheet ${safeSheetIdx + 1}/${sheets.size} • ${dpi} DPI • ${if (cutLines) "Cut ON" else "Cut OFF"}",
            expandedContent = {
                // Sheet / Page Manager (+ Add Sheet + numbered pills 1..5 + Del active P2..P5)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val canAddSheet = sheets.size < MAX_MULTI_SHEETS
                    Surface(
                        onClick = { addSheet() },
                        enabled = canAddSheet,
                        shape = RoundedCornerShape(8.dp),
                        color = if (canAddSheet) Color(0xFF0F766E) else Color(0xFF1A2E38),
                        border = BorderStroke(1.dp, if (canAddSheet) Color(0xFF2DD4BF) else Color(0xFF334E5C))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(Icons.Default.NoteAdd, null, tint = if (canAddSheet) Color.White else Color(0xFF64748B), modifier = Modifier.size(13.dp))
                            Text(
                                if (canAddSheet) "Add Sheet" else "5/5",
                                color = if (canAddSheet) Color.White else Color(0xFF64748B),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    sheets.forEachIndexed { idx, sheetList ->
                        val active = idx == safeSheetIdx
                        Surface(
                            onClick = { switchSheet(idx); EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(999.dp),
                            color = if (active) Color(0xFF2DD4BF) else Color(0xFF152A35),
                            border = BorderStroke(
                                1.dp,
                                if (active) Color(0xFF99F6E4)
                                else if (sheetList.isNotEmpty()) Color(0xFF0F766E)
                                else Color(0xFF284656)
                            )
                        ) {
                            Box(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    "${idx + 1}",
                                    color = if (active) Color(0xFF042F2E) else Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    // Page 1 strictly undeletable!
                    if (safeSheetIdx > 0) {
                        Surface(
                            onClick = { deleteSheet(safeSheetIdx) },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFEF4444).copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.55f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Icon(Icons.Default.DeleteOutline, "Delete Page", tint = Color(0xFFF87171), modifier = Modifier.size(13.dp))
                                Text("P${safeSheetIdx + 1}", color = Color(0xFFF87171), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Doc pills row (Doc 1..4)
                if (rows.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        rows.forEachIndexed { idx, row ->
                            val sel = selectedRow?.id == row.id
                            Surface(
                                onClick = { selectedDocId = row.id },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                                border = BorderStroke(if (sel) 1.5.dp else 1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 5.dp, horizontal = 4.dp), contentAlignment = Alignment.Center) {
                                    Text("${idx + 1}. ${row.label}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                            }
                        }
                    }
                }

                // Selected Doc Actions (Edit Front / Edit Back / Swap / Delete)
                if (selectedRow != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            onClick = { showSlotDialogFor = SlotTarget.FRONT },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text(if (selectedRow.front != null) "Edit Front" else "+ Front", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Surface(
                            onClick = { showSlotDialogFor = SlotTarget.BACK },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text(if (selectedRow.back != null) "Edit Back" else "+ Back", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Surface(
                            onClick = {
                                val idx = rows.indexOfFirst { it.id == selectedRow.id }
                                if (idx >= 0) {
                                    rows[idx] = selectedRow.copy(front = selectedRow.back, back = selectedRow.front)
                                    EprintHaptics.tick(view)
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656))
                        ) {
                            Box(Modifier.padding(horizontal = 9.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.SwapHoriz, "Swap Front/Back", tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                        Surface(
                            onClick = {
                                rows.removeAll { it.id == selectedRow.id }
                                selectedDocId = rows.firstOrNull()?.id
                                EprintHaptics.tick(view)
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFEF4444).copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.55f))
                        ) {
                            Box(Modifier.padding(horizontal = 9.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.DeleteOutline, "Delete Document", tint = Color(0xFFF87171), modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }

                // Print Format Options (Cut Line / Round 3mm / CR-80 vs Large)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = { cutLines = !cutLines; EprintHaptics.tick(view) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (cutLines) Color(0xFF0F766E) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (cutLines) Color(0xFF2DD4BF) else Color(0xFF284656)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                            Text(if (cutLines) "Cut: ON" else "Cut: OFF", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Surface(
                        onClick = { roundCorners = !roundCorners; EprintHaptics.tick(view) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (roundCorners) Color(0xFF0284C7) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (roundCorners) Color(0xFF7DD3FC) else Color(0xFF284656)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                            Text(if (roundCorners) "Round 3mm" else "Square", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Surface(
                        onClick = { toggleLargeFill(); EprintHaptics.tick(view) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (largeFill) Color(0xFFF59E0B) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (largeFill) Color(0xFFFDE68A) else Color(0xFF284656)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                            Text(
                                if (largeFill) "Large Fill" else "CR-80 Exact",
                                color = if (largeFill) Color(0xFF1C1917) else Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // DPI selector row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("DPI", color = Color(0xFF94A3B8), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    MultiCardSheetEngine.dpiOptions.forEach { d ->
                        val sel = dpi == d
                        Surface(
                            onClick = { dpi = d; EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(7.dp),
                            color = if (sel) Color(0xFFF59E0B) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (sel) Color(0xFFFDE68A) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 5.dp), contentAlignment = Alignment.Center) {
                                Text("$d", color = if (sel) Color(0xFF1C1917) else Color.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                    }
                }
            },
            primaryContent = {
                // Always-visible clean slim action bar
                if (rows.size < MAX_MULTI_DOCS) {
                    Surface(
                        onClick = { showAddDialog = true },
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF2DD4BF),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(Icons.Default.Add, null, tint = Color(0xFF042F2E), modifier = Modifier.size(16.dp))
                            Text("Add", color = Color(0xFF042F2E), fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
                Button(
                    onClick = { exportJpg() },
                    enabled = hasAnyDocs && !isBusy,
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1f).height(36.dp)
                ) {
                    Text("JPG", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                }
                Button(
                    onClick = { exportPdf() },
                    enabled = hasAnyDocs && !isBusy,
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1f).height(36.dp)
                ) {
                    Text("PDF", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                }
                Button(
                    onClick = { printNow() },
                    enabled = hasAnyDocs && !isBusy,
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7), contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1f).height(36.dp)
                ) {
                    Text("Print", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                }
                Surface(
                    onClick = { if (hasAnyDocs && !isBusy) sharePdf() },
                    shape = RoundedCornerShape(9.dp),
                    color = if (hasAnyDocs) Color(0xFF1A3A4A) else Color(0xFF152A35),
                    border = BorderStroke(1.dp, if (hasAnyDocs) Color(0xFF2DD4BF) else Color(0xFF284656)),
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = "Share PDF",
                            tint = if (hasAnyDocs) Color(0xFF2DD4BF) else Color(0xFF64748B),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        )
    }

    // "+ Add Document" Picker Dialog (Camera / Gallery / Auto-Slice PDF)
    if (showAddDialog) {
        Dialog(onDismissRequest = { showAddDialog = false }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF13242E),
                border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Add Document (${rows.size + 1}/$MAX_MULTI_DOCS)", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    Text("Pick how to add this ID card — existing documents stay untouched.", color = Color(0xFF94A3B8), fontSize = 11.5.sp)

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                showAddDialog = false
                                pendingTarget = SlotTarget.NEW_DOC
                                scanner()
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.DocumentScanner, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Camera", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = {
                                showAddDialog = false
                                pendingTarget = SlotTarget.NEW_DOC
                                galleryPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF2DD4BF)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Gallery", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    HorizontalDivider(color = Color(0xFF254454))
                    Text("Auto-Slice Front & Back from PDF", color = Color(0xFF2DD4BF), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "e-Aadhaar" to SlicerCardType.AADHAAR,
                            "e-PAN" to SlicerCardType.PAN,
                            "e-Voter" to SlicerCardType.VOTER
                        ).forEach { (label, type) ->
                            Surface(
                                onClick = {
                                    showAddDialog = false
                                    pendingPdfType = type
                                    pdfPicker.launch(arrayOf("application/pdf"))
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF1A3A4A),
                                border = BorderStroke(1.dp, Color(0xFF2DD4BF).copy(alpha = 0.65f)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                                    Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Slot Replace / Add Back Dialog
    val slotTarget = showSlotDialogFor
    if (slotTarget != null) {
        Dialog(onDismissRequest = { showSlotDialogFor = null }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF13242E),
                border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (slotTarget == SlotTarget.BACK) "Add / Replace Back Side" else "Add / Replace Front Side",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.5.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                showSlotDialogFor = null
                                pendingTarget = slotTarget
                                scanner()
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.DocumentScanner, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Camera", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                showSlotDialogFor = null
                                pendingTarget = slotTarget
                                galleryPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF2DD4BF)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Gallery", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }

    // PDF Password Unlock Dialog
    if (showPasswordDialog && lockedPdfFile != null) {
        var showPw by remember { mutableStateOf(false) }
        val hint = when (pendingPdfType) {
            SlicerCardType.AADHAAR -> "Hint: First 4 letters of name (CAPITALS) + Birth Year (e.g. RAMK1995)"
            SlicerCardType.PAN -> "Hint: Date of Birth as DDMMYYYY (e.g. 15081995)"
            SlicerCardType.VOTER -> "Enter PDF password"
        }
        val cancelPw = {
            try { lockedPdfFile?.delete() } catch (_: Exception) {}
            lockedPdfFile = null
            showPasswordDialog = false
            passwordInput = ""
            passwordError = null
        }
        Dialog(onDismissRequest = cancelPw) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF13242E),
                border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Unlock PDF", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    Text(hint, color = Color(0xFF94A3B8), fontSize = 11.sp)
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it; passwordError = null },
                        label = { Text("Password", color = Color(0xFF2DD4BF)) },
                        singleLine = true,
                        visualTransformation = if (showPw) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPw = !showPw }) {
                                Icon(
                                    if (showPw) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showPw) "Hide" else "Show",
                                    tint = Color(0xFF2DD4BF)
                                )
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF2DD4BF),
                            unfocusedBorderColor = Color(0xFF64748B)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    passwordError?.let {
                        Text(it, color = Color(0xFFF87171), fontSize = 11.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = cancelPw, modifier = Modifier.weight(1f)) {
                            Text("Cancel", color = Color(0xFFCBD5E1))
                        }
                        Button(
                            enabled = !isBusy && passwordInput.isNotBlank(),
                            onClick = {
                                val f = lockedPdfFile ?: return@Button
                                val trimmed = passwordInput.trim()
                                if (trimmed.isEmpty()) {
                                    passwordError = "Enter password"
                                } else {
                                    slicePdfAuto(f, pendingPdfType, trimmed)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Unlock", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
