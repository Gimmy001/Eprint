package com.docusnap.studio.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.docusnap.studio.core.PdfCardSlicerEngine
import com.docusnap.studio.core.PdfPasswordRequiredException
import com.docusnap.studio.core.PdfWrongPasswordException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

enum class PdfCombineMode { MERGE, SPLIT }

private data class PdfEntry(
    val id: Long,
    val name: String,
    val file: File,
    val pageCount: Int,
    val thumb: Bitmap? = null
)
private data class SplitPageThumb(val index: Int, val bmp: Bitmap)
private data class MergePreviewPage(val docOrder: Int, val docName: String, val pageLabel: String, val bmp: Bitmap)

private fun queryDisplayName(ctx: Context, uri: Uri, fallback: String): String {
    return try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) ?: fallback else fallback
        } ?: fallback
    } catch (_: Exception) {
        fallback
    }
}

private fun savePdfFileToDownloads(ctx: Context, sourceFile: File, displayName: String): Uri {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Eprint")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create PDF")
    try {
        resolver.openOutputStream(uri)?.use { out ->
            sourceFile.inputStream().use { it.copyTo(out) }
        } ?: error("Could not open stream")
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}

private fun unlockPdfIfNeeded(ctx: Context, rawFile: File, password: String?): Pair<File, Int> {
    PDFBoxResourceLoader.init(ctx.applicationContext)
    if (!password.isNullOrEmpty()) {
        val unlocked = File(ctx.cacheDir, "pdf_unlocked_${System.nanoTime()}.pdf")
        try {
            PDDocument.load(rawFile, password).use { doc ->
                val count = doc.numberOfPages
                doc.isAllSecurityToBeRemoved = true
                doc.save(unlocked)
                return unlocked to count
            }
        } catch (_: InvalidPasswordException) {
            unlocked.delete()
            throw PdfWrongPasswordException()
        } catch (e: Exception) {
            unlocked.delete()
            throw e
        }
    }
    val pfd = ParcelFileDescriptor.open(rawFile, ParcelFileDescriptor.MODE_READ_ONLY)
    try {
        val renderer = try {
            PdfRenderer(pfd)
        } catch (_: SecurityException) {
            throw PdfPasswordRequiredException()
        }
        renderer.use { r -> return rawFile to r.pageCount.coerceAtLeast(1) }
    } finally {
        pfd.close()
    }
}

