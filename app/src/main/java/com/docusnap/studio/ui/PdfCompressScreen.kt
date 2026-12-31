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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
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

private enum class PdfCompressPreset(val label: String, val maxSide: Int, val jpegQ: Float) {
    EXTREME("Extreme", 1200, 0.55f),
    BALANCED("Balanced", 1800, 0.72f),
    HIGH("High HD", 2600, 0.88f),
    TARGET_KB("Target KB", 2000, 0.80f)
}

@Composable
fun PdfCompressScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var readyFile by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var pageCount by remember { mutableIntStateOf(0) }
    var origSize by remember { mutableLongStateOf(0L) }
    var previewBmp by remember { mutableStateOf<Bitmap?>(null) }

    var preset by remember { mutableStateOf(PdfCompressPreset.BALANCED) }
    var targetKb by remember { mutableIntStateOf(200) }
    var showTargetDialog by remember { mutableStateOf(false) }

    var compressedFile by remember { mutableStateOf<File?>(null) }
    var compressedSize by remember { mutableLongStateOf(0L) }

    var lockedTempFile by remember { mutableStateOf<File?>(null) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }

    var drawerExpanded by remember { mutableStateOf(true) }
    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    fun compressNow(src: File, totalPages: Int, selPreset: PdfCompressPreset, goalKb: Int) {
        isBusy = true
        busyLabel = "Compressing $totalPages page(s)..."
        scope.launch(Dispatchers.IO) {
            try {
                PDFBoxResourceLoader.init(ctx.applicationContext)
                val out = File(ctx.cacheDir, "Compressed_PDF_${System.nanoTime()}.pdf")

                fun renderCompressed(targetFile: File, maxSide: Int, jpegQ: Float) {
                    PDDocument().use { doc ->
                        for (i in 0 until totalPages) {
                            val bmp = PdfToolHelper.renderPage(src, i, maxSide = maxSide, forPrint = true) ?: continue
                            try {
                                val isLand = bmp.width > bmp.height
                                val pw = if (isLand) 841.89f else 595.28f
                                val ph = if (isLand) 595.28f else 841.89f
                                val page = PDPage(PDRectangle(pw, ph))
                                doc.addPage(page)
                                val pdImg = JPEGFactory.createFromImage(doc, bmp, jpegQ)
                                val s = minOf(pw / bmp.width.toFloat(), ph / bmp.height.toFloat())
                                val dw = bmp.width * s
                                val dh = bmp.height * s
                                PDPageContentStream(doc, page).use { cs ->
                                    cs.drawImage(pdImg, (pw - dw) * 0.5f, (ph - dh) * 0.5f, dw, dh)
                                }
                            } finally {
                                bmp.recycle()
                            }
                        }
                        doc.save(targetFile)
                    }
                }

                if (selPreset == PdfCompressPreset.TARGET_KB) {
                    val targetBytes = goalKb * 1024L
                    val attempts = listOf(
                        2000 to 0.85f,
                        1800 to 0.72f,
                        1500 to 0.62f,
                        1200 to 0.50f,
                        1000 to 0.40f,
                        850 to 0.30f,
                        700 to 0.22f
                    )
                    for ((ms, q) in attempts) {
                        renderCompressed(out, ms, q)
                        if (out.length() <= targetBytes) break
                    }
                } else {
                    renderCompressed(out, selPreset.maxSide, selPreset.jpegQ)
                }

                val newSz = out.length()
                val pv = PdfToolHelper.renderPage(out, 0, maxSide = 1280, forPrint = true)
                withContext(Dispatchers.Main) {
                    compressedFile = out
                    compressedSize = newSz
                    previewBmp = pv
                    isBusy = false
                    EprintHaptics.tick(view)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError("Compress failed")
                }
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
                    readyFile = unlocked
                    fileName = name
                    pageCount = count
                    origSize = sz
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
                withContext(Dispatchers.Main) {
                    isBusy = false; showUnlockDialog = false; EprintNotifier.notifyError("Cannot open PDF")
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
                val kb = (out.length() / 1024L).coerceAtLeast(1L)
                val uri = PdfToolHelper.savePdfFileToDownloads(ctx, out, "Compressed_PDF_${kb}KB_${System.currentTimeMillis()}.pdf")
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
    val overTarget = preset == PdfCompressPreset.TARGET_KB && compressedSize > targetKb * 1024L

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        PdfToolTopBar(
            title = "Compress PDF",
            subtitle = if (readyFile != null) {
                "$pageCount page(s) • ${preset.label}" + if (preset == PdfCompressPreset.TARGET_KB) " (≤${targetKb} KB)" else ""
            } else "Shrink PDF MB to KB offline",
            onBack = onBack
        )

        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val bmp = previewBmp
            if (readyFile == null) {
                PdfEmptyPicker(
                    icon = Icons.Default.Compress,
                    gradient = listOf(Color(0xFFEF4444), Color(0xFFB91C1C)),
                    heading = "Compress PDF (MB → KB)",
                    description = "Choose Extreme, Balanced, High HD, or exact Target KB for Sarkari portals — 100% offline.",
                    onPick = { pdfPicker.launch(arrayOf("application/pdf")) }
                )
            } else {
                if (bmp != null) {
                    Image(
                        bitmap = remember(bmp) { bmp.asImageBitmap() },
                        contentDescription = "Compressed preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp)
                            .pointerInput(Unit) {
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
                            .border(1.dp, Color(0xFFCBD5E1))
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
                            Text(PdfToolHelper.formatSize(origSize), color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text("→", color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold)
                            Text(PdfToolHelper.formatSize(compressedSize), color = if (overTarget) Color(0xFFFBBF24) else Color(0xFF34D399), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                            if (overTarget) {
                                Text("> ${targetKb}KB", color = Color(0xFFF87171), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            } else if (savedPct > 0) {
                                Text("(-$savedPct%)", color = Color(0xFFFDE68A), fontSize = 10.sp, fontWeight = FontWeight.Bold)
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
                drawerLabel = if (compressedSize > 0L) "${PdfToolHelper.formatSize(compressedSize)} • ${preset.label}" else "Compression Mode",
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
                                Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        if (p == PdfCompressPreset.TARGET_KB) "${targetKb}KB" else p.label,
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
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
        var txt by remember { mutableStateOf(targetKb.toString()) }
        Dialog(onDismissRequest = { showTargetDialog = false }) {
            Surface(shape = RoundedCornerShape(18.dp), color = Color(0xFF13242E), border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Target PDF Size (KB)", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    OutlinedTextField(
                        value = txt,
                        onValueChange = { txt = it.filter(Char::isDigit).take(5) },
                        label = { Text("KB (e.g. 100, 200, 500)", color = Color(0xFF2DD4BF)) },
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

    if (showUnlockDialog && lockedTempFile != null) {
        PdfUnlockGlassDialog(
            fileName = fileName,
            passwordError = unlockError,
            isBusy = isBusy,
            onDismiss = { showUnlockDialog = false; unlockError = null; lockedTempFile = null },
            onUnlock = { pw -> lockedTempFile?.let { ingest(it, fileName, pw) } }
        )
    }
}
