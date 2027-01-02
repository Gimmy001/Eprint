package com.docusnap.studio.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RectF
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.docusnap.studio.core.loadBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import kotlin.math.min
import kotlin.math.roundToInt

private enum class PdfPageMode(val label: String) {
    A4_PORTRAIT("A4 Port"),
    A4_LANDSCAPE("A4 Land"),
    FIT_IMAGE("Fit Photo")
}

private enum class PdfMarginOpt(val label: String, val pt: Float) {
    NONE("No Margin", 0f),
    SMALL("Small", 18f),
    NORMAL("Normal", 32f)
}

private data class PdfPhotoItem(val id: Long, val uri: Uri, val bmp: Bitmap)

private fun writeImagesToPdfStream(
    ctx: Context,
    out: OutputStream,
    items: List<PdfPhotoItem>,
    pageMode: PdfPageMode,
    margin: PdfMarginOpt,
    highQuality: Boolean
) {
    PDFBoxResourceLoader.init(ctx.applicationContext)
    PDDocument().use { doc ->
        val maxRenderSide = if (highQuality) 4096 else 1600

        items.forEach { item ->
            val reloaded = try {
                loadBitmap(ctx, item.uri, maxRenderSide)
            } catch (_: Exception) {
                null
            }
            val src = reloaded ?: item.bmp
            val isTempReload = reloaded != null

            val pageW: Float
            val pageH: Float
            when (pageMode) {
                PdfPageMode.A4_PORTRAIT -> { pageW = 595.28f; pageH = 841.89f }
                PdfPageMode.A4_LANDSCAPE -> { pageW = 841.89f; pageH = 595.28f }
                PdfPageMode.FIT_IMAGE -> {
                    val longPt = 841.89f
                    if (src.width >= src.height) {
                        pageW = longPt
                        pageH = (longPt * (src.height.toFloat() / src.width)).coerceAtLeast(120f)
                    } else {
                        pageH = longPt
                        pageW = (longPt * (src.width.toFloat() / src.height)).coerceAtLeast(120f)
                    }
                }
            }

            val m = if (pageMode == PdfPageMode.FIT_IMAGE) 0f else margin.pt
            val page = PDPage(PDRectangle(pageW, pageH))
            doc.addPage(page)
            val pdImg = if (highQuality) {
                LosslessFactory.createFromImage(doc, src)
            } else {
                JPEGFactory.createFromImage(doc, src, 0.85f)
            }

            val availW = (pageW - m * 2f).coerceAtLeast(20f)
            val availH = (pageH - m * 2f).coerceAtLeast(20f)
            val fit = min(availW / src.width.toFloat(), availH / src.height.toFloat())
            val dw = src.width * fit
            val dh = src.height * fit
            val left = (pageW - dw) / 2f
            val bottom = (pageH - dh) / 2f
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(pdImg, left, bottom, dw, dh)
            }

            if (isTempReload && src !== item.bmp) src.recycle()
        }
        doc.save(out)
    }
}

private fun saveImagesPdf(
    ctx: Context,
    items: List<PdfPhotoItem>,
    pageMode: PdfPageMode,
    margin: PdfMarginOpt,
    highQuality: Boolean
): Uri {
    val firstOrigName = items.firstOrNull()?.uri?.let { PdfToolHelper.queryName(ctx, it, "Image") }
    val name = PdfToolHelper.buildCleanOutputName(firstOrigName, "to_PDF", "pdf", fallbackBase = "Image")
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Eprint")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create PDF")
    try {
        resolver.openOutputStream(uri)?.use { out ->
            writeImagesToPdfStream(ctx, out, items, pageMode, margin, highQuality)
        } ?: error("Could not open stream")
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}

