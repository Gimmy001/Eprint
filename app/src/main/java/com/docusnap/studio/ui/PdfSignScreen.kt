package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.docusnap.studio.core.PdfPasswordRequiredException
import com.docusnap.studio.core.PdfWrongPasswordException
import com.docusnap.studio.core.loadBitmap
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.util.Matrix as PdfMatrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

private data class DrawStroke(val points: List<Offset>, val colorInt: Int, val widthPx: Float)

/** Auto-clean white paper background from uploaded signature images to crisp transparent ink. */
private fun extractTransparentSignature(src: Bitmap): Bitmap {
    val w = src.width
    val h = src.height
    val pix = IntArray(w * h)
    src.getPixels(pix, 0, w, 0, 0, w, h)
    var hasAlpha = false
    for (c in pix) {
        if (((c ushr 24) and 0xFF) < 200) {
            hasAlpha = true
            break
        }
    }
    if (hasAlpha) return src.copy(Bitmap.Config.ARGB_8888, false)
    val out = IntArray(w * h)
    for (i in pix.indices) {
        val c = pix[i]
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        val lum = (r * 299 + g * 587 + b * 114) / 1000
        if (lum >= 200) {
            out[i] = AndroidColor.TRANSPARENT
        } else {
            val alpha = ((200 - lum) * 255 / 140).coerceIn(0, 255)
            out[i] = AndroidColor.argb(alpha, r, g, b)
        }
    }
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
}

