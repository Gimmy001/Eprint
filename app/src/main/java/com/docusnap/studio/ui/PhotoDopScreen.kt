package com.docusnap.studio.ui

import android.app.DatePickerDialog
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicture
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import com.docusnap.studio.core.CompressFormatOpt
import com.docusnap.studio.core.CompressedImageResult
import com.docusnap.studio.core.KbResizerEngine
import com.docusnap.studio.core.loadBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

private enum class DopStripTheme(val label: String, val bg: Int, val fg: Int, val sep: Int) {
    WHITE("White", AndroidColor.WHITE, AndroidColor.BLACK, AndroidColor.parseColor("#111827")),
    SOFT("Light", AndroidColor.parseColor("#F1F5F9"), AndroidColor.parseColor("#0F172A"), AndroidColor.parseColor("#334155")),
    DARK("Dark", AndroidColor.parseColor("#0F172A"), AndroidColor.WHITE, AndroidColor.parseColor("#0F172A"))
}

private val dopKbPresets = listOf(20, 30, 50, 100)

private fun formatDopDate(day: Int, monthZeroBased: Int, year: Int, useSlash: Boolean): String {
    val sep = if (useSlash) "/" else "-"
    return String.format(Locale.US, "%02d%s%02d%s%04d", day, sep, monthZeroBased + 1, sep, year)
}

/**
 * Draw crisp text auto-scaled downward if needed so long names never overflow or clip.
 */
private fun drawAutoFitCenteredText(
    canvas: AndroidCanvas,
    text: String,
    centerX: Float,
    centerY: Float,
    maxWidth: Float,
    baseSize: Float,
    paint: Paint
) {
    var sz = baseSize
    paint.textSize = sz
    val measured = paint.measureText(text)
    if (measured > maxWidth && measured > 0f) {
        sz = (baseSize * (maxWidth / measured)).coerceAtLeast(10f)
        paint.textSize = sz
    }
    val fm = paint.fontMetrics
    val baselineY = centerY - (fm.ascent + fm.descent) * 0.5f
    canvas.drawText(text, centerX, baselineY, paint)
}

