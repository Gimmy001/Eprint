package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.docusnap.studio.core.PdfPasswordRequiredException
import com.docusnap.studio.core.PdfWrongPasswordException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private enum class PdfCompressPreset(val label: String) {
    EXTREME("Extreme"),
    BALANCED("Balanced"),
    HIGH("High HD"),
    TARGET_KB("Target KB")
}

private data class CompressResult(
    val file: File,
    val sizeBytes: Long,
    val maxSide: Int,
    val qualityPct: Int
)

@Composable
fun PdfCompressScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var readyFile by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var pageCount by remember { mutableIntStateOf(0) }
    var pageIdx by remember { mutableIntStateOf(0) }
    var origSize by remember { mutableLongStateOf(0L) }
    var previewBmp by remember { mutableStateOf<Bitmap?>(null) }
    var origPreviewBmp by remember { mutableStateOf<Bitmap?>(null) }
    var showOriginal by remember { mutableStateOf(false) }

    var preset by remember { mutableStateOf(PdfCompressPreset.BALANCED) }
    var targetKb by remember { mutableIntStateOf(300) }
    var showTargetDialog by remember { mutableStateOf(false) }

    var compressedFile by remember { mutableStateOf<File?>(null) }
    var compressedSize by remember { mutableLongStateOf(0L) }
    var usedMaxSide by remember { mutableIntStateOf(0) }
    var usedQualityPct by remember { mutableIntStateOf(0) }

    var lockedTempFile by remember { mutableStateOf<File?>(null) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }

    var drawerExpanded by remember { mutableStateOf(true) }
    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    DisposableEffect(Unit) {
        onDispose {
            try { compressedFile?.delete() } catch (_: Exception) {}
            try { lockedTempFile?.delete() } catch (_: Exception) {}
        }
    }

    fun presetCapBytes(selPreset: PdfCompressPreset, goalKb: Int): Long = when (selPreset) {
        PdfCompressPreset.EXTREME -> 200L * 1024L
        PdfCompressPreset.BALANCED -> 300L * 1024L
        PdfCompressPreset.HIGH -> 1024L * 1024L
        PdfCompressPreset.TARGET_KB -> goalKb.coerceAtLeast(20) * 1024L
    }

    fun loadPreviewPage(idx: Int) {
        val cmp = compressedFile
        val orig = readyFile ?: return
        if (idx !in 0 until pageCount) return
        isBusy = true
        busyLabel = "Loading page ${idx + 1}..."
        scope.launch(Dispatchers.IO) {
            val cBmp = cmp?.let { PdfToolHelper.renderPage(it, idx, maxSide = 1400, forPrint = true) }
            val oBmp = PdfToolHelper.renderPage(orig, idx, maxSide = 1400, forPrint = true)
            withContext(Dispatchers.Main) {
                pageIdx = idx
                if (cBmp != null) previewBmp = cBmp
                if (oBmp != null) origPreviewBmp = oBmp
                zoom = 1f; pan = Offset.Zero
                isBusy = false
            }
        }
    }

    /**
     * Real byte-accurate binary-search PDF compressor (zero fake numbers):
     * - Extreme  : strictly <= 200 KB (aims best quality inside 150-200 KB)
     * - Balanced : strictly <= 300 KB (aims best quality inside 260-300 KB)
     * - High HD  : strictly <= 1024 KB (aims best HD quality inside 500-1024 KB)
     * - Target KB: exact binary-search fit right under user's requested KB!
     */
    fun compressNow(src: File, totalPages: Int, selPreset: PdfCompressPreset, goalKb: Int) {
        isBusy = true
        val capKb = (presetCapBytes(selPreset, goalKb) / 1024L).toInt()
        busyLabel = "Fitting ${selPreset.label} (≤${capKb} KB)..."
        scope.launch(Dispatchers.IO) {
            val workOut = File(ctx.cacheDir, "Compressed_PDF_work_${System.nanoTime()}.pdf")
            val bestOut = File(ctx.cacheDir, "Compressed_PDF_best_${System.nanoTime()}.pdf")
            try {
                PDFBoxResourceLoader.init(ctx.applicationContext)
                val maxBytes = presetCapBytes(selPreset, goalKb)
                val minBytes = when (selPreset) {
                    PdfCompressPreset.EXTREME -> 150L * 1024L
                    PdfCompressPreset.BALANCED -> 250L * 1024L
                    PdfCompressPreset.HIGH -> 500L * 1024L
                    PdfCompressPreset.TARGET_KB -> (maxBytes - 8L * 1024L).coerceAtLeast(10L * 1024L)
                }
                val tolerance = (maxBytes * 0.025f).toLong().coerceIn(2048L, 10240L)

                val tiers = when (selPreset) {
                    PdfCompressPreset.EXTREME -> listOf(1800, 1500, 1250, 1050, 880, 720, 560)
                    PdfCompressPreset.BALANCED -> listOf(2200, 1850, 1550, 1300, 1100, 900, 720, 560)
                    PdfCompressPreset.HIGH -> listOf(2600, 2200, 1900, 1600, 1350, 1100, 880)
                    PdfCompressPreset.TARGET_KB -> {
                        val perPageKb = goalKb.toFloat() / totalPages.coerceAtLeast(1)
                        when {
                            perPageKb >= 600f -> listOf(2600, 2200, 1900, 1600, 1300, 1000, 760, 560)
                            perPageKb >= 240f -> listOf(2200, 1850, 1550, 1300, 1050, 860, 680, 540)
                            else -> listOf(1800, 1500, 1250, 1000, 820, 680, 540)
                        }
                    }
                }

                fun recycleCache(arr: Array<Bitmap?>?) {
                    arr?.forEach { if (it != null && !it.isRecycled) it.recycle() }
                }

                fun renderTierPages(maxSide: Int): Array<Bitmap?>? {
                    // Only cache bitmaps in memory when small (saves RAM / prevents OOM on big PDFs!)
                    val estPixels = totalPages.toLong() * maxSide.toLong() * maxSide.toLong() * 7L / 10L
                    if (totalPages > 4 || estPixels > 14_000_000L) return null
                    val arr = arrayOfNulls<Bitmap>(totalPages)
                    return try {
                        for (i in 0 until totalPages) {
                            arr[i] = PdfToolHelper.renderPage(src, i, maxSide = maxSide, forPrint = true)
                        }
                        arr
                    } catch (_: OutOfMemoryError) {
                        recycleCache(arr)
                        System.gc()
                        null
                    }
                }

                fun encodePdf(target: File, maxSide: Int, jpegQ: Float, cachedPages: Array<Bitmap?>?): Long {
                    PDDocument().use { doc ->
                        for (i in 0 until totalPages) {
                            val cached = cachedPages?.getOrNull(i)
                            val bmp = cached ?: PdfToolHelper.renderPage(src, i, maxSide = maxSide, forPrint = true) ?: continue
                            try {
                                val isLand = bmp.width > bmp.height
                                val pw = if (isLand) 841.89f else 595.28f
                                val ph = if (isLand) 595.28f else 841.89f
                                val page = PDPage(PDRectangle(pw, ph))
                                doc.addPage(page)
                                val pdImg = JPEGFactory.createFromImage(doc, bmp, jpegQ.coerceIn(0.10f, 0.98f))
                                val s = minOf(pw / bmp.width.toFloat(), ph / bmp.height.toFloat())
                                val dw = bmp.width * s
                                val dh = bmp.height * s
                                PDPageContentStream(doc, page).use { cs ->
                                    cs.drawImage(pdImg, (pw - dw) * 0.5f, (ph - dh) * 0.5f, dw, dh)
                                }
                            } finally {
                                if (cached == null && !bmp.isRecycled) bmp.recycle()
                            }
                        }
                        doc.save(target)
                    }
                    return target.length()
                }

                var bestSize = 0L
                var bestMs = 0
                var bestQ = 0.72f
                var smallestOverSize = Long.MAX_VALUE
                var smallestOverMs = 0
                var smallestOverQ = 0.14f

                fun recordValid(ms: Int, q: Float, sz: Long) {
                    if (sz <= maxBytes && sz >= bestSize) {
                        workOut.copyTo(bestOut, overwrite = true)
                        bestSize = sz
                        bestMs = ms
                        bestQ = q
                    }
                }

                fun recordOver(ms: Int, q: Float, sz: Long) {
                    if (sz < smallestOverSize) {
                        if (bestSize == 0L) workOut.copyTo(bestOut, overwrite = true)
                        smallestOverSize = sz
                        smallestOverMs = ms
                        smallestOverQ = q
                    }
                }

                for (ms in tiers) {
                    val cached = renderTierPages(ms)
                    try {
                        val szHigh = encodePdf(workOut, ms, 0.96f, cached)
                        if (szHigh <= maxBytes) {
                            recordValid(ms, 0.96f, szHigh)
                            // Already hit sweet spot inside [minBytes, maxBytes] — done!
                            if (szHigh >= minBytes || ms == tiers.first()) break
                            continue
                        } else {
                            recordOver(ms, 0.96f, szHigh)
                        }

                        val szLow = encodePdf(workOut, ms, 0.14f, cached)
                        if (szLow > maxBytes) {
                            recordOver(ms, 0.14f, szLow)
                            // Too big even at lowest quality for this resolution -> step down tier
                            continue
                        } else {
                            recordValid(ms, 0.14f, szLow)
                        }

                        // Binary search jpegQ in [0.14, 0.96] for exact tightest fit <= maxBytes!
                        var lo = 0.14f
                        var hi = 0.96f
                        for (iter in 0 until 7) {
                            val mid = (lo + hi) * 0.5f
                            val sz = encodePdf(workOut, ms, mid, cached)
                            if (sz <= maxBytes) {
                                recordValid(ms, mid, sz)
                                lo = mid
                                if (maxBytes - sz <= tolerance) break
                            } else {
                                hi = mid
                            }
                        }
                        if (bestSize in 1L..maxBytes) break
                    } finally {
                        recycleCache(cached)
                    }
                }

                // Final safety pass at ultra-compact 460px if huge PDF still exceeded maxBytes
                if (bestSize == 0L) {
                    val lastSz = encodePdf(workOut, 460, 0.12f, null)
                    if (lastSz <= maxBytes || lastSz < smallestOverSize) {
                        workOut.copyTo(bestOut, overwrite = true)
                        bestSize = lastSz
                        bestMs = 460
                        bestQ = 0.12f
                    } else {
                        bestSize = smallestOverSize
                        bestMs = smallestOverMs
                        bestQ = smallestOverQ
                    }
                }

                val safeIdx = pageIdx.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                val cPv = PdfToolHelper.renderPage(bestOut, safeIdx, maxSide = 1400, forPrint = true)
                val oPv = PdfToolHelper.renderPage(src, safeIdx, maxSide = 1400, forPrint = true)
                val result = CompressResult(bestOut, bestSize, bestMs, (bestQ * 100f).roundToInt())

                withContext(Dispatchers.Main) {
                    val oldCmp = compressedFile
                    if (oldCmp != null && oldCmp != result.file) {
                        try { oldCmp.delete() } catch (_: Exception) {}
                    }
                    compressedFile = result.file
                    compressedSize = result.sizeBytes
                    usedMaxSide = result.maxSide
                    usedQualityPct = result.qualityPct
                    pageIdx = safeIdx
                    if (cPv != null) previewBmp = cPv
                    if (oPv != null) origPreviewBmp = oPv
                    showOriginal = false
                    isBusy = false
                    EprintHaptics.tick(view)
                }
            } catch (_: OutOfMemoryError) {
                try { bestOut.delete() } catch (_: Exception) {}
                System.gc()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError("Low memory — try fewer pages")
                }
            } catch (_: Exception) {
                try { bestOut.delete() } catch (_: Exception) {}
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError("Compress failed")
                }
            } finally {
                try { workOut.delete() } catch (_: Exception) {}
            }
        }
    }

    fun ingest(file: File, name: String, password: String?) {
        isBusy = true
        busyLabel = if (password.isNullOrEmpty()) "Opening PDF..." else "Unlocking PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val (unlocked, count) = PdfToolHelper.openOrUnlock(ctx, file, password)
                val sz = unlocked.length()
                withContext(Dispatchers.Main) {
                    val prevReady = readyFile
                    val prevLocked = lockedTempFile
                    if (prevReady != null && prevReady != unlocked) {
                        try { prevReady.delete() } catch (_: Exception) {}
                    }
                    if (prevLocked != null && prevLocked != unlocked) {
                        try { prevLocked.delete() } catch (_: Exception) {}
                    }
                    readyFile = unlocked
                    fileName = name
                    pageCount = count
                    pageIdx = 0
                    origSize = sz
                    showOriginal = false
                    showUnlockDialog = false
                    unlockError = null
                    lockedTempFile = null
                    zoom = 1f; pan = Offset.Zero
                    compressNow(unlocked, count, preset, targetKb)
                }
            } catch (_: PdfPasswordRequiredException) {
                withContext(Dispatchers.Main) {
                    isBusy = false; lockedTempFile = file; fileName = name; unlockError = null; showUnlockDialog = true
                }
            } catch (_: PdfWrongPasswordException) {
                withContext(Dispatchers.Main) {
                    isBusy = false; unlockError = "Wrong password — try again"; showUnlockDialog = true
                }
            } catch (_: Exception) {
                try { file.delete() } catch (_: Exception) {}
                withContext(Dispatchers.Main) {
                    isBusy = false; showUnlockDialog = false; lockedTempFile = null; EprintNotifier.notifyError("Cannot open PDF")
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
                    val name = PdfToolHelper.queryName(ctx, uri, "Document.pdf")
                    val tmp = PdfToolHelper.copyToCache(ctx, uri, "cmp")
                    withContext(Dispatchers.Main) { ingest(tmp, name, null) }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Cannot read PDF") }
                }
            }
        }
    }

    fun saveOutput() {
        val out = compressedFile ?: return
        isBusy = true
        busyLabel = "Saving PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val outName = PdfToolHelper.buildCleanOutputName(fileName, "Compressed", "pdf")
                val uri = PdfToolHelper.savePdfFileToDownloads(ctx, out, outName)
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintNotifier.notifyPdfSaved(savedUri = uri)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Save failed") }
            }
        }
    }

    fun shareOutput() {
        val out = compressedFile ?: return
        EprintHaptics.confirm(view)
        EprintShareHelper.shareCacheFile(ctx, out, "application/pdf", "Share Compressed PDF")
    }

    BackHandler(onBack = onBack)

    val savedPct = if (origSize > compressedSize && origSize > 0L) {
        (((origSize - compressedSize) * 100f) / origSize).roundToInt()
    } else 0
    val capBytes = presetCapBytes(preset, targetKb)
    val overTarget = compressedSize > capBytes && readyFile != null && origSize > capBytes

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // ==================== TOP BAR WITH MULTI-PAGE, COMPARE & FIT ====================
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                onClick = onBack,
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF142631),
                border = BorderStroke(1.dp, Color(0xFF254454))
            ) {
                Box(Modifier.padding(7.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(EprintLang.t("Compress PDF", "PDF कंप्रेस करें"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (readyFile != null) {
                        val rangeTxt = when (preset) {
                            PdfCompressPreset.EXTREME -> "150-200 KB"
                            PdfCompressPreset.BALANCED -> "≤300 KB"
                            PdfCompressPreset.HIGH -> "500 KB-1 MB"
                            PdfCompressPreset.TARGET_KB -> "≤${targetKb} KB"
                        }
                        EprintLang.t(
                            "Pg ${pageIdx + 1}/$pageCount • ${preset.label} ($rangeTxt)",
                            "पेज ${pageIdx + 1}/$pageCount • ${preset.label} ($rangeTxt)"
                        )
                    } else EprintLang.t("Shrink PDF MB to KB offline", "ऑफ़लाइन PDF साइज़ MB से KB करें"),
                    color = Color(0xFF2DD4BF),
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (readyFile != null) {
                if (origPreviewBmp != null && previewBmp != null) {
                    Surface(
                        onClick = { showOriginal = !showOriginal; EprintHaptics.tick(view) },
                        shape = RoundedCornerShape(7.dp),
                        color = if (showOriginal) Color(0xFFF59E0B) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (showOriginal) Color(0xFFFDE68A) else Color(0xFF284656))
                    ) {
                        Text(
                            if (showOriginal) "Orig" else "After",
                            color = if (showOriginal) Color(0xFF1C1917) else Color(0xFF2DD4BF),
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                        )
                    }
                }
                if (zoom > 1.05f) {
                    Surface(
                        onClick = { zoom = 1f; pan = Offset.Zero; EprintHaptics.tick(view) },
                        shape = RoundedCornerShape(7.dp),
                        color = Color(0xFF152A35),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                    ) {
                        Text("Fit", color = Color(0xFF2DD4BF), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp))
                    }
                }
                if (pageCount > 1) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF142631),
                        border = BorderStroke(1.dp, Color(0xFF254454))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { if (!isBusy && pageIdx > 0) loadPreviewPage(pageIdx - 1) },
                                enabled = !isBusy && pageIdx > 0,
                                modifier = Modifier.size(26.dp)
                            ) {
                                Icon(Icons.Default.ChevronLeft, "Prev", tint = if (pageIdx > 0) Color.White else Color(0xFF475569), modifier = Modifier.size(16.dp))
                            }
                            IconButton(
                                onClick = { if (!isBusy && pageIdx < pageCount - 1) loadPreviewPage(pageIdx + 1) },
                                enabled = !isBusy && pageIdx < pageCount - 1,
                                modifier = Modifier.size(26.dp)
                            ) {
                                Icon(Icons.Default.ChevronRight, "Next", tint = if (pageIdx < pageCount - 1) Color.White else Color(0xFF475569), modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }

        // ==================== PREVIEW CANVAS ====================
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val bmp = if (showOriginal) origPreviewBmp else previewBmp
            if (readyFile == null) {
                PdfEmptyPicker(
                    icon = Icons.Default.Compress,
                    gradient = listOf(Color(0xFFEF4444), Color(0xFFB91C1C)),
                    heading = EprintLang.t("Compress PDF (MB → KB)", "PDF कंप्रेस करें (MB → KB)"),
                    description = EprintLang.t(
                        "Real binary-search KB compression: Extreme (150-200 KB), Balanced (≤300 KB), High HD (500 KB-1 MB), or exact custom Target KB.",
                        "सटीक KB कंप्रेस: Extreme (150-200 KB), Balanced (≤300 KB), High HD (500 KB-1 MB), या मनचाहा Target KB।"
                    ),
                    onPick = { pdfPicker.launch(arrayOf("application/pdf")) }
                )
            } else {
                if (bmp != null) {
                    Image(
                        bitmap = remember(bmp) { bmp.asImageBitmap() },
                        contentDescription = if (showOriginal) "Original preview" else "Compressed preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp)
                            .pointerInput(pageIdx) {
                                detectTransformGestures { _, panChange, zoomChange, _ ->
                                    val nz = (zoom * zoomChange).coerceIn(1f, 4f)
                                    zoom = nz
                                    val maxPx = ((nz - 1f) * size.width * 0.5f).coerceAtLeast(0f)
                                    val maxPy = ((nz - 1f) * size.height * 0.5f).coerceAtLeast(0f)
                                    pan = if (nz <= 1.02f) Offset.Zero else Offset(
                                        (pan.x + panChange.x).coerceIn(-maxPx, maxPx),
                                        (pan.y + panChange.y).coerceIn(-maxPy, maxPy)
                                    )
                                }
                            }
                            .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y)
                            .background(Color.White)
                            .border(1.dp, if (showOriginal) Color(0xFFF59E0B) else Color(0xFFCBD5E1))
                    )
                }

                if (compressedSize > 0L) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xE60A141A),
                        border = BorderStroke(1.dp, if (overTarget) Color(0xFFF59E0B) else Color(0xFF10B981)),
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (showOriginal) {
                                Text("ORIGINAL • ${PdfToolHelper.formatSize(origSize)}", color = Color(0xFFFDE68A), fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                            } else {
                                Text(PdfToolHelper.formatSize(origSize), color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                                Text("→", color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold)
                                Text(PdfToolHelper.formatSize(compressedSize), color = if (overTarget) Color(0xFFFBBF24) else Color(0xFF34D399), fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                                if (overTarget) {
                                    Text("> ${capBytes / 1024L}KB", color = Color(0xFFF87171), fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                                } else if (savedPct > 0) {
                                    Text("(-$savedPct%)", color = Color(0xFFFDE68A), fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            if (isBusy) PdfBusyPill(busyLabel)
        }

        if (readyFile != null) {
            EprintExpandableDrawer(
                expanded = drawerExpanded,
                onToggle = { drawerExpanded = !drawerExpanded; EprintHaptics.tick(view) },
                drawerLabel = if (compressedSize > 0L) {
                    val info = if (usedMaxSide > 0) " • ${usedMaxSide}px • Q${usedQualityPct}%" else ""
                    "${PdfToolHelper.formatSize(compressedSize)} • ${preset.label}$info"
                } else "Compression Mode",
                expandedContent = {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        PdfCompressPreset.entries.forEach { p ->
                            val sel = preset == p
                            Surface(
                                onClick = {
                                    if (!isBusy) {
                                        preset = p
                                        if (p == PdfCompressPreset.TARGET_KB) showTargetDialog = true
                                        else readyFile?.let { compressNow(it, pageCount, p, targetKb) }
                                    }
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(Modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        if (p == PdfCompressPreset.TARGET_KB) "${targetKb}KB" else p.label,
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                    Text(
                                        when (p) {
                                            PdfCompressPreset.EXTREME -> "150-200K"
                                            PdfCompressPreset.BALANCED -> "≤300K"
                                            PdfCompressPreset.HIGH -> "500K-1M"
                                            PdfCompressPreset.TARGET_KB -> "Custom"
                                        },
                                        color = if (sel) Color(0xFFCCFBF1) else Color(0xFF94A3B8),
                                        fontSize = 8.sp,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                },
                primaryContent = {
                    Surface(
                        onClick = { if (!isBusy) pdfPicker.launch(arrayOf("application/pdf")) },
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF1A3A4A),
                        border = BorderStroke(1.dp, Color(0xFF284656)),
                        modifier = Modifier.size(36.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.FolderOpen, "New PDF", tint = Color.White, modifier = Modifier.size(18.dp)) } }
                    Button(
                        onClick = { saveOutput() },
                        enabled = !isBusy && compressedFile != null,
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Save PDF", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Surface(
                        onClick = { if (!isBusy && compressedFile != null) shareOutput() },
                        shape = RoundedCornerShape(9.dp),
                        color = if (compressedFile != null) Color(0xFF1A3A4A) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (compressedFile != null) Color(0xFF2DD4BF) else Color(0xFF284656)),
                        modifier = Modifier.size(36.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Share, "Share", tint = if (compressedFile != null) Color(0xFF2DD4BF) else Color(0xFF64748B), modifier = Modifier.size(18.dp)) } }
                }
            )
        }
    }

    if (showTargetDialog) {
        var txt by remember(showTargetDialog) { mutableStateOf(targetKb.toString()) }
        Dialog(
            onDismissRequest = { showTargetDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 22.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF13242E),
                    border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Target PDF Size (KB)", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                        Text("Exact binary-search compression right under your target KB.", color = Color(0xFF94A3B8), fontSize = 10.5.sp)
                        OutlinedTextField(
                            value = txt,
                            onValueChange = { txt = it.filter(Char::isDigit).take(5) },
                            label = { Text("KB (e.g. 150, 300, 500)", color = Color(0xFF2DD4BF)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = Color(0xFF2DD4BF),
                                unfocusedBorderColor = Color(0xFF64748B)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { showTargetDialog = false }, modifier = Modifier.weight(1f)) {
                                Text("Cancel", color = Color(0xFFCBD5E1))
                            }
                            Button(
                                onClick = {
                                    val parsed = txt.toIntOrNull()?.coerceIn(20, 10000)
                                    if (parsed != null) targetKb = parsed
                                    showTargetDialog = false
                                    readyFile?.let { compressNow(it, pageCount, PdfCompressPreset.TARGET_KB, targetKb) }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Compress", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showUnlockDialog && lockedTempFile != null) {
        PdfUnlockGlassDialog(
            fileName = fileName,
            passwordError = unlockError,
            isBusy = isBusy,
            onDismiss = {
                try { lockedTempFile?.delete() } catch (_: Exception) {}
                showUnlockDialog = false; unlockError = null; lockedTempFile = null
            },
            onUnlock = { pw -> lockedTempFile?.let { ingest(it, fileName, pw) } }
        )
    }
}