@Composable
fun PdfSignScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var readyFile by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var pageCount by remember { mutableIntStateOf(0) }
    var pageIdx by remember { mutableIntStateOf(0) }
    var pageBmp by remember { mutableStateOf<Bitmap?>(null) }

    // Signature bitmap + placement (normalized 0..1 relative to page)
    var signBmp by remember { mutableStateOf<Bitmap?>(null) }
    var signCx by remember { mutableFloatStateOf(0.72f) }
    var signCy by remember { mutableFloatStateOf(0.84f) }
    var signWidthFrac by remember { mutableFloatStateOf(0.28f) }
    var signRotDeg by remember { mutableFloatStateOf(0f) }
    var applyAllPages by remember { mutableStateOf(false) }

    var showDrawPad by remember { mutableStateOf(false) }
    var lockedTempFile by remember { mutableStateOf<File?>(null) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }

    var drawerExpanded by remember { mutableStateOf(true) }
    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    fun loadPage(file: File, idx: Int) {
        isBusy = true
        busyLabel = "Loading page ${idx + 1}..."
        scope.launch(Dispatchers.IO) {
            val bmp = PdfToolHelper.renderPage(file, idx, maxSide = 1600, forPrint = true)
            withContext(Dispatchers.Main) {
                if (bmp != null) {
                    pageBmp = bmp
                    pageIdx = idx
                }
                isBusy = false
            }
        }
    }

    fun ingest(file: File, name: String, password: String?) {
        isBusy = true
        busyLabel = if (password.isNullOrEmpty()) "Opening PDF..." else "Unlocking PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val (unlocked, count) = PdfToolHelper.openOrUnlock(ctx, file, password)
                val bmp = PdfToolHelper.renderPage(unlocked, 0, maxSide = 1600, forPrint = true)
                withContext(Dispatchers.Main) {
                    val prevReady = readyFile
                    val prevLocked = lockedTempFile
                    readyFile = unlocked
                    fileName = name
                    pageCount = count
                    pageIdx = 0
                    pageBmp = bmp
                    zoom = 1f; pan = Offset.Zero
                    showUnlockDialog = false; unlockError = null; lockedTempFile = null
                    if (prevReady != null && prevReady != unlocked) prevReady.delete()
                    if (prevLocked != null && prevLocked != unlocked) prevLocked.delete()
                    if (file != unlocked) file.delete()
                    isBusy = false
                    EprintHaptics.confirm(view)
                }
            } catch (_: PdfPasswordRequiredException) {
                withContext(Dispatchers.Main) {
                    val prevLocked = lockedTempFile
                    if (prevLocked != null && prevLocked != file) prevLocked.delete()
                    isBusy = false; lockedTempFile = file; fileName = name; unlockError = null; showUnlockDialog = true
                }
            } catch (_: PdfWrongPasswordException) {
                withContext(Dispatchers.Main) {
                    isBusy = false; unlockError = EprintLang.t("Wrong password — try again", "गलत पासवर्ड — फिर प्रयास करें"); showUnlockDialog = true
                }
            } catch (_: OutOfMemoryError) {
                if (file != readyFile && file != lockedTempFile) file.delete()
                System.gc()
                withContext(Dispatchers.Main) {
                    isBusy = false; showUnlockDialog = false; EprintNotifier.notifyError(EprintLang.t("PDF too large for memory", "PDF मेमोरी के लिए बहुत बड़ी है"))
                }
            } catch (_: Exception) {
                if (file != readyFile && file != lockedTempFile) file.delete()
                withContext(Dispatchers.Main) {
                    isBusy = false; showUnlockDialog = false; EprintNotifier.notifyError(EprintLang.t("Cannot open PDF", "PDF खुल नहीं सकी"))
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
                    val tmp = PdfToolHelper.copyToCache(ctx, uri, "sign")
                    withContext(Dispatchers.Main) { ingest(tmp, name, null) }
                } catch (_: OutOfMemoryError) {
                    System.gc()
                    withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है")) }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError(EprintLang.t("Cannot read PDF", "PDF पढ़ी नहीं जा सकी")) }
                }
            }
        }
    }

    val signImgPicker = rememberLauncherForActivityResult(PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    val raw = loadBitmap(ctx, uri, 1400)
                    val clean = extractTransparentSignature(raw)
                    withContext(Dispatchers.Main) {
                        signBmp = clean
                        EprintHaptics.confirm(view)
                    }
                } catch (_: OutOfMemoryError) {
                    System.gc()
                    withContext(Dispatchers.Main) { EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है")) }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) { EprintNotifier.notifyError(EprintLang.t("Cannot load signature", "हस्ताक्षर लोड नहीं हुए")) }
                }
            }
        }
    }

    fun buildSignedPdfToCache(): File {
        val src = readyFile ?: error("No PDF")
        val sig = signBmp ?: error("Add signature first")
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val out = File(ctx.cacheDir, "Signed_PDF_${System.nanoTime()}.pdf")
        PDDocument.load(src).use { doc ->
            val pdSig = LosslessFactory.createFromImage(doc, sig)
            val targets = if (applyAllPages) (0 until doc.numberOfPages).toList() else listOf(pageIdx.coerceIn(0, doc.numberOfPages - 1))
            val sigAspect = sig.height.toFloat() / sig.width.toFloat().coerceAtLeast(1f)
            targets.forEach { tIdx ->
                val page = doc.getPage(tIdx)
                val mb = page.mediaBox
                val pw = mb.width
                val ph = mb.height
                val sw = pw * signWidthFrac
                val sh = sw * sigAspect
                val cx = pw * signCx
                val cy = ph * (1f - signCy) // PDF Y-axis starts at bottom!
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.saveGraphicsState()
                    val m = PdfMatrix()
                    m.translate(cx, cy)
                    if (signRotDeg != 0f) {
                        m.rotate(Math.toRadians((-signRotDeg).toDouble()))
                    }
                    m.translate(-sw * 0.5f, -sh * 0.5f)
                    m.scale(sw, sh)
                    cs.transform(m)
                    cs.drawImage(pdSig, 0f, 0f, 1f, 1f)
                    cs.restoreGraphicsState()
                }
            }
            doc.save(out)
        }
        return out
    }

    fun saveOutput() {
        if (readyFile == null || signBmp == null) {
            EprintNotifier.notifyError(EprintLang.t("Draw or pick a signature", "पहले हस्ताक्षर बनाएँ या चुनें"))
            return
        }
        isBusy = true
        busyLabel = "Embedding lossless signature..."
        scope.launch(Dispatchers.IO) {
            var out: File? = null
            try {
                val ready = buildSignedPdfToCache()
                out = ready
                val outName = PdfToolHelper.buildCleanOutputName(fileName, "Signed", "pdf")
                val uri = PdfToolHelper.savePdfFileToDownloads(ctx, ready, outName)
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintNotifier.notifyPdfSaved(savedUri = uri)
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है")) }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError(EprintLang.t("Save failed", "सेव नहीं हुआ")) }
            } finally {
                out?.delete()
            }
        }
    }

    fun shareOutput() {
        if (readyFile == null || signBmp == null) return
        isBusy = true
        busyLabel = "Preparing signed PDF..."
        scope.launch(Dispatchers.IO) {
            var out: File? = null
            try {
                val ready = buildSignedPdfToCache()
                out = ready
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, ready, "application/pdf", "Share Signed PDF")
                }
            } catch (_: OutOfMemoryError) {
                out?.delete()
                System.gc()
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है")) }
            } catch (_: Exception) {
                out?.delete()
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError(EprintLang.t("Share failed", "शेयर नहीं हुआ")) }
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
            title = EprintLang.t("Sign PDF", "PDF पर साइन करें"),
            subtitle = if (readyFile != null) {
                EprintLang.t(
                    "Page ${pageIdx + 1}/$pageCount • Lossless vector overlay",
                    "पेज ${pageIdx + 1}/$pageCount • लॉसलेस वेक्टर ओवरले"
                )
            } else EprintLang.t("Draw or import signature onto any PDF", "किसी भी PDF पर हस्ताक्षर बनाएँ या लगाएँ"),
            onBack = onBack,
            trailing = {
                if (readyFile != null && pageCount > 1) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(onClick = { if (!isBusy && pageIdx > 0) readyFile?.let { loadPage(it, pageIdx - 1) } }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.ChevronLeft, null, tint = Color.White)
                        }
                        Text("${pageIdx + 1}/$pageCount", color = Color(0xFF2DD4BF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { if (!isBusy && pageIdx < pageCount - 1) readyFile?.let { loadPage(it, pageIdx + 1) } }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.ChevronRight, null, tint = Color.White)
                        }
                    }
                }
            }
        )

        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val bmp = pageBmp
            if (readyFile == null || bmp == null) {
                PdfEmptyPicker(
                    icon = Icons.Default.Draw,
                    gradient = listOf(Color(0xFF2563EB), Color(0xFF1D4ED8)),
                    heading = EprintLang.t("Sign Any PDF (Lossless)", "किसी भी PDF पर साइन करें"),
                    description = EprintLang.t(
                        "Draw with finger or pick a signature photo, drag/resize/rotate anywhere, and embed onto original vector PDF.",
                        "उंगली से साइन बनाएँ या फ़ोटो चुनें, कहीं भी घुमाएँ/बड़ा-छोटा करें और मूल PDF पर लॉसलेस जोड़ें।"
                    ),
                    onPick = { pdfPicker.launch(arrayOf("application/pdf")) }
                )
            } else {
                val pImg = remember(bmp) { bmp.asImageBitmap() }
                val sBmp = signBmp
                val sImg = remember(sBmp) { sBmp?.asImageBitmap() }

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp)
                        .pointerInput(bmp, sBmp) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var didPinch = false
                                do {
                                    val ev = awaitPointerEvent()
                                    if (ev.changes.count { it.pressed } >= 2) {
                                        didPinch = true
                                        val z = ev.calculateZoom()
                                        val p = ev.calculatePan()
                                        val nz = (zoom * z).coerceIn(1f, 4f)
                                        zoom = nz
                                        val maxPx = ((nz - 1f) * size.width * 0.5f).coerceAtLeast(0f)
                                        val maxPy = ((nz - 1f) * size.height * 0.5f).coerceAtLeast(0f)
                                        pan = if (nz <= 1.02f) Offset.Zero else Offset(
                                            (pan.x + p.x).coerceIn(-maxPx, maxPx),
                                            (pan.y + p.y).coerceIn(-maxPy, maxPy)
                                        )
                                        ev.changes.forEach { it.consume() }
                                    } else if (!didPinch && sBmp != null) {
                                        val ch = ev.changes.firstOrNull { it.pressed } ?: break
                                        val fit = min(size.width / bmp.width.toFloat(), size.height / bmp.height.toFloat())
                                        val dw = (bmp.width * fit * zoom).coerceAtLeast(1f)
                                        val dh = (bmp.height * fit * zoom).coerceAtLeast(1f)
                                        val dx = (ch.position.x - ch.previousPosition.x) / dw
                                        val dy = (ch.position.y - ch.previousPosition.y) / dh
                                        signCx = (signCx + dx).coerceIn(0.05f, 0.95f)
                                        signCy = (signCy + dy).coerceIn(0.05f, 0.95f)
                                        ch.consume()
                                    }
                                } while (ev.changes.any { it.pressed })
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val pageAspect = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y),
                        contentAlignment = Alignment.Center
                    ) {
                        BoxWithConstraints(
                            modifier = Modifier
                                .aspectRatio(pageAspect)
                                .background(Color.White)
                                .border(1.dp, Color(0xFFCBD5E1))
                        ) {
                            Image(bitmap = pImg, contentDescription = "PDF page", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                            if (sImg != null && sBmp != null) {
                                val sigAspect = sBmp.height.toFloat() / sBmp.width.toFloat().coerceAtLeast(1f)
                                val swDp = maxWidth * signWidthFrac
                                val shDp = swDp * sigAspect
                                val leftDp = maxWidth * signCx - swDp * 0.5f
                                val topDp = maxHeight * signCy - shDp * 0.5f
                                Box(
                                    modifier = Modifier
                                        .offset(x = leftDp, y = topDp)
                                        .size(width = swDp, height = shDp)
                                        .graphicsLayer(rotationZ = signRotDeg)
                                        .border(1.4.dp, Color(0xFF2DD4BF), RoundedCornerShape(4.dp))
                                ) {
                                    Image(bitmap = sImg, contentDescription = "Signature", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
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
                drawerLabel = if (signBmp != null) "Drag sig to move • ${(signWidthFrac * 100).roundToInt()}% • ${signRotDeg.roundToInt()}°" else "Add signature",
                expandedContent = {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Surface(
                            onClick = { showDrawPad = true; EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(9.dp),
                            color = Color(0xFF0F766E),
                            border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(Modifier.padding(vertical = 7.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Draw, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Draw Sign", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Surface(
                            onClick = { signImgPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            shape = RoundedCornerShape(9.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(Modifier.padding(vertical = 7.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Image, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Upload Sign", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Surface(
                            onClick = { applyAllPages = !applyAllPages; EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(9.dp),
                            color = if (applyAllPages) Color(0xFF0284C7) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (applyAllPages) Color(0xFF7DD3FC) else Color(0xFF284656))
                        ) {
                            Text(
                                if (applyAllPages) "All Pages" else "This Page",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp)
                            )
                        }
                    }
                    if (signBmp != null) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Size", color = Color(0xFF94A3B8), fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(34.dp))
                            Slider(
                                value = signWidthFrac,
                                onValueChange = { signWidthFrac = it },
                                valueRange = 0.10f..0.65f,
                                colors = SliderDefaults.colors(thumbColor = Color(0xFF2DD4BF), activeTrackColor = Color(0xFF0F766E)),
                                modifier = Modifier.weight(1f).height(24.dp)
                            )
                            Text("Rot", color = Color(0xFF94A3B8), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Slider(
                                value = signRotDeg,
                                onValueChange = { signRotDeg = it },
                                valueRange = -45f..45f,
                                colors = SliderDefaults.colors(thumbColor = Color(0xFFF59E0B), activeTrackColor = Color(0xFFF59E0B)),
                                modifier = Modifier.weight(1f).height(24.dp)
                            )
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
                        enabled = !isBusy && signBmp != null,
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Save Signed PDF", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Surface(
                        onClick = { if (!isBusy && signBmp != null) shareOutput() },
                        shape = RoundedCornerShape(9.dp),
                        color = if (signBmp != null) Color(0xFF1A3A4A) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (signBmp != null) Color(0xFF2DD4BF) else Color(0xFF284656)),
                        modifier = Modifier.size(36.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Share, "Share", tint = if (signBmp != null) Color(0xFF2DD4BF) else Color(0xFF64748B), modifier = Modifier.size(18.dp)) } }
                }
            )
        }
    }

    // Smooth Signature Drawing Pad Dialog
    if (showDrawPad) {
        SignaturePadDialog(
            onDismiss = { showDrawPad = false },
            onDone = { bmp ->
                signBmp = bmp
                showDrawPad = false
                EprintHaptics.confirm(view)
            }
        )
    }

    if (showUnlockDialog && lockedTempFile != null) {
        PdfUnlockGlassDialog(
            fileName = fileName,
            passwordError = unlockError,
            isBusy = isBusy,
            onDismiss = { try { lockedTempFile?.delete() } catch (_: Exception) {}; showUnlockDialog = false; unlockError = null; lockedTempFile = null },
            onUnlock = { pw -> lockedTempFile?.let { ingest(it, fileName, pw) } }
        )
    }
}

@Composable
private fun SignaturePadDialog(onDismiss: () -> Unit, onDone: (Bitmap) -> Unit) {
    val strokes = remember { mutableStateListOf<DrawStroke>() }
    var activePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var inkColor by remember { mutableIntStateOf(AndroidColor.rgb(15, 23, 42)) } // deep black-ink
    var strokeW by remember { mutableFloatStateOf(7f) }
    var padSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize(900, 420)) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF13242E),
            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
            modifier = Modifier.fillMaxWidth().padding(14.dp)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Draw Signature", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            AndroidColor.rgb(15, 23, 42),
                            AndroidColor.rgb(29, 78, 216),
                            AndroidColor.rgb(15, 118, 110)
                        ).forEach { col ->
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(Color(col))
                                    .border(if (inkColor == col) 2.5.dp else 1.dp, if (inkColor == col) Color(0xFF2DD4BF) else Color.White.copy(alpha = 0.4f), CircleShape)
                                    .pointerInput(col) {
                                        awaitEachGesture { awaitFirstDown(); inkColor = col }
                                    }
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White)
                        .border(1.2.dp, Color(0xFFCBD5E1), RoundedCornerShape(12.dp))
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(inkColor, strokeW) {
                                detectDragGestures(
                                    onDragStart = { start ->
                                        padSize = size
                                        activePoints = listOf(start)
                                    },
                                    onDrag = { ch, _ ->
                                        activePoints = activePoints + ch.position
                                        ch.consume()
                                    },
                                    onDragEnd = {
                                        if (activePoints.isNotEmpty()) {
                                            strokes.add(DrawStroke(activePoints, inkColor, strokeW))
                                            activePoints = emptyList()
                                        }
                                    },
                                    onDragCancel = { activePoints = emptyList() }
                                )
                            }
                    ) {
                        padSize = androidx.compose.ui.unit.IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))
                        fun renderStroke(pts: List<Offset>, c: Int, w: Float) {
                            if (pts.size < 2) {
                                pts.firstOrNull()?.let { drawCircle(Color(c), radius = w * 0.5f, center = it) }
                                return
                            }
                            val p = Path().apply {
                                moveTo(pts[0].x, pts[0].y)
                                for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
                            }
                            drawPath(p, Color(c), style = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                        strokes.forEach { renderStroke(it.points, it.colorInt, it.widthPx) }
                        if (activePoints.isNotEmpty()) renderStroke(activePoints, inkColor, strokeW)
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Pen", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                    Slider(
                        value = strokeW,
                        onValueChange = { strokeW = it },
                        valueRange = 3f..16f,
                        colors = SliderDefaults.colors(thumbColor = Color(0xFF2DD4BF), activeTrackColor = Color(0xFF0F766E)),
                        modifier = Modifier.weight(1f).height(24.dp)
                    )
                    TextButton(onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex) }) { Text("Undo", color = Color(0xFF2DD4BF), fontSize = 11.sp) }
                    TextButton(onClick = { strokes.clear() }) { Text("Clear", color = Color(0xFFF87171), fontSize = 11.sp) }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Cancel", color = Color(0xFFCBD5E1)) }
                    Button(
                        enabled = strokes.isNotEmpty(),
                        onClick = {
                            val w = padSize.width.coerceAtLeast(300)
                            val h = padSize.height.coerceAtLeast(150)
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            val cv = AndroidCanvas(bmp)
                            strokes.forEach { st ->
                                val p = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                                    color = st.colorInt
                                    style = AndroidPaint.Style.STROKE
                                    strokeWidth = st.widthPx
                                    strokeCap = AndroidPaint.Cap.ROUND
                                    strokeJoin = AndroidPaint.Join.ROUND
                                }
                                if (st.points.size < 2) {
                                    st.points.firstOrNull()?.let { cv.drawPoint(it.x, it.y, p) }
                                } else {
                                    val path = AndroidPath().apply {
                                        moveTo(st.points[0].x, st.points[0].y)
                                        for (i in 1 until st.points.size) lineTo(st.points[i].x, st.points[i].y)
                                    }
                                    cv.drawPath(path, p)
                                }
                            }
                            onDone(bmp)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f)
                    ) { Text("Use Sign", fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}
