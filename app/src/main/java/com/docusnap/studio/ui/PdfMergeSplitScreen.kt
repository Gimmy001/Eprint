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
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
import com.docusnap.studio.core.PdfCardSlicerEngine
import com.docusnap.studio.core.PdfPasswordRequiredException
import com.docusnap.studio.core.PdfWrongPasswordException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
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

private data class PdfEntry(val id: Long, val name: String, val file: File, val pageCount: Int)
private data class SplitPageThumb(val index: Int, val bmp: Bitmap)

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
        val unlocked = File(ctx.cacheDir, "pdf_unlocked_${System.currentTimeMillis()}.pdf")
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

    fun ingestPdf(file: File, name: String, password: String?) {
        isBusy = true
        busyText = "Reading PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val (ready, count) = unlockPdfIfNeeded(ctx, file, password)
                if (mode == PdfCombineMode.MERGE) {
                    withContext(Dispatchers.Main) {
                        mergeList.add(PdfEntry(nextId++, name, ready, count))
                        showPwDialog = false; pwInput = ""; pwError = null; lockedFile = null
                        isBusy = false
                        EprintHaptics.confirm(view)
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
                    }
                }
            } catch (_: PdfPasswordRequiredException) {
                withContext(Dispatchers.Main) {
                    isBusy = false; lockedFile = file; lockedName = name; pwError = null; showPwDialog = true
                }
            } catch (_: PdfWrongPasswordException) {
                withContext(Dispatchers.Main) {
                    isBusy = false; pwError = "Wrong password — try again."; showPwDialog = true
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false; showPwDialog = false
                    EprintNotifier.notifyError("Cannot read PDF")
                }
            }
        }
    }

    val multiPdfPicker = rememberLauncherForActivityResult(OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                uris.forEachIndexed { idx, uri ->
                    try {
                        val name = queryDisplayName(ctx, uri, "Document_${idx + 1}.pdf")
                        val tmp = PdfCardSlicerEngine.copyUriToTempPdf(ctx, uri, "merge_${System.nanoTime()}_$idx")
                        withContext(Dispatchers.Main) { ingestPdf(tmp, name, null) }
                    } catch (_: Exception) {
                        withContext(Dispatchers.Main) { EprintNotifier.notifyError("Cannot open PDF") }
                    }
                }
            }
        }
    }

    val singlePdfPicker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val name = queryDisplayName(ctx, uri, "Document.pdf")
                    val tmp = PdfCardSlicerEngine.copyUriToTempPdf(ctx, uri, "split_${System.nanoTime()}")
                    withContext(Dispatchers.Main) { ingestPdf(tmp, name, null) }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) { EprintNotifier.notifyError("Cannot open PDF") }
                }
            }
        }
    }

    fun buildOutputPdfToCache(): File {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        return if (mode == PdfCombineMode.MERGE) {
            val out = File(ctx.cacheDir, "Merged_PDF_${System.currentTimeMillis()}.pdf")
            val merger = PDFMergerUtility()
            merger.destinationFileName = out.absolutePath
            mergeList.forEach { merger.addSource(it.file) }
            merger.mergeDocuments(null)
            out
        } else {
            val src = splitFile ?: error("No PDF loaded")
            val sorted = selectedPages.distinct().sorted()
            if (sorted.isEmpty()) error("Select at least 1 page")
            val out = File(ctx.cacheDir, "Split_PDF_${System.currentTimeMillis()}.pdf")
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
            try {
                val cached = buildOutputPdfToCache()
                val label = if (mode == PdfCombineMode.MERGE) {
                    "Merged_PDF_${mergeList.size}files_${System.currentTimeMillis()}.pdf"
                } else {
                    "Split_PDF_${selectedPages.size}p_${System.currentTimeMillis()}.pdf"
                }
                val uri = savePdfFileToDownloads(ctx, cached, label)
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintNotifier.notifyPdfSaved(savedUri = uri)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError("Export failed")
                }
            }
        }
    }

    fun shareResult() {
        if (!canExport) return
        isBusy = true
        busyText = "Preparing PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val cached = buildOutputPdfToCache()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, cached, "application/pdf", "Share PDF")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError("Share failed")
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
                    if (mode == PdfCombineMode.MERGE) "Merge PDFs" else "Split / Extract PDF",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    maxLines = 1
                )
                Text(
                    if (mode == PdfCombineMode.MERGE) {
                        "${mergeList.size} PDF(s) • Lossless vector merge"
                    } else {
                        if (splitFile != null) "${selectedPages.size}/$splitTotalPages page(s) selected" else "Pick a PDF to extract pages"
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
                        if (mode == PdfCombineMode.MERGE) "Combine PDFs (Zero Quality Loss)" else "Extract Selected Pages",
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        if (mode == PdfCombineMode.MERGE) {
                            "Add 2 or more PDFs (supports password unlock), reorder them, and merge into one sharp original-quality PDF."
                        } else {
                            "Pick any PDF (supports password unlock), tap the pages you want to keep, and extract them with zero quality loss."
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
                        Text(if (mode == PdfCombineMode.MERGE) "Select PDFs" else "Select PDF", fontWeight = FontWeight.Bold, fontSize = 14.sp)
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
                                Box(
                                    modifier = Modifier.size(32.dp).background(Color(0xFFEA580C).copy(alpha = 0.22f), RoundedCornerShape(8.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("${idx + 1}", color = Color(0xFFFB923C), fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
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

    if (showPwDialog && lockedFile != null) {
        Dialog(onDismissRequest = { showPwDialog = false }) {
            Surface(shape = RoundedCornerShape(18.dp), color = Color(0xFF13242E), border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Unlock PDF", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    Text(lockedName, color = Color(0xFF94A3B8), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    OutlinedTextField(
                        value = pwInput,
                        onValueChange = { pwInput = it; pwError = null },
                        label = { Text("Password", color = Color(0xFF2DD4BF)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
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
                        OutlinedButton(onClick = { showPwDialog = false }, modifier = Modifier.weight(1f)) {
                            Text("Cancel", color = Color(0xFFCBD5E1))
                        }
                        Button(
                            onClick = { lockedFile?.let { ingestPdf(it, lockedName, pwInput) } },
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