private fun composePhotoDopBitmap(
    src: Bitmap,
    nameText: String,
    dateText: String,
    useUppercase: Boolean,
    showDopPrefix: Boolean,
    stripBelow: Boolean,
    theme: DopStripTheme,
    fontScaleIdx: Int, // 0 = S, 1 = M, 2 = L
    borderOn: Boolean
): Bitmap {
    // True 3.5 : 4.5 Sarkari Passport aspect ratio at crisp high base resolution
    val outW = 1050
    val outH = 1350
    val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bmp)
    canvas.drawColor(theme.bg)

    val cleanName = (if (useUppercase) nameText.uppercase(Locale.US) else nameText).trim()
    val cleanDate = dateText.trim()
    val displayDate = if (cleanDate.isEmpty()) "" else if (showDopPrefix) "DOP: $cleanDate" else cleanDate
    val hasTwoLines = cleanName.isNotEmpty() && displayDate.isNotEmpty()
    val hasAnyLine = cleanName.isNotEmpty() || displayDate.isNotEmpty()

    val stripFrac = when {
        !hasAnyLine -> 0f
        hasTwoLines -> when (fontScaleIdx) { 0 -> 0.145f; 2 -> 0.195f; else -> 0.168f }
        else -> when (fontScaleIdx) { 0 -> 0.095f; 2 -> 0.125f; else -> 0.110f }
    }
    val stripH = outH * stripFrac
    val photoDst = if (stripBelow) {
        RectF(0f, 0f, outW.toFloat(), outH - stripH)
    } else {
        RectF(0f, 0f, outW.toFloat(), outH.toFloat())
    }

    // Smart top-biased cover crop so head/hair stay nicely framed
    val srcRatio = src.width.toFloat() / src.height.toFloat().coerceAtLeast(1f)
    val dstRatio = photoDst.width() / photoDst.height().coerceAtLeast(1f)
    val srcRect = if (srcRatio > dstRatio) {
        val cropW = (src.height * dstRatio).roundToInt().coerceIn(1, src.width)
        val left = (src.width - cropW) / 2
        Rect(left, 0, left + cropW, src.height)
    } else {
        val cropH = (src.width / dstRatio).roundToInt().coerceIn(1, src.height)
        val top = ((src.height - cropH) * 0.25f).roundToInt().coerceIn(0, src.height - cropH)
        Rect(0, top, src.width, top + cropH)
    }

    val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    canvas.save()
    canvas.clipRect(photoDst)
    canvas.drawBitmap(src, srcRect, photoDst, imgPaint)
    canvas.restore()

    // Draw Name & DOP strip
    if (hasAnyLine) {
        val stripTop = outH - stripH
        canvas.drawRect(0f, stripTop, outW.toFloat(), outH.toFloat(), Paint().apply {
            color = theme.bg
            style = Paint.Style.FILL
        })
        if (borderOn) {
            canvas.drawLine(0f, stripTop, outW.toFloat(), stripTop, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.sep
                strokeWidth = 4f
            })
        }

        val nameBaseSize = when (fontScaleIdx) { 0 -> 58f; 2 -> 80f; else -> 68f }
        val dateBaseSize = when (fontScaleIdx) { 0 -> 48f; 2 -> 64f; else -> 55f }
        val maxTextW = outW * 0.90f

        val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.fg
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.fg
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val centerX = outW / 2f
        if (hasTwoLines) {
            val topCenterY = stripTop + stripH * 0.30f
            val botCenterY = stripTop + stripH * 0.72f
            drawAutoFitCenteredText(canvas, cleanName, centerX, topCenterY, maxTextW, nameBaseSize, namePaint)
            drawAutoFitCenteredText(canvas, displayDate, centerX, botCenterY, maxTextW, dateBaseSize, datePaint)
        } else if (cleanName.isNotEmpty()) {
            drawAutoFitCenteredText(canvas, cleanName, centerX, stripTop + stripH * 0.50f, maxTextW, nameBaseSize, namePaint)
        } else {
            drawAutoFitCenteredText(canvas, displayDate, centerX, stripTop + stripH * 0.50f, maxTextW, dateBaseSize, datePaint)
        }
    }

    if (borderOn) {
        val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = theme.sep
            strokeWidth = 8f
        }
        canvas.drawRect(4f, 4f, outW - 4f, outH - 4f, bp)
    }

    return bmp
}