private fun renderFirstPageThumb(file: File, maxSide: Int = 220): Bitmap? {
    return try {
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            PdfRenderer(pfd).use { r ->
                if (r.pageCount <= 0) return null
                r.openPage(0).use { p ->
                    val ratio = maxSide.toFloat() / max(p.width, p.height).toFloat().coerceAtLeast(1f)
                    val tw = (p.width * ratio).roundToInt().coerceAtLeast(48)
                    val th = (p.height * ratio).roundToInt().coerceAtLeast(48)
                    val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                    AndroidCanvas(bmp).drawColor(AndroidColor.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        } finally {
            pfd.close()
        }
    } catch (_: Exception) {
        null
    }
}

private fun renderMergePreviewPages(entries: List<PdfEntry>, maxTotalPages: Int = 40, maxSide: Int = 960): List<MergePreviewPage> {
    val out = mutableListOf<MergePreviewPage>()
    val maxBytes = 48L * 1024L * 1024L
    var usedBytes = 0L
    entries.forEachIndexed { dIdx, entry ->
        if (out.size >= maxTotalPages || usedBytes >= maxBytes) return out
        val pfd = try {
            ParcelFileDescriptor.open(entry.file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (_: Exception) {
            return@forEachIndexed
        }
        try {
            PdfRenderer(pfd).use { r ->
                for (pIdx in 0 until r.pageCount) {
                    if (out.size >= maxTotalPages || usedBytes >= maxBytes) break
                    var hitLimit = false
                    r.openPage(pIdx).use { p ->
                        val ratio = maxSide.toFloat() / max(p.width, p.height).toFloat().coerceAtLeast(1f)
                        val tw = (p.width * ratio).roundToInt().coerceAtLeast(200)
                        val th = (p.height * ratio).roundToInt().coerceAtLeast(200)
                        val estBytes = tw.toLong() * th.toLong() * 4L
                        if (usedBytes + estBytes > maxBytes && out.isNotEmpty()) {
                            hitLimit = true
                            return@use
                        }
                        val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                        AndroidCanvas(bmp).drawColor(AndroidColor.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        usedBytes += estBytes
                        val lbl = if (r.pageCount > 1) "PDF #${dIdx + 1} • P${pIdx + 1}/${r.pageCount}" else "PDF #${dIdx + 1}"
                        out.add(MergePreviewPage(dIdx + 1, entry.name, lbl, bmp))
                    }
                    if (hitLimit) break
                }
            }
        } catch (_: OutOfMemoryError) {
            System.gc()
            return out
        } catch (_: Exception) {
        } finally {
            pfd.close()
        }
    }
    return out
}

private fun renderThumbnails(file: File, maxThumbs: Int = 60): List<SplitPageThumb> {
    val out = mutableListOf<SplitPageThumb>()
    val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    try {
        PdfRenderer(pfd).use { r ->
            val total = minOf(r.pageCount, maxThumbs)
            for (i in 0 until total) {
                r.openPage(i).use { p ->
                    val ratio = 260f / max(p.width, p.height).toFloat().coerceAtLeast(1f)
                    val tw = (p.width * ratio).roundToInt().coerceAtLeast(80)
                    val th = (p.height * ratio).roundToInt().coerceAtLeast(80)
                    val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                    AndroidCanvas(bmp).drawColor(AndroidColor.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    out.add(SplitPageThumb(i, bmp))
                }
            }
        }
    } finally {
        pfd.close()
    }
    return out
}

@Composable
fun PdfMergeSplitScreen(mode: PdfCombineMode, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    // Merge state
    val mergeList = remember { mutableStateListOf<PdfEntry>() }
    var nextId by remember { mutableLongStateOf(1L) }

    // Split state
    var splitFile by remember { mutableStateOf<File?>(null) }
    var splitName by remember { mutableStateOf("") }
    var splitTotalPages by remember { mutableIntStateOf(0) }
    val splitThumbs = remember { mutableStateListOf<SplitPageThumb>() }
    val selectedPages = remember { mutableStateListOf<Int>() }

    // Password unlock state
    var lockedFile by remember { mutableStateOf<File?>(null) }
    var lockedName by remember { mutableStateOf("") }
    var showPwDialog by remember { mutableStateOf(false) }
    var pwInput by remember { mutableStateOf("") }
    var pwError by remember { mutableStateOf<String?>(null) }

    var drawerExpanded by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf("") }
    var showPreviewDialog by remember { mutableStateOf(false) }
    var previewPages by remember { mutableStateOf<List<MergePreviewPage>>(emptyList()) }
    val pendingMergeQueue = remember { ArrayDeque<Pair<File, String>>() }

    fun openMergePreview() {
        if (mergeList.isEmpty()) return
        val snap = mergeList.toList()
        val totalPages = snap.sumOf { it.pageCount }
        isBusy = true
        busyText = "Preparing preview..."
        scope.launch(Dispatchers.IO) {
            val pages = renderMergePreviewPages(snap)
            withContext(Dispatchers.Main) {
                isBusy = false
                if (pages.isEmpty()) {
                    EprintNotifier.notifyError("Preview unavailable")
                } else {
                    previewPages = pages
                    showPreviewDialog = true
                    if (totalPages > 40) {
                        EprintNotifier.notifyInfo("First 40 of $totalPages pages shown")
                    }
                }
            }
        }
    }

    lateinit var processNextQueuedMerge: () -> Unit

    fun ingestPdf(file: File, name: String, password: String?, fromQueue: Boolean = false) {
        isBusy = true
        busyText = "Reading PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val (ready, count) = unlockPdfIfNeeded(ctx, file, password)
                if (mode == PdfCombineMode.MERGE) {
                    val thumb = renderFirstPageThumb(ready)
                    withContext(Dispatchers.Main) {
                        mergeList.add(PdfEntry(nextId++, name, ready, count, thumb))
                        showPwDialog = false; pwInput = ""; pwError = null; lockedFile = null
                        isBusy = false
                        EprintHaptics.confirm(view)
                        if (fromQueue || pendingMergeQueue.isNotEmpty()) processNextQueuedMerge()
                    }
                } else {
                    val thumbs = renderThumbnails(ready)
                    withContext(Dispatchers.Main) {
                        splitFile = ready
                        splitName = name
                        splitTotalPages = count
                        splitThumbs.clear(); splitThumbs.addAll(thumbs)
                        selectedPages.clear(); selectedPages.addAll(0 until minOf(count, 60))
                        showPwDialog = false; pwInput = ""; pwError = null; lockedFile = null
                        isBusy = false
                        EprintHaptics.confirm(view)
                        if (count > 60) {
                            EprintNotifier.notifyInfo("First 60 of $count pages shown")
                        }
                    }
                }
            } catch (_: PdfPasswordRequiredException) {
                withContext(Dispatchers.Main) {
                    val prev = lockedFile
                    if (prev != null && prev != file) try { prev.delete() } catch (_: Exception) {}
                    isBusy = false; lockedFile = file; lockedName = name; pwInput = ""; pwError = null; showPwDialog = true
                }
            } catch (_: PdfWrongPasswordException) {
                withContext(Dispatchers.Main) {
                    isBusy = false; pwError = EprintLang.t("Wrong password — try again.", "गलत पासवर्ड — फिर प्रयास करें।"); showPwDialog = true
                }
            } catch (_: OutOfMemoryError) {
                try { file.delete() } catch (_: Exception) {}
                System.gc()
                withContext(Dispatchers.Main) {
                    isBusy = false; showPwDialog = false; pwInput = ""; lockedFile = null
                    EprintNotifier.notifyError(EprintLang.t("PDF too large for memory", "PDF मेमोरी के लिए बहुत बड़ी है"))
                    if (fromQueue || pendingMergeQueue.isNotEmpty()) processNextQueuedMerge()
                }
            } catch (_: Exception) {
                try { file.delete() } catch (_: Exception) {}
                withContext(Dispatchers.Main) {
                    isBusy = false; showPwDialog = false; pwInput = ""; lockedFile = null
                    EprintNotifier.notifyError(EprintLang.t("Cannot read PDF", "PDF पढ़ी नहीं जा सकी"))
                    if (fromQueue || pendingMergeQueue.isNotEmpty()) processNextQueuedMerge()
                }
            }
        }
    }

    processNextQueuedMerge = {
        val next = pendingMergeQueue.removeFirstOrNull()
        if (next != null) {
            ingestPdf(next.first, next.second, null, fromQueue = true)
        }
    }

    val multiPdfPicker = rememberLauncherForActivityResult(OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            isBusy = true
            busyText = "Adding ${uris.size} PDF(s)..."
            scope.launch(Dispatchers.IO) {
                val copied = mutableListOf<Pair<File, String>>()
                var failed = 0
                uris.forEachIndexed { idx, uri ->
                    try {
                        val name = queryDisplayName(ctx, uri, "Document_${idx + 1}.pdf")
                        val tmp = PdfCardSlicerEngine.copyUriToTempPdf(ctx, uri, "merge_${System.nanoTime()}_$idx")
                        copied.add(tmp to name)
                    } catch (_: Exception) {
                        failed++
                    }
                }
                withContext(Dispatchers.Main) {
                    if (failed > 0) EprintNotifier.notifyError("$failed PDF(s) skipped")
                    if (copied.isEmpty()) {
                        isBusy = false
                    } else {
                        pendingMergeQueue.addAll(copied)
                        if (!showPwDialog) processNextQueuedMerge()
                        else isBusy = false
                    }
                }
            }
        }
    }

    val singlePdfPicker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) {
            isBusy = true
            busyText = "Reading PDF..."
            scope.launch(Dispatchers.IO) {
                try {
                    val name = queryDisplayName(ctx, uri, "Document.pdf")
                    val tmp = PdfCardSlicerEngine.copyUriToTempPdf(ctx, uri, "split_${System.nanoTime()}")
                    withContext(Dispatchers.Main) { ingestPdf(tmp, name, null) }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        isBusy = false
                        EprintNotifier.notifyError("Cannot open PDF")
                    }
                }
            }
        }
    }

    fun buildOutputPdfToCache(): File {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        return if (mode == PdfCombineMode.MERGE) {
            val out = File(ctx.cacheDir, "Merged_PDF_${System.nanoTime()}.pdf")
            val merger = PDFMergerUtility()
            merger.destinationFileName = out.absolutePath
            mergeList.forEach { merger.addSource(it.file) }
            merger.mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
            out
        } else {
            val src = splitFile ?: error("No PDF loaded")
            val sorted = selectedPages.distinct().sorted()
            if (sorted.isEmpty()) error("Select at least 1 page")
            val out = File(ctx.cacheDir, "Split_PDF_${System.nanoTime()}.pdf")
            PDDocument.load(src).use { inDoc ->
                PDDocument().use { outDoc ->
                    sorted.forEach { pageIdx ->
                        if (pageIdx in 0 until inDoc.numberOfPages) {
                            outDoc.importPage(inDoc.getPage(pageIdx))
                        }
                    }
                    outDoc.save(out)
                }
            }
            out
        }
    }

    val canExport = if (mode == PdfCombineMode.MERGE) mergeList.size >= 2 else (splitFile != null && selectedPages.isNotEmpty())

    fun saveResult() {
        if (!canExport) return
        isBusy = true
        busyText = if (mode == PdfCombineMode.MERGE) "Merging PDFs (lossless)..." else "Extracting ${selectedPages.size} page(s)..."
        scope.launch(Dispatchers.IO) {
            var cached: File? = null
            try {
                val ready = buildOutputPdfToCache()
                cached = ready
                val label = if (mode == PdfCombineMode.MERGE) {
                    PdfToolHelper.buildCleanOutputName(mergeList.firstOrNull()?.name, "Merged", "pdf")
                } else {
                    PdfToolHelper.buildCleanOutputName(splitName, "Split", "pdf")
                }
                val uri = savePdfFileToDownloads(ctx, ready, label)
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
                    EprintNotifier.notifyError(EprintLang.t("Export failed", "सेव नहीं हुआ"))
                }
            } finally {
                try { cached?.delete() } catch (_: Exception) {}
            }
        }
    }

    fun shareResult() {
        if (!canExport) return
        isBusy = true
        busyText = "Preparing PDF..."
        scope.launch(Dispatchers.IO) {
            var cached: File? = null
            try {
                val ready = buildOutputPdfToCache()
                cached = ready
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, ready, "application/pdf", "Share PDF")
                }
            } catch (_: OutOfMemoryError) {
                try { cached?.delete() } catch (_: Exception) {}
                System.gc()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                }
            } catch (_: Exception) {
                try { cached?.delete() } catch (_: Exception) {}
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Share failed", "शेयर नहीं हुआ"))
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
                Text(
                    if (mode == PdfCombineMode.MERGE) EprintLang.t("Merge PDFs", "PDF मर्ज करें")
                    else EprintLang.t("Split / Extract PDF", "PDF स्प्लिट / निकालें"),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    maxLines = 1
                )
                Text(
                    if (mode == PdfCombineMode.MERGE) {
                        EprintLang.t(
                            "${mergeList.size} PDF(s) • Lossless vector merge",
                            "${mergeList.size} PDF • लॉसलेस वेक्टर मर्ज"
                        )
                    } else {
                        if (splitFile != null) EprintLang.t(
                            "${selectedPages.size}/$splitTotalPages page(s) selected",
                            "${selectedPages.size}/$splitTotalPages पेज चुने गए"
                        ) else EprintLang.t("Pick a PDF to extract pages", "पेज निकालने के लिए PDF चुनें")
                    },
                    color = Color(0xFF2DD4BF),
                    fontSize = 10.sp
                )
            }
        }

        // Main Workspace
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val isEmpty = if (mode == PdfCombineMode.MERGE) mergeList.isEmpty() else splitFile == null
            if (isEmpty) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(28.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .background(
                                Brush.linearGradient(
                                    if (mode == PdfCombineMode.MERGE) listOf(Color(0xFFEA580C), Color(0xFFC2410C))
                                    else listOf(Color(0xFFF97316), Color(0xFFEA580C))
                                ),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (mode == PdfCombineMode.MERGE) Icons.Default.CallMerge else Icons.Default.CallSplit,
                            null,
                            tint = Color.White,
                            modifier = Modifier.size(38.dp)
                        )
                    }
                    Text(
                        if (mode == PdfCombineMode.MERGE) EprintLang.t("Combine PDFs (Zero Quality Loss)", "PDF जोड़ें (बिना क्वालिटी घटाए)")
                        else EprintLang.t("Extract Selected Pages", "चुने हुए पेज अलग करें"),
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        if (mode == PdfCombineMode.MERGE) {
                            EprintLang.t(
                                "Add 2 or more PDFs (supports password unlock), reorder them, and merge into one sharp original-quality PDF.",
                                "2 या ज़्यादा PDF चुनें (पासवर्ड अनलॉक सहित), क्रम बदलें और एक साफ़ ओरिजिनल-क्वालिटी PDF बनाएँ।"
                            )
                        } else {
                            EprintLang.t(
                                "Pick any PDF (supports password unlock), tap the pages you want to keep, and extract them with zero quality loss.",
                                "कोई भी PDF चुनें (पासवर्ड अनलॉक सहित), जो पेज चाहिए उन पर टैप करें और बिना क्वालिटी घटाए निकाल लें।"
                            )
                        },
                        color = Color(0xFF94A3B8),
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = {
                            if (mode == PdfCombineMode.MERGE) multiPdfPicker.launch(arrayOf("application/pdf"))
                            else singlePdfPicker.launch(arrayOf("application/pdf"))
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (mode == PdfCombineMode.MERGE) EprintLang.t("Select PDFs", "PDF चुनें")
                            else EprintLang.t("Select PDF", "PDF चुनें"),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }
                }
            } else if (mode == PdfCombineMode.MERGE) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(mergeList, key = { _, it -> it.id }) { idx, entry ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF13242E),
                            border = BorderStroke(1.dp, Color(0xFF254454)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val rowThumb = entry.thumb
                                Box(
                                    modifier = Modifier
                                        .size(width = 40.dp, height = 52.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(Color.White)
                                        .border(1.2.dp, Color(0xFF2DD4BF).copy(alpha = 0.7f), RoundedCornerShape(7.dp))
                                        .clickable { openMergePreview() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (rowThumb != null) {
                                        Image(
                                            bitmap = remember(rowThumb) { rowThumb.asImageBitmap() },
                                            contentDescription = "PDF ${idx + 1}",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(Icons.Default.PictureAsPdf, null, tint = Color(0xFFEA580C), modifier = Modifier.size(20.dp))
                                    }
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .background(Color(0xDD0F766E), RoundedCornerShape(bottomEnd = 6.dp))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text("${idx + 1}", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 9.sp)
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(entry.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${entry.pageCount} page(s)", color = Color(0xFF94A3B8), fontSize = 10.5.sp)
                                }
                                IconButton(
                                    onClick = {
                                        if (idx > 0) {
                                            val m = mergeList.removeAt(idx)
                                            mergeList.add(idx - 1, m)
                                            EprintHaptics.tick(view)
                                        }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) { Icon(Icons.Default.ArrowUpward, "Up", tint = Color.White, modifier = Modifier.size(16.dp)) }
                                IconButton(
                                    onClick = {
                                        if (idx < mergeList.lastIndex) {
                                            val m = mergeList.removeAt(idx)
                                            mergeList.add(idx + 1, m)
                                            EprintHaptics.tick(view)
                                        }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) { Icon(Icons.Default.ArrowDownward, "Down", tint = Color.White, modifier = Modifier.size(16.dp)) }
                                IconButton(
                                    onClick = { mergeList.removeAt(idx); EprintHaptics.tick(view) },
                                    modifier = Modifier.size(32.dp)
                                ) { Icon(Icons.Default.DeleteOutline, "Remove", tint = Color(0xFFF87171), modifier = Modifier.size(18.dp)) }
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(splitThumbs, key = { it.index }) { thumb ->
                        val isSel = thumb.index in selectedPages
                        Box(
                            modifier = Modifier
                                .aspectRatio(0.72f)
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    width = if (isSel) 2.2.dp else 1.dp,
                                    color = if (isSel) Color(0xFF2DD4BF) else Color(0xFF284656),
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable {
                                    if (isSel) selectedPages.remove(thumb.index)
                                    else selectedPages.add(thumb.index)
                                    EprintHaptics.tick(view)
                                }
                        ) {
                            Image(
                                bitmap = remember(thumb.bmp) { thumb.bmp.asImageBitmap() },
                                contentDescription = "Page ${thumb.index + 1}",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            if (isSel) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    null,
                                    tint = Color(0xFF10B981),
                                    modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).size(20.dp).background(Color.White, CircleShape)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .background(Color(0xBB0A141A))
                                    .padding(vertical = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("P${thumb.index + 1}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            if (isBusy) {
                Surface(shape = RoundedCornerShape(12.dp), color = Color(0xE60A141A), border = BorderStroke(1.dp, Color(0xFF2DD4BF))) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF2DD4BF))
                        Text(busyText, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Bottom Controls (^ Expandable Drawer for Split quick select; clean slim action bar for both!)
        EprintExpandableDrawer(
            expanded = drawerExpanded,
            onToggle = { drawerExpanded = !drawerExpanded; EprintHaptics.tick(view) },
            drawerLabel = if (mode == PdfCombineMode.MERGE) {
                "Total: ${mergeList.sumOf { it.pageCount }} pages"
            } else {
                "Selected: ${selectedPages.size}/$splitTotalPages"
            },
            expandedContent = {
                if (mode == PdfCombineMode.SPLIT && splitThumbs.isNotEmpty()) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf(
                            "All" to { selectedPages.clear(); selectedPages.addAll(splitThumbs.map { it.index }) },
                            "Odd" to { selectedPages.clear(); selectedPages.addAll(splitThumbs.map { it.index }.filter { (it + 1) % 2 == 1 }) },
                            "Even" to { selectedPages.clear(); selectedPages.addAll(splitThumbs.map { it.index }.filter { (it + 1) % 2 == 0 }) },
                            "Clear" to { selectedPages.clear() }
                        ).forEach { (lbl, act) ->
                            Surface(
                                onClick = { act(); EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFF152A35),
                                border = BorderStroke(1.dp, Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                    Text(lbl, color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        "100% lossless vector processing — zero image blur or quality drop.",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp
                    )
                }
            },
            primaryContent = {
                Surface(
                    onClick = {
                        if (mode == PdfCombineMode.MERGE) multiPdfPicker.launch(arrayOf("application/pdf"))
                        else singlePdfPicker.launch(arrayOf("application/pdf"))
                    },
                    shape = RoundedCornerShape(9.dp),
                    color = Color(0xFF2DD4BF),
                    modifier = Modifier.height(36.dp)
                ) {
                    Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(Icons.Default.Add, null, tint = Color(0xFF042F2E), modifier = Modifier.size(16.dp))
                        Text(if (mode == PdfCombineMode.MERGE) "Add" else "PDF", color = Color(0xFF042F2E), fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
                if (mode == PdfCombineMode.MERGE) {
                    val canPreview = mergeList.isNotEmpty() && !isBusy
                    Surface(
                        onClick = { if (canPreview) { EprintHaptics.tick(view); openMergePreview() } },
                        shape = RoundedCornerShape(9.dp),
                        color = if (canPreview) Color(0xFF1A3A4A) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (canPreview) Color(0xFF2DD4BF) else Color(0xFF284656)),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                Icons.Default.Visibility,
                                "Preview",
                                tint = if (canPreview) Color(0xFF2DD4BF) else Color(0xFF64748B),
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                "Preview",
                                color = if (canPreview) Color(0xFF2DD4BF) else Color(0xFF64748B),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                Button(
                    onClick = { saveResult() },
                    enabled = canExport && !isBusy,
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                    modifier = Modifier.weight(1f).height(36.dp)
                ) {
                    Icon(Icons.Default.Download, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if (mode == PdfCombineMode.MERGE) "Merge PDF" else "Extract PDF", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                }
                Surface(
                    onClick = { if (canExport && !isBusy) shareResult() },
                    shape = RoundedCornerShape(9.dp),
                    color = if (canExport) Color(0xFF1A3A4A) else Color(0xFF152A35),
                    border = BorderStroke(1.dp, if (canExport) Color(0xFF2DD4BF) else Color(0xFF284656)),
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Share, "Share PDF", tint = if (canExport) Color(0xFF2DD4BF) else Color(0xFF64748B), modifier = Modifier.size(18.dp))
                    }
                }
            }
        )
    }

    if (showPreviewDialog) {
        var pvZoom by remember { mutableFloatStateOf(1f) }
        var pvPan by remember { mutableStateOf(Offset.Zero) }
        Dialog(
            onDismissRequest = { showPreviewDialog = false },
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
                        onClick = { showPreviewDialog = false },
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF142631),
                        border = BorderStroke(1.dp, Color(0xFF254454))
                    ) {
                        Box(Modifier.padding(8.dp)) {
                            Icon(Icons.Default.Close, "Close", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Merge Sequence Preview", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("${previewPages.size} page(s) • Pinch to zoom (${(pvZoom * 100).roundToInt()}%)", color = Color(0xFF2DD4BF), fontSize = 10.5.sp)
                    }
                    if (pvZoom > 1.05f) {
                        Surface(
                            onClick = { pvZoom = 1f; pvPan = Offset.Zero },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF1A3A4A),
                            border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                        ) {
                            Text("Fit", color = Color(0xFF2DD4BF), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                        .background(Color(0xFF0E1B22))
                        .pointerInput(Unit) {
                            detectTransformGestures { _, panChange, zoomChange, _ ->
                                val nz = (pvZoom * zoomChange).coerceIn(1f, 4f)
                                pvZoom = nz
                                pvPan = if (nz <= 1.02f) Offset.Zero else pvPan + panChange
                            }
                        }
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = pvZoom,
                                scaleY = pvZoom,
                                translationX = pvPan.x,
                                translationY = pvPan.y
                            ),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        itemsIndexed(previewPages) { seqIdx, pv ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF13242E),
                                border = BorderStroke(1.dp, Color(0xFF284656))
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Surface(shape = RoundedCornerShape(6.dp), color = Color(0xFF0F766E)) {
                                            Text("Page ${seqIdx + 1} • ${pv.pageLabel}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp))
                                        }
                                        Text(pv.docName, color = Color(0xFF94A3B8), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                                    }
                                    Box(
                                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color.White),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Image(
                                            bitmap = remember(pv.bmp) { pv.bmp.asImageBitmap() },
                                            contentDescription = "Preview page ${seqIdx + 1}",
                                            contentScale = ContentScale.FillWidth,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().background(Color(0xFF0A141A)).padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { showPreviewDialog = false; previewPages = emptyList() },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.weight(1f).height(42.dp)
                    ) {
                        Text("Reorder", color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                    }
                    Button(
                        onClick = {
                            showPreviewDialog = false
                            previewPages = emptyList()
                            saveResult()
                        },
                        enabled = canExport && !isBusy,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1.4f).height(42.dp)
                    ) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Merge & Download", fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                    }
                }
            }
        }
    }

    if (showPwDialog && lockedFile != null) {
        var showPw by remember { mutableStateOf(false) }
        val cancelPw = {
            try { lockedFile?.delete() } catch (_: Exception) {}
            showPwDialog = false
            pwInput = ""
            pwError = null
            lockedFile = null
            if (pendingMergeQueue.isNotEmpty()) processNextQueuedMerge()
        }
        Dialog(onDismissRequest = cancelPw) {
            Surface(shape = RoundedCornerShape(18.dp), color = Color(0xFF13242E), border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Unlock PDF", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    Text(lockedName, color = Color(0xFF94A3B8), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    OutlinedTextField(
                        value = pwInput,
                        onValueChange = { pwInput = it; pwError = null },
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
                    pwError?.let { Text(it, color = Color(0xFFF87171), fontSize = 11.sp) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = cancelPw, modifier = Modifier.weight(1f)) {
                            Text("Cancel", color = Color(0xFFCBD5E1))
                        }
                        Button(
                            enabled = !isBusy && pwInput.isNotBlank(),
                            onClick = {
                                val trimmed = pwInput.trim()
                                if (trimmed.isEmpty()) {
                                    pwError = "Enter password"
                                } else {
                                    lockedFile?.let { ingestPdf(it, lockedName, trimmed, fromQueue = true) }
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
