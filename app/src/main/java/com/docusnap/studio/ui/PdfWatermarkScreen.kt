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
import androidx.compose.foundation.shape.CircleShape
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
import com.docusnap.studio.core.PdfPasswordRequiredException
import com.docusnap.studio.core.PdfWrongPasswordException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix as PdfMatrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private enum class PageNumPos(val label: String) {
    BOTTOM_CENTER("Bottom C"),
    BOTTOM_RIGHT("Bottom R"),
    TOP_RIGHT("Top R")
}

private enum class PageNumFmt(val label: String) {
    SIMPLE("1"),
    OF_TOTAL("1 / N"),
    PAGE_PREFIX("Page 1")
}

private enum class WatermarkColor(val label: String, val r: Int, val g: Int, val b: Int, val composeCol: Color) {
    GREY("Grey", 120, 130, 140, Color(0xFF64748B)),
    RED("Red", 200, 38, 38, Color(0xFFDC2626)),
    BLUE("Blue", 37, 99, 235, Color(0xFF2563EB)),
    TEAL("Teal", 15, 118, 110, Color(0xFF0F766E))
}

@Composable
fun PdfWatermarkScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var readyFile by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var pageCount by remember { mutableIntStateOf(0) }
    var previewBmp by remember { mutableStateOf<Bitmap?>(null) }

    // Watermark options
    var watermarkOn by remember { mutableStateOf(true) }
    var watermarkText by remember { mutableStateOf("CONFIDENTIAL") }
    var wmOpacity by remember { mutableFloatStateOf(0.24f) }
    var wmFontSize by remember { mutableFloatStateOf(46f) }
    var wmDiagonal by remember { mutableStateOf(true) }
    var wmColor by remember { mutableStateOf(WatermarkColor.GREY) }

    // Page Number options
    var pageNumOn by remember { mutableStateOf(true) }
    var pageNumPos by remember { mutableStateOf(PageNumPos.BOTTOM_CENTER) }
    var pageNumFmt by remember { mutableStateOf(PageNumFmt.OF_TOTAL) }

    var lockedTempFile by remember { mutableStateOf<File?>(null) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }

    var drawerExpanded by remember { mutableStateOf(true) }
    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    fun ingest(file: File, name: String, password: String?) {
        isBusy = true
        busyLabel = if (password.isNullOrEmpty()) "Opening PDF..." else "Unlocking PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val (unlocked, count) = PdfToolHelper.openOrUnlock(ctx, file, password)
                val pv = PdfToolHelper.renderPage(unlocked, 0, maxSide = 1400, forPrint = true)
                withContext(Dispatchers.Main) {
                    readyFile = unlocked
                    fileName = name
                    pageCount = count
                    previewBmp = pv
                    zoom = 1f; pan = Offset.Zero
                    showUnlockDialog = false; unlockError = null; lockedTempFile = null
                    isBusy = false
                    EprintHaptics.confirm(view)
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
            isBusy = true; busyLabel = "Reading PDF..."
            scope.launch(Dispatchers.IO) {
                try {
                    val name = PdfToolHelper.queryName(ctx, uri, "Document.pdf")
                    val tmp = PdfToolHelper.copyToCache(ctx, uri, "wm")
                    withContext(Dispatchers.Main) { ingest(tmp, name, null) }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Cannot read PDF") }
                }
            }
        }
    }

    /** Strip non-ASCII chars safely for Helvetica Type1 PDF vector font. */
    fun sanitizeAscii(s: String): String = s.filter { it.code in 32..126 }.trim()

    fun buildStampedPdfToCache(): File {
        val src = readyFile ?: error("No PDF")
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val out = File(ctx.cacheDir, "Watermarked_PDF_${System.nanoTime()}.pdf")
        val cleanWm = sanitizeAscii(watermarkText)
        PDDocument.load(src).use { doc ->
            val total = doc.numberOfPages
            val wmFont = PDType1Font.HELVETICA_BOLD
            val numFont = PDType1Font.HELVETICA
            for (i in 0 until total) {
                val page = doc.getPage(i)
                val mb = page.mediaBox
                val pw = mb.width
                val ph = mb.height
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    if (watermarkOn && cleanWm.isNotEmpty()) {
                        cs.saveGraphicsState()
                        val gs = PDExtendedGraphicsState().apply {
                            nonStrokingAlphaConstant = wmOpacity.coerceIn(0.05f, 0.90f)
                        }
                        cs.setGraphicsStateParameters(gs)
                        cs.setNonStrokingColor(wmColor.r, wmColor.g, wmColor.b)
                        val tw = (wmFont.getStringWidth(cleanWm) / 1000f) * wmFontSize
                        cs.beginText()
                        cs.setFont(wmFont, wmFontSize)
                        val m = PdfMatrix()
                        m.translate(pw * 0.5f, ph * 0.5f)
                        if (wmDiagonal) m.rotate(Math.toRadians(45.0))
                        m.translate(-tw * 0.5f, -wmFontSize * 0.35f)
                        cs.setTextMatrix(m)
                        cs.showText(cleanWm)
                        cs.endText()
                        cs.restoreGraphicsState()
                    }
                    if (pageNumOn) {
                        val label = when (pageNumFmt) {
                            PageNumFmt.SIMPLE -> "${i + 1}"
                            PageNumFmt.OF_TOTAL -> "${i + 1} / $total"
                            PageNumFmt.PAGE_PREFIX -> "Page ${i + 1}"
                        }
                        val fSize = 11f
                        val lw = (numFont.getStringWidth(label) / 1000f) * fSize
                        val tx = when (pageNumPos) {
                            PageNumPos.BOTTOM_CENTER -> (pw - lw) * 0.5f
                            PageNumPos.BOTTOM_RIGHT -> pw - lw - 28f
                            PageNumPos.TOP_RIGHT -> pw - lw - 28f
                        }
                        val ty = when (pageNumPos) {
                            PageNumPos.TOP_RIGHT -> ph - 26f
                            else -> 20f
                        }
                        cs.saveGraphicsState()
                        cs.setNonStrokingColor(60, 70, 85)
                        cs.beginText()
                        cs.setFont(numFont, fSize)
                        cs.newLineAtOffset(tx, ty)
                        cs.showText(label)
                        cs.endText()
                        cs.restoreGraphicsState()
                    }
                }
            }
            doc.save(out)
        }
        return out
    }

    val canSave = readyFile != null && ((watermarkOn && sanitizeAscii(watermarkText).isNotEmpty()) || pageNumOn)

    fun saveOutput() {
        if (!canSave) {
            EprintNotifier.notifyError("Enable watermark or page no.")
            return
        }
        isBusy = true
        busyLabel = "Applying vector overlay..."
        scope.launch(Dispatchers.IO) {
            try {
                val out = buildStampedPdfToCache()
                val uri = PdfToolHelper.savePdfFileToDownloads(ctx, out, "Watermarked_PDF_${System.currentTimeMillis()}.pdf")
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
        if (!canSave) return
        isBusy = true
        busyLabel = "Preparing PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val out = buildStampedPdfToCache()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, out, "application/pdf", "Share Watermarked PDF")
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Share failed") }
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
        PdfToolTopBar(
            title = "Page No. & Watermark",
            subtitle = if (readyFile != null) "$pageCount page(s) • Lossless vector text overlay" else "Add watermark & page numbers",
            onBack = onBack
        )

        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val bmp = previewBmp
            if (readyFile == null || bmp == null) {
                PdfEmptyPicker(
                    icon = Icons.Default.TextFields,
                    gradient = listOf(Color(0xFF6366F1), Color(0xFF4F46E5)),
                    heading = "Watermark & Page Numbers",
                    description = "Stamp diagonal CONFIDENTIAL/shop name watermarks and crisp page numbers onto every page — 100% lossless vector.",
                    onPick = { pdfPicker.launch(arrayOf("application/pdf")) }
                )
            } else {
                val pageAspect = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
                Box(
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
                        .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .aspectRatio(pageAspect)
                            .background(Color.White)
                            .border(1.dp, Color(0xFFCBD5E1))
                    ) {
                        Image(
                            bitmap = remember(bmp) { bmp.asImageBitmap() },
                            contentDescription = "Watermark preview",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (watermarkOn && watermarkText.isNotBlank()) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    watermarkText,
                                    color = wmColor.composeCol.copy(alpha = wmOpacity),
                                    fontSize = (wmFontSize * 0.45f).sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    modifier = Modifier.graphicsLayer(rotationZ = if (wmDiagonal) -45f else 0f)
                                )
                            }
                        }
                        if (pageNumOn) {
                            val numLbl = when (pageNumFmt) {
                                PageNumFmt.SIMPLE -> "1"
                                PageNumFmt.OF_TOTAL -> "1 / $pageCount"
                                PageNumFmt.PAGE_PREFIX -> "Page 1"
                            }
                            val align = when (pageNumPos) {
                                PageNumPos.BOTTOM_CENTER -> Alignment.BottomCenter
                                PageNumPos.BOTTOM_RIGHT -> Alignment.BottomEnd
                                PageNumPos.TOP_RIGHT -> Alignment.TopEnd
                            }
                            Text(
                                numLbl,
                                color = Color(0xFF334155),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.align(align).padding(10.dp)
                            )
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
                drawerLabel = "Watermark & Page No. settings",
                expandedContent = {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Surface(
                            onClick = { watermarkOn = !watermarkOn; EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (watermarkOn) Color(0xFF0F766E) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (watermarkOn) Color(0xFF2DD4BF) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text("Watermark: ${if (watermarkOn) "ON" else "OFF"}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Surface(
                            onClick = { pageNumOn = !pageNumOn; EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (pageNumOn) Color(0xFF0F766E) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (pageNumOn) Color(0xFF2DD4BF) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text("Page No: ${if (pageNumOn) "ON" else "OFF"}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    if (watermarkOn) {
                        OutlinedTextField(
                            value = watermarkText,
                            onValueChange = { watermarkText = it.take(32) },
                            label = { Text("Watermark text (English)", color = Color(0xFF2DD4BF), fontSize = 10.sp) },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = Color(0xFF2DD4BF),
                                unfocusedBorderColor = Color(0xFF64748B)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            WatermarkColor.entries.forEach { wc ->
                                Surface(
                                    onClick = { wmColor = wc; EprintHaptics.tick(view) },
                                    color = wc.composeCol,
                                    shape = CircleShape,
                                    border = BorderStroke(
                                        if (wmColor == wc) 2.2.dp else 1.dp,
                                        if (wmColor == wc) Color(0xFF2DD4BF) else Color.White.copy(alpha = 0.4f)
                                    ),
                                    modifier = Modifier.size(22.dp)
                                ) {}
                            }
                            Surface(
                                onClick = { wmDiagonal = !wmDiagonal; EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(7.dp),
                                color = Color(0xFF152A35),
                                border = BorderStroke(1.dp, Color(0xFF284656))
                            ) {
                                Text(if (wmDiagonal) "45°" else "0°", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                            }
                            Text("Fade ${(wmOpacity * 100).roundToInt()}%", color = Color(0xFF94A3B8), fontSize = 9.5.sp)
                            Slider(
                                value = wmOpacity,
                                onValueChange = { wmOpacity = it },
                                valueRange = 0.08f..0.65f,
                                colors = SliderDefaults.colors(thumbColor = Color(0xFF2DD4BF), activeTrackColor = Color(0xFF0F766E)),
                                modifier = Modifier.weight(1f).height(22.dp)
                            )
                        }
                    }
                    if (pageNumOn) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            PageNumPos.entries.forEach { pos ->
                                val sel = pageNumPos == pos
                                Surface(
                                    onClick = { pageNumPos = pos; EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(7.dp),
                                    color = if (sel) Color(0xFF0284C7) else Color(0xFF152A35),
                                    border = BorderStroke(1.dp, if (sel) Color(0xFF7DD3FC) else Color(0xFF284656)),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(Modifier.padding(vertical = 5.dp), contentAlignment = Alignment.Center) {
                                        Text(pos.label, color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            PageNumFmt.entries.forEach { fmt ->
                                val sel = pageNumFmt == fmt
                                Surface(
                                    onClick = { pageNumFmt = fmt; EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(7.dp),
                                    color = if (sel) Color(0xFFF59E0B) else Color(0xFF152A35),
                                    border = BorderStroke(1.dp, if (sel) Color(0xFFFDE68A) else Color(0xFF284656)),
                                    modifier = Modifier.weight(0.9f)
                                ) {
                                    Box(Modifier.padding(vertical = 5.dp), contentAlignment = Alignment.Center) {
                                        Text(fmt.label, color = if (sel) Color(0xFF1C1917) else Color.White, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold)
                                    }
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
                        enabled = !isBusy && canSave,
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Save PDF", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Surface(
                        onClick = { if (!isBusy && canSave) shareOutput() },
                        shape = RoundedCornerShape(9.dp),
                        color = if (canSave) Color(0xFF1A3A4A) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (canSave) Color(0xFF2DD4BF) else Color(0xFF284656)),
                        modifier = Modifier.size(36.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Share, "Share", tint = if (canSave) Color(0xFF2DD4BF) else Color(0xFF64748B), modifier = Modifier.size(18.dp)) } }
                }
            )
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