@Composable
fun PhotoDopScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val cal = remember { Calendar.getInstance() }
    var pickedDay by remember { mutableIntStateOf(cal.get(Calendar.DAY_OF_MONTH)) }
    var pickedMonth by remember { mutableIntStateOf(cal.get(Calendar.MONTH)) }
    var pickedYear by remember { mutableIntStateOf(cal.get(Calendar.YEAR)) }

    var photoBmp by remember { mutableStateOf<Bitmap?>(null) }
    var nameText by remember { mutableStateOf("YOUR NAME") }
    var useSlashDate by remember { mutableStateOf(false) }
    var showDate by remember { mutableStateOf(true) }
    var showDopPrefix by remember { mutableStateOf(true) }
    var useUppercase by remember { mutableStateOf(true) }
    var stripBelow by remember { mutableStateOf(true) }
    var stripTheme by remember { mutableStateOf(DopStripTheme.WHITE) }
    var fontScaleIdx by remember { mutableIntStateOf(1) }
    var borderOn by remember { mutableStateOf(true) }
    var targetKb by remember { mutableIntStateOf(50) }
    var showKbDialog by remember { mutableStateOf(false) }

    var composedRaw by remember { mutableStateOf<Bitmap?>(null) }
    var compressed by remember { mutableStateOf<CompressedImageResult?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    var sourcePhotoName by remember { mutableStateOf("") }

    val dateFormatted = remember(pickedDay, pickedMonth, pickedYear, useSlashDate, showDate) {
        if (showDate) formatDopDate(pickedDay, pickedMonth, pickedYear, useSlashDate) else ""
    }

    fun loadPickedUri(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            try {
                val name = PdfToolHelper.queryName(ctx, uri, "Photo.jpg")
                val bmp = loadBitmap(ctx, uri, 2200)
                withContext(Dispatchers.Main) {
                    photoBmp = bmp
                    sourcePhotoName = name
                    zoom = 1f; pan = Offset.Zero
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    EprintNotifier.notifyError(EprintLang.t("Cannot open photo", "फ़ोटो खुल नहीं सकी"))
                }
            }
        }
    }

    val galleryPicker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) loadPickedUri(uri)
    }

    val cameraLauncher = rememberLauncherForActivityResult(TakePicture()) { ok ->
        val uri = cameraUri
        if (ok && uri != null) loadPickedUri(uri)
    }

    fun launchCamera() {
        try {
            val file = File(ctx.cacheDir, "dop_cam_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            cameraUri = uri
            cameraLauncher.launch(uri)
        } catch (_: Exception) {
            EprintNotifier.notifyError(EprintLang.t("Camera unavailable", "कैमरा उपलब्ध नहीं"))
        }
    }

    fun openDatePicker() {
        DatePickerDialog(
            ctx,
            { _, year, month, dayOfMonth ->
                pickedYear = year
                pickedMonth = month
                pickedDay = dayOfMonth
            },
            pickedYear,
            pickedMonth,
            pickedDay
        ).show()
    }

    // Re-compose & HD-compress whenever any input changes
    LaunchedEffect(
        photoBmp, nameText, dateFormatted, useUppercase, showDopPrefix,
        stripBelow, stripTheme, fontScaleIdx, borderOn, targetKb
    ) {
        val src = photoBmp ?: return@LaunchedEffect
        delay(60L)
        isBusy = true
        val pair = withContext(Dispatchers.Default) {
            val raw = composePhotoDopBitmap(
                src = src,
                nameText = nameText,
                dateText = dateFormatted,
                useUppercase = useUppercase,
                showDopPrefix = showDopPrefix,
                stripBelow = stripBelow,
                theme = stripTheme,
                fontScaleIdx = fontScaleIdx,
                borderOn = borderOn
            )
            val comp = KbResizerEngine.compressToTargetKb(
                src = raw,
                targetKb = targetKb,
                prioritizeSharpQuality = true,
                format = CompressFormatOpt.JPG,
                dpi = 300
            )
            raw to comp
        }
        composedRaw = pair.first
        compressed = pair.second
        isBusy = false
    }

    fun saveOutput() {
        val res = compressed ?: return
        isBusy = true
        val outName = PdfToolHelper.buildCleanOutputName(sourcePhotoName, "DOP", res.format.ext, fallbackBase = "Photo")
        scope.launch(Dispatchers.IO) {
            try {
                val uri = KbResizerEngine.saveCompressedImage(ctx, res, outputName = outName)
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyImageSaved(savedUri = uri, mime = res.format.mime)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Save failed", "सेव नहीं हुआ"))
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
                Text(EprintLang.t("Photo + Name & DOP", "फ़ोटो + नाम व तारीख़"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                val res = compressed
                if (res != null) {
                    Text(
                        "${res.width}×${res.height} px • Q${res.qualityUsed}% • 300 DPI",
                        color = Color(0xFF2DD4BF),
                        fontSize = 10.sp
                    )
                }
            }
            if (photoBmp != null) {
                Button(
                    onClick = { saveOutput() },
                    enabled = !isBusy && compressed != null,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 7.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save HD", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }

        // Preview Canvas (always-on 2-finger pinch-zoom + pan)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val previewBmp = compressed?.previewBitmap ?: composedRaw
            if (photoBmp == null || previewBmp == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(26.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .background(Brush.linearGradient(listOf(Color(0xFFEC4899), Color(0xFF0F766E))), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.PersonPin, null, tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    Text(EprintLang.t("Name & Date of Photo (DOP)", "फ़ोटो पर नाम व तारीख़ (DOP)"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        EprintLang.t(
                            "Add a crisp SSC / Railway / Agniveer style white Name & Date strip below your passport photo with exact KB output.",
                            "अपनी पासपोर्ट फ़ोटो के नीचे SSC / Railway / Agniveer जैसी साफ़ नाम और तारीख़ (DOP) पट्टी जोड़ें।"
                        ),
                        color = Color(0xFF94A3B8),
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = { galleryPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 13.dp)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(EprintLang.t("Add Gallery", "गैलरी से चुनें"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                        OutlinedButton(
                            onClick = { launchCamera() },
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF2DD4BF)),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 13.dp)
                        ) {
                            Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(EprintLang.t("Camera", "कैमरा"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
                }
            } else {
                val img = remember(previewBmp) { previewBmp.asImageBitmap() }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .pointerInput(previewBmp) {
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
                                        if (newZ <= 1.01f) {
                                            zoom = 1f; pan = Offset.Zero
                                        } else {
                                            val maxX = vw * (newZ - 1f) * 0.65f + 60f
                                            val maxY = vh * (newZ - 1f) * 0.65f + 60f
                                            pan = Offset(
                                                (pan.x + p.x + adj.x).coerceIn(-maxX, maxX),
                                                (pan.y + p.y + adj.y).coerceIn(-maxY, maxY)
                                            )
                                        }
                                        ev.changes.forEach { it.consume() }
                                    } else if (pressed.size == 1 && !didPinch && zoom > 1.02f) {
                                        val ch = pressed.first()
                                        val d = ch.position - ch.previousPosition
                                        val maxX = vw * (zoom - 1f) * 0.65f + 60f
                                        val maxY = vh * (zoom - 1f) * 0.65f + 60f
                                        pan = Offset(
                                            (pan.x + d.x).coerceIn(-maxX, maxX),
                                            (pan.y + d.y).coerceIn(-maxY, maxY)
                                        )
                                        ch.consume()
                                    }
                                } while (ev.changes.any { it.pressed })
                            }
                        }
                ) {
                    val fit = min(size.width / previewBmp.width.toFloat(), size.height / previewBmp.height.toFloat()) * 0.88f * zoom
                    val dw = previewBmp.width * fit
                    val dh = previewBmp.height * fit
                    withTransform({
                        translate(size.width / 2f + pan.x, size.height / 2f + pan.y)
                    }) {
                        drawImage(
                            image = img,
                            dstOffset = androidx.compose.ui.unit.IntOffset((-dw / 2f).roundToInt(), (-dh / 2f).roundToInt()),
                            dstSize = androidx.compose.ui.unit.IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1))
                        )
                    }
                }

                if (zoom > 1.05f) {
                    Surface(
                        onClick = { zoom = 1f; pan = Offset.Zero },
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xCC0A141A),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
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

                compressed?.let { res ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xD80A141A),
                        border = BorderStroke(1.dp, Color(0xFF10B981)),
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)
                    ) {
                        Text(
                            "Output: ${KbResizerEngine.formatSize(res.sizeBytes)}  •  Target ≤ ${targetKb}KB",
                            color = Color(0xFF6EE7B7),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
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
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF2DD4BF))
                        Text("Updating preview...", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Bottom Controls
        if (photoBmp != null) {
            Surface(
                color = Color(0xFF0F202A),
                border = BorderStroke(1.dp, Color(0xFF1E3947))
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    // Row 1: Candidate Name input + Change Photo icon
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = nameText,
                            onValueChange = { if (it.length <= 36) nameText = it },
                            placeholder = { Text("Enter Candidate Name", color = Color(0xFF64748B), fontSize = 12.sp) },
                            singleLine = true,
                            textStyle = LocalTextStyle.current.copy(color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color(0xFF2DD4BF),
                                unfocusedBorderColor = Color(0xFF284656),
                                focusedContainerColor = Color(0xFF0A141A),
                                unfocusedContainerColor = Color(0xFF0A141A),
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).height(50.dp)
                        )
                        Surface(
                            onClick = { galleryPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656)),
                            modifier = Modifier.height(50.dp)
                        ) {
                            Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.PhotoLibrary, "Change photo", tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    // Row 2: Pick Date + DOP prefix + Date separator + Uppercase
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            onClick = { showDate = !showDate },
                            shape = RoundedCornerShape(8.dp),
                            color = if (showDate) Color(0xFF0F766E) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (showDate) Color(0xFF2DD4BF) else Color(0xFF284656))
                        ) {
                            Text(if (showDate) "Date On" else "No Date", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp))
                        }
                        if (showDate) {
                            Surface(
                                onClick = { openDatePicker() },
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFF0F766E),
                                border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                                modifier = Modifier.weight(1.25f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(Icons.Default.CalendarToday, null, tint = Color.White, modifier = Modifier.size(12.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(dateFormatted, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                                }
                            }
                            Surface(
                                onClick = { showDopPrefix = !showDopPrefix },
                                shape = RoundedCornerShape(8.dp),
                                color = if (showDopPrefix) Color(0xFF0284C7) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (showDopPrefix) Color(0xFF7DD3FC) else Color(0xFF284656))
                            ) {
                                Text("DOP:", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp))
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        Surface(
                            onClick = { useSlashDate = !useSlashDate },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF152A35),
                            border = BorderStroke(1.dp, Color(0xFF284656))
                        ) {
                            Text(if (useSlashDate) "dd/mm" else "dd-mm", color = Color(0xFFCBD5E1), fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp))
                        }
                        Surface(
                            onClick = { useUppercase = !useUppercase },
                            shape = RoundedCornerShape(8.dp),
                            color = if (useUppercase) Color(0xFFF59E0B) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (useUppercase) Color(0xFFFDE68A) else Color(0xFF284656))
                        ) {
                            Text("AA", color = if (useUppercase) Color(0xFF1C1917) else Color.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp))
                        }
                    }

                    // Row 3: Strip Theme + Position (Below/Overlay) + Size (S/M/L) + Border
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DopStripTheme.entries.forEach { t ->
                            val sel = stripTheme == t
                            Surface(
                                onClick = { stripTheme = t },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656))
                            ) {
                                Text(t.label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp))
                            }
                        }
                        Surface(
                            onClick = { stripBelow = !stripBelow },
                            shape = RoundedCornerShape(8.dp),
                            color = if (stripBelow) Color(0xFF0284C7) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (stripBelow) Color(0xFF7DD3FC) else Color(0xFF284656))
                        ) {
                            Text(if (stripBelow) "Below" else "Overlay", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp))
                        }
                        listOf("S" to 0, "M" to 1, "L" to 2).forEach { (lbl, idx) ->
                            val sel = fontScaleIdx == idx
                            Surface(
                                onClick = { fontScaleIdx = idx },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Color(0xFFF59E0B) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (sel) Color(0xFFFDE68A) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                    Text(lbl, color = if (sel) Color(0xFF1C1917) else Color.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                                }
                            }
                        }
                        Surface(
                            onClick = { borderOn = !borderOn },
                            shape = RoundedCornerShape(8.dp),
                            color = if (borderOn) Color(0xFF0F766E) else Color(0xFF152A35),
                            border = BorderStroke(1.dp, if (borderOn) Color(0xFF2DD4BF) else Color(0xFF284656))
                        ) {
                            Text("Box", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp))
                        }
                    }

                    // Row 4: Target KB presets + Custom
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        dopKbPresets.forEach { kb ->
                            val sel = targetKb == kb
                            Surface(
                                onClick = { targetKb = kb },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                                border = BorderStroke(if (sel) 1.5.dp else 1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                    Text("${kb}KB", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                                }
                            }
                        }
                        val isCustom = targetKb !in dopKbPresets
                        Surface(
                            onClick = { showKbDialog = true },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isCustom) Color(0xFF2DD4BF) else Color(0xFF152A35),
                            border = BorderStroke(if (isCustom) 1.5.dp else 1.dp, if (isCustom) Color(0xFF99F6E4) else Color(0xFF284656)),
                            modifier = Modifier.weight(1.1f)
                        ) {
                            Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    if (isCustom) "${targetKb}KB ✎" else "Custom",
                                    color = if (isCustom) Color(0xFF042F2E) else Color(0xFFCBD5E1),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showKbDialog) {
        var kbTxt by remember { mutableStateOf(targetKb.toString()) }
        Dialog(onDismissRequest = { showKbDialog = false }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF13242E),
                border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Target File Size (KB)", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    OutlinedTextField(
                        value = kbTxt,
                        onValueChange = { kbTxt = it.filter { ch -> ch.isDigit() }.take(4) },
                        label = { Text("Enter KB (5 – 2000)", color = Color(0xFF2DD4BF)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF2DD4BF),
                            unfocusedBorderColor = Color(0xFF64748B),
                            focusedContainerColor = Color(0xFF0A141A),
                            unfocusedContainerColor = Color(0xFF0A141A)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showKbDialog = false }, modifier = Modifier.weight(1f)) {
                            Text("Cancel", color = Color(0xFFCBD5E1))
                        }
                        Button(
                            onClick = {
                                targetKb = kbTxt.toIntOrNull()?.coerceIn(5, 2000) ?: 50
                                showKbDialog = false
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Set", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