@Composable
fun ImageToPdfScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val items = remember { mutableStateListOf<PdfPhotoItem>() }
    var nextId by remember { mutableLongStateOf(1L) }
    var activeIdx by remember { mutableIntStateOf(0) }
    var pageMode by remember { mutableStateOf(PdfPageMode.A4_PORTRAIT) }
    var margin by remember { mutableStateOf(PdfMarginOpt.SMALL) }
    var highQuality by remember { mutableStateOf(true) }
    var drawerExpanded by remember { mutableStateOf(false) }

    var isBusy by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf("") }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    val picker = rememberLauncherForActivityResult(PickMultipleVisualMedia(maxItems = 30)) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            isBusy = true
            busyText = "Loading ${uris.size} photo(s)..."
            scope.launch(Dispatchers.IO) {
                val loaded = mutableListOf<Pair<Uri, Bitmap>>()
                uris.forEach { uri ->
                    try {
                        val bmp = loadBitmap(ctx, uri, 2400)
                        loaded.add(uri to bmp)
                    } catch (_: Exception) {}
                }
                withContext(Dispatchers.Main) {
                    loaded.forEach { (u, b) -> items.add(PdfPhotoItem(nextId++, u, b)) }
                    if (items.isNotEmpty() && activeIdx >= items.size) activeIdx = 0
                    isBusy = false
                    EprintHaptics.confirm(view)
                }
            }
        }
    }

    fun savePdf() {
        if (items.isEmpty()) return
        val snap = items.toList()
        isBusy = true
        busyText = "Building ${snap.size}-page PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val uri = saveImagesPdf(ctx, snap, pageMode, margin, highQuality)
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
        if (items.isEmpty()) return
        val snap = items.toList()
        isBusy = true
        busyText = "Preparing PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val file = File(ctx.cacheDir, "Image_to_PDF_Share_${System.currentTimeMillis()}.pdf")
                file.outputStream().use { writeImagesToPdfStream(ctx, it, snap, pageMode, margin, highQuality) }
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, file, "application/pdf", "Share PDF")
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

    BackHandler(onBack = onBack)

    val safeActive = activeIdx.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    val activeItem = items.getOrNull(safeActive)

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
                Text(EprintLang.t("Image to PDF", "इमेज से PDF"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                if (items.isNotEmpty()) {
                    Text(
                        EprintLang.t(
                            "${items.size} page(s) • ${pageMode.label} • ${if (highQuality) "HD" else "Balanced"}",
                            "${items.size} पेज • ${pageMode.label} • ${if (highQuality) "HD" else "सामान्य"}"
                        ),
                        color = Color(0xFF2DD4BF),
                        fontSize = 10.sp
                    )
                }
            }
        }

        // Preview Canvas (Always-on 2-finger pinch-zoom & pan)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            if (activeItem == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(28.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .background(Brush.linearGradient(listOf(Color(0xFFDC2626), Color(0xFF991B1B))), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.PictureAsPdf, null, tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    Text(EprintLang.t("Images to HD A4 PDF", "फ़ोटो से HD A4 PDF"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        EprintLang.t(
                            "Pick up to 30 photos, reorder pages, choose A4 portrait/landscape or fit-to-photo, and export a crisp PDF.",
                            "30 फ़ोटो तक चुनें, क्रम बदलें, A4 पोर्ट्रेट/लैंडस्केप या फ़िट चुनें और साफ़ HD PDF बनाएँ।"
                        ),
                        color = Color(0xFF94A3B8),
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(EprintLang.t("Select Photos", "फ़ोटो चुनें"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            } else {
                val img = remember(activeItem.bmp) { activeItem.bmp.asImageBitmap() }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .pointerInput(activeItem.id) {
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
                                        val newZ = (zoom * z).coerceIn(1f, 6f)
                                        val cent = ev.calculateCentroid(useCurrent = true)
                                        val adj = (cent - Offset(vw / 2f, vh / 2f) - pan) * (1f - newZ / oldZ)
                                        zoom = newZ
                                        if (newZ <= 1.01f) { zoom = 1f; pan = Offset.Zero }
                                        else {
                                            val maxX = vw * (newZ - 1f) * 0.65f + 60f
                                            val maxY = vh * (newZ - 1f) * 0.65f + 60f
                                            pan = Offset((pan.x + p.x + adj.x).coerceIn(-maxX, maxX), (pan.y + p.y + adj.y).coerceIn(-maxY, maxY))
                                        }
                                        ev.changes.forEach { it.consume() }
                                    } else if (pressed.size == 1 && !didPinch && zoom > 1.02f) {
                                        val ch = pressed.first()
                                        val d = ch.position - ch.previousPosition
                                        val maxX = vw * (zoom - 1f) * 0.65f + 60f
                                        val maxY = vh * (zoom - 1f) * 0.65f + 60f
                                        pan = Offset((pan.x + d.x).coerceIn(-maxX, maxX), (pan.y + d.y).coerceIn(-maxY, maxY))
                                        ch.consume()
                                    }
                                } while (ev.changes.any { it.pressed })
                            }
                        }
                ) {
                    val bmp = activeItem.bmp
                    val pRatio = when (pageMode) {
                        PdfPageMode.A4_PORTRAIT -> 595f / 842f
                        PdfPageMode.A4_LANDSCAPE -> 842f / 595f
                        PdfPageMode.FIT_IMAGE -> bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
                    }
                    val availW = size.width * 0.88f
                    val availH = size.height * 0.88f
                    val boxW: Float
                    val boxH: Float
                    if (availW / availH > pRatio) {
                        boxH = availH * zoom
                        boxW = boxH * pRatio
                    } else {
                        boxW = availW * zoom
                        boxH = boxW / pRatio
                    }
                    val mFrac = when (pageMode) {
                        PdfPageMode.FIT_IMAGE -> 0f
                        PdfPageMode.A4_LANDSCAPE -> margin.pt / 841.89f
                        PdfPageMode.A4_PORTRAIT -> margin.pt / 595.28f
                    }
                    val padPx = boxW * mFrac
                    withTransform({ translate(size.width / 2f + pan.x, size.height / 2f + pan.y) }) {
                        drawRect(Color.White, topLeft = Offset(-boxW / 2f, -boxH / 2f), size = androidx.compose.ui.geometry.Size(boxW, boxH))
                        val innerW = (boxW - padPx * 2f).coerceAtLeast(10f)
                        val innerH = (boxH - padPx * 2f).coerceAtLeast(10f)
                        val f = min(innerW / bmp.width.toFloat(), innerH / bmp.height.toFloat())
                        val dw = bmp.width * f
                        val dh = bmp.height * f
                        drawImage(
                            image = img,
                            dstOffset = IntOffset((-dw / 2f).roundToInt(), (-dh / 2f).roundToInt()),
                            dstSize = IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1))
                        )
                    }
                }

                // Page badge
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xCC0A141A),
                    border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                ) {
                    Text(
                        "Page ${safeActive + 1} / ${items.size}",
                        color = Color(0xFF2DD4BF),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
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

        // Thumbnail Strip (if photos loaded)
        if (items.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().background(Color(0xFF0D1B23)).padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                itemsIndexed(items, key = { _, it -> it.id }) { idx, item ->
                    val sel = idx == safeActive
                    Box(
                        modifier = Modifier
                            .size(width = 50.dp, height = 64.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .border(if (sel) 2.dp else 1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656), RoundedCornerShape(8.dp))
                            .clickable { activeIdx = idx; zoom = 1f; pan = Offset.Zero }
                    ) {
                        Image(
                            bitmap = remember(item.bmp) { item.bmp.asImageBitmap() },
                            contentDescription = "Page ${idx + 1}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .background(Color(0xAA0A141A))
                                .padding(vertical = 1.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("${idx + 1}", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Expandable ^ Drawer
        EprintExpandableDrawer(
            expanded = drawerExpanded,
            onToggle = { drawerExpanded = !drawerExpanded; EprintHaptics.tick(view) },
            drawerLabel = "${pageMode.label} • ${margin.label} • ${if (highQuality) "HD" else "Balanced"}",
            expandedContent = {
                // Reorder & Delete active page
                if (activeItem != null) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Surface(
                            onClick = {
                                if (safeActive > 0) {
                                    val moved = items.removeAt(safeActive)
                                    items.add(safeActive - 1, moved)
                                    activeIdx = safeActive - 1
                                    EprintHaptics.tick(view)
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.ArrowBack, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("Move Left", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Surface(
                            onClick = {
                                if (safeActive < items.lastIndex) {
                                    val moved = items.removeAt(safeActive)
                                    items.add(safeActive + 1, moved)
                                    activeIdx = safeActive + 1
                                    EprintHaptics.tick(view)
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                                Text("Move Right", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(3.dp))
                                Icon(Icons.Default.ArrowForward, null, tint = Color.White, modifier = Modifier.size(14.dp))
                            }
                        }
                        Surface(
                            onClick = {
                                items.removeAt(safeActive)
                                activeIdx = (safeActive - 1).coerceAtLeast(0)
                                EprintHaptics.tick(view)
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFEF4444).copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.55f))
                        ) {
                            Box(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.DeleteOutline, "Remove photo", tint = Color(0xFFF87171), modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                // Page Mode
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    PdfPageMode.entries.forEach { m ->
                        val sel = pageMode == m
                        Surface(
                            onClick = { pageMode = m; EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text(m.label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                // Margin + Quality
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    PdfMarginOpt.entries.forEach { mg ->
                        val sel = margin == mg
                        Surface(
                            onClick = { margin = mg; EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (sel) Color(0xFF0284C7) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (sel) Color(0xFF7DD3FC) else Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text(mg.label, color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Surface(
                        onClick = { highQuality = !highQuality; EprintHaptics.tick(view) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (highQuality) Color(0xFFF59E0B) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (highQuality) Color(0xFFFDE68A) else Color(0xFF284656))
                    ) {
                        Text(
                            if (highQuality) "HD" else "Lite",
                            color = if (highQuality) Color(0xFF1C1917) else Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            },
            primaryContent = {
                Surface(
                    onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                    shape = RoundedCornerShape(9.dp),
                    color = Color(0xFF2DD4BF),
                    modifier = Modifier.height(36.dp)
                ) {
                    Row(Modifier.padding(horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.AddPhotoAlternate, null, tint = Color(0xFF042F2E), modifier = Modifier.size(16.dp))
                        Text("Add", color = Color(0xFF042F2E), fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
                Button(
                    onClick = { savePdf() },
                    enabled = items.isNotEmpty() && !isBusy,
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                    modifier = Modifier.weight(1f).height(36.dp)
                ) {
                    Icon(Icons.Default.PictureAsPdf, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Save PDF", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                }
                Surface(
                    onClick = { if (items.isNotEmpty() && !isBusy) sharePdf() },
                    shape = RoundedCornerShape(9.dp),
                    color = if (items.isNotEmpty()) Color(0xFF1A3A4A) else Color(0xFF152A35),
                    border = BorderStroke(1.dp, if (items.isNotEmpty()) Color(0xFF2DD4BF) else Color(0xFF284656)),
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Share, "Share PDF", tint = if (items.isNotEmpty()) Color(0xFF2DD4BF) else Color(0xFF64748B), modifier = Modifier.size(18.dp))
                    }
                }
            }
        )
    }
}
