package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.RectF as AndroidRectF
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicture
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import com.docusnap.studio.core.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class PassportStep {
    EDIT,   // Step 1: 1-tap AI BG + Smooth 0..5 + BG/Border colors + Enhance
    CROP,   // Step 2: Free / Auto 1.3x1.5 / 3x4 / W-H crop with pinch-zoom
    SHEET   // Step 3: 300/600/900/1200 DPI A4(6/row), 4x6(5/row), Single & Save/Print
}

private enum class EditPanelTab { BG, BORDER, ENHANCE }

private enum class CropRatioMode(val label: String) {
    FREE("Free"),
    AUTO_PASSPORT("Auto 1.3×1.5"),
    RATIO_3X4("3×4"),
    CUSTOM("W / H")
}

private enum class CropHandle {
    NONE, TL, TR, BL, BR, TOP, BOTTOM, LEFT, RIGHT, MOVE_BOX
}

private data class ColorSwatchOption(val label: String, val androidColor: Int?)

private data class PassportEditSnapshot(
    val bgRemoved: Boolean,
    val smoothLevel: Int,
    val bgColor: Int?,
    val strokeColor: Int?,
    val strokeWidth: Float,
    val enhance: PhotoEnhanceParams
)

private val passportBgPresets = listOf(
    ColorSwatchOption("White", AndroidColor.WHITE),
    ColorSwatchOption("Sky", AndroidColor.rgb(14, 165, 233)),
    ColorSwatchOption("Blue", AndroidColor.rgb(29, 78, 216)),
    ColorSwatchOption("Red", AndroidColor.rgb(220, 38, 38)),
    ColorSwatchOption("Teal", AndroidColor.rgb(15, 118, 110)),
    ColorSwatchOption("Black", AndroidColor.rgb(15, 23, 42)),
    ColorSwatchOption("PNG", null)
)

private val strokePresets = listOf(
    ColorSwatchOption("None", null),
    ColorSwatchOption("Black", AndroidColor.BLACK),
    ColorSwatchOption("White", AndroidColor.WHITE),
    ColorSwatchOption("Blue", AndroidColor.rgb(29, 78, 216)),
    ColorSwatchOption("Red", AndroidColor.rgb(220, 38, 38)),
    ColorSwatchOption("Grey", AndroidColor.rgb(100, 116, 139))
)

@Composable
fun PassportPhotoScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf(PassportStep.EDIT) }
    var editTab by remember { mutableStateOf(EditPanelTab.BG) }
    var isProcessing by remember { mutableStateOf(false) }
    var processingLabel by remember { mutableStateOf("") }

    // Photo layers
    var originalPhoto by remember { mutableStateOf<Bitmap?>(null) }
    var aiBaseCutout by remember { mutableStateOf<Bitmap?>(null) }
    var smoothedFg by remember { mutableStateOf<Bitmap?>(null) }
    var enhancedFg by remember { mutableStateOf<Bitmap?>(null) }
    var croppedPhoto by remember { mutableStateOf<Bitmap?>(null) }

    var bgRemoved by remember { mutableStateOf(false) }
    var smoothLevel by remember { mutableIntStateOf(1) }
    var enhanceParams by remember { mutableStateOf(PhotoEnhanceParams()) }

    // Background & Border stroke colors
    var selectedBgColor by remember { mutableStateOf<Int?>(AndroidColor.WHITE) }
    var selectedStrokeColor by remember { mutableStateOf<Int?>(null) }
    var strokeWidthVal by remember { mutableFloatStateOf(2.5f) }

    // Step 1 Undo / Redo history
    val undoStack = remember { mutableStateListOf<PassportEditSnapshot>() }
    val redoStack = remember { mutableStateListOf<PassportEditSnapshot>() }

    // Custom Color Picker Dialog state
    var showColorPicker by remember { mutableStateOf(false) }
    var colorPickerForStroke by remember { mutableStateOf(false) }

    // Crop & Size state (default Indian Passport: 1.3 × 1.5 in)
    var photoWidthIn by remember { mutableFloatStateOf(1.3f) }
    var photoHeightIn by remember { mutableFloatStateOf(1.5f) }
    var sizeUnit by remember { mutableStateOf(SizeUnit.IN) }
    var cropMode by remember { mutableStateOf(CropRatioMode.AUTO_PASSPORT) }
    var showSizeDialog by remember { mutableStateOf(false) }

    // Crop box (in normalized 0..1 view coordinates) & underlying image pinch-zoom/pan
    var imgScale by remember { mutableFloatStateOf(1f) }
    var imgPan by remember { mutableStateOf(Offset.Zero) }
    var cropBox by remember { mutableStateOf(Rect(0.18f, 0.14f, 0.82f, 0.86f)) }
    var lastCanvasSize by remember { mutableStateOf(Size.Zero) }

    // Step 3 Print Sheet state
    var sheetType by remember { mutableStateOf(PassportSheetType.A4_6X7) }
    var sheetCount by remember { mutableIntStateOf(6) }
    var selectedDpi by remember { mutableIntStateOf(300) }
    var cutLines by remember { mutableStateOf(true) }
    var showSheetBorderPanel by remember { mutableStateOf(false) }
    var sheetScale by remember { mutableFloatStateOf(1f) }
    var sheetPan by remember { mutableStateOf(Offset.Zero) }

    // Camera capture URI
    var cameraUri by remember { mutableStateOf<Uri?>(null) }

    fun captureSnapshot(): PassportEditSnapshot = PassportEditSnapshot(
        bgRemoved = bgRemoved,
        smoothLevel = smoothLevel,
        bgColor = selectedBgColor,
        strokeColor = selectedStrokeColor,
        strokeWidth = strokeWidthVal,
        enhance = enhanceParams
    )

    fun recordUndo() {
        val snap = captureSnapshot()
        if (undoStack.lastOrNull() != snap) {
            if (undoStack.size >= 25) undoStack.removeAt(0)
            undoStack.add(snap)
            redoStack.clear()
        }
    }

    fun applySnapshot(snap: PassportEditSnapshot) {
        val prevSmooth = smoothLevel
        val prevBgRemoved = bgRemoved
        bgRemoved = snap.bgRemoved
        smoothLevel = snap.smoothLevel
        selectedBgColor = snap.bgColor
        selectedStrokeColor = snap.strokeColor
        strokeWidthVal = snap.strokeWidth
        enhanceParams = snap.enhance

        val orig = originalPhoto ?: return
        if (!snap.bgRemoved) {
            smoothedFg = orig
        } else {
            val base = aiBaseCutout
            if (base != null && (prevSmooth != snap.smoothLevel || !prevBgRemoved)) {
                isProcessing = true
                processingLabel = "Updating cutout..."
                scope.launch(Dispatchers.Default) {
                    val sm = BgRemoverEngine.smoothEdgeNonDestructive(base, snap.smoothLevel)
                    withContext(Dispatchers.Main) {
                        smoothedFg = sm
                        isProcessing = false
                    }
                }
            }
        }
    }

    fun undoEdit() {
        if (undoStack.isEmpty() || isProcessing) return
        redoStack.add(captureSnapshot())
        val prev = undoStack.removeAt(undoStack.lastIndex)
        applySnapshot(prev)
    }

    fun redoEdit() {
        if (redoStack.isEmpty() || isProcessing) return
        undoStack.add(captureSnapshot())
        val next = redoStack.removeAt(redoStack.lastIndex)
        applySnapshot(next)
    }

    // Live enhance update (debounced smoothly so sliders never lag!)
    LaunchedEffect(smoothedFg, originalPhoto, enhanceParams) {
        val base = smoothedFg ?: originalPhoto ?: return@LaunchedEffect
        if (enhanceParams.isDefault()) {
            enhancedFg = base
        } else {
            delay(45L)
            val result = withContext(Dispatchers.Default) {
                PassportPhotoEngine.applyEnhance(base, enhanceParams)
            }
            enhancedFg = result
        }
    }

    fun resetForNewPhoto(bmp: Bitmap) {
        val prepared = BgRemoverEngine.prepareOriginal(bmp, 1600)
        originalPhoto = prepared
        aiBaseCutout = null
        smoothedFg = prepared
        enhancedFg = prepared
        croppedPhoto = null
        bgRemoved = false
        smoothLevel = 1
        enhanceParams = PhotoEnhanceParams()
        undoStack.clear()
        redoStack.clear()
        step = PassportStep.EDIT
        editTab = EditPanelTab.BG
        imgScale = 1f
        imgPan = Offset.Zero
        sheetScale = 1f
        sheetPan = Offset.Zero
        cropMode = CropRatioMode.AUTO_PASSPORT
    }

    fun loadPickedUri(uri: Uri) {
        isProcessing = true
        processingLabel = "Loading photo..."
        scope.launch(Dispatchers.IO) {
            try {
                val bmp = loadBitmap(ctx, uri, 1600)
                withContext(Dispatchers.Main) {
                    resetForNewPhoto(bmp)
                    isProcessing = false
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                    isProcessing = false
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    EprintNotifier.notifyError(EprintLang.t("Cannot open image", "फ़ोटो खुल नहीं सकी"))
                    isProcessing = false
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
            val file = File(ctx.cacheDir, "passport_cam_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            cameraUri = uri
            cameraLauncher.launch(uri)
        } catch (_: Exception) {
            EprintNotifier.notifyError("Camera unavailable")
        }
    }

    // Reuse proven Pro BG Eraser AI engine directly!
    fun runAiBgRemove() {
        val orig = originalPhoto ?: return
        if (isProcessing) return
        val cached = aiBaseCutout
        if (cached != null) {
            recordUndo()
            isProcessing = true
            processingLabel = "Applying cutout..."
            scope.launch(Dispatchers.Default) {
                val sm = BgRemoverEngine.smoothEdgeNonDestructive(cached, smoothLevel)
                withContext(Dispatchers.Main) {
                    smoothedFg = sm
                    bgRemoved = true
                    isProcessing = false
                }
            }
            return
        }
        isProcessing = true
        processingLabel = "Removing background with AI..."
        val options = SubjectSegmenterOptions.Builder()
            .enableForegroundConfidenceMask()
            .build()
        val segmenter = SubjectSegmentation.getClient(options)
        segmenter.process(InputImage.fromBitmap(orig, 0))
            .addOnSuccessListener { result ->
                scope.launch(Dispatchers.Default) {
                    val buf = result.foregroundConfidenceMask
                    if (buf != null) {
                        val mask = BgRemoverEngine.extractConfidenceArray(buf, orig.width, orig.height)
                        val cleanLayer = BgRemoverEngine.buildCleanSubjectLayer(orig, mask)
                        val sm = BgRemoverEngine.smoothEdgeNonDestructive(cleanLayer, smoothLevel)
                        withContext(Dispatchers.Main) {
                            recordUndo()
                            aiBaseCutout = cleanLayer
                            smoothedFg = sm
                            bgRemoved = true
                            isProcessing = false
                            EprintNotifier.notifyInfo("Background removed")
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            EprintNotifier.notifyError("No person found")
                            isProcessing = false
                        }
                    }
                    segmenter.close()
                }
            }
            .addOnFailureListener {
                EprintNotifier.notifyError("AI model offline")
                isProcessing = false
                segmenter.close()
            }
    }

    fun applySmooth(level: Int) {
        if (level == smoothLevel) return
        recordUndo()
        smoothLevel = level
        val base = aiBaseCutout ?: return
        isProcessing = true
        processingLabel = "Smooth level $level..."
        scope.launch(Dispatchers.Default) {
            val sm = BgRemoverEngine.smoothEdgeNonDestructive(base, level)
            withContext(Dispatchers.Main) {
                smoothedFg = sm
                isProcessing = false
            }
        }
    }

    fun runAutoEnhance() {
        val base = smoothedFg ?: originalPhoto ?: return
        recordUndo()
        isProcessing = true
        processingLabel = "Auto enhancing..."
        scope.launch(Dispatchers.Default) {
            val auto = PassportPhotoEngine.computeAutoEnhance(base)
            withContext(Dispatchers.Main) {
                enhanceParams = auto
                isProcessing = false
            }
        }
    }

    fun fitCropBoxToRatio(targetRatio: Float, canvasSize: Size) {
        if (canvasSize.width <= 0f || canvasSize.height <= 0f) return
        val maxW = canvasSize.width * 0.78f
        val maxH = canvasSize.height * 0.78f
        val boxW: Float
        val boxH: Float
        if (maxW / maxH > targetRatio) {
            boxH = maxH
            boxW = boxH * targetRatio
        } else {
            boxW = maxW
            boxH = boxW / targetRatio
        }
        val left = (canvasSize.width - boxW) * 0.5f / canvasSize.width
        val top = (canvasSize.height - boxH) * 0.5f / canvasSize.height
        val right = (canvasSize.width + boxW) * 0.5f / canvasSize.width
        val bottom = (canvasSize.height + boxH) * 0.5f / canvasSize.height
        cropBox = Rect(left, top, right, bottom)
    }

    fun clampPhotoToCoverBox(targetBox: Rect = cropBox) {
        val fg = enhancedFg ?: originalPhoto ?: return
        val cw = lastCanvasSize.width
        val ch = lastCanvasSize.height
        if (cw <= 0f || ch <= 0f) return
        val fit = min(cw / fg.width.toFloat(), ch / fg.height.toFloat())
        val fitW = fg.width * fit
        val fitH = fg.height * fit
        if (fitW <= 0f || fitH <= 0f) return
        val boxL = targetBox.left * cw
        val boxT = targetBox.top * ch
        val boxR = targetBox.right * cw
        val boxB = targetBox.bottom * ch
        val boxW = (boxR - boxL).coerceAtLeast(1f)
        val boxH = (boxB - boxT).coerceAtLeast(1f)
        val minCoverScale = max(boxW / fitW, boxH / fitH)
        val newScale = max(imgScale, minCoverScale).coerceIn(minCoverScale, max(minCoverScale, 6.5f))
        val dw = fitW * newScale
        val dh = fitH * newScale
        val baseL = (cw - dw) * 0.5f
        val baseT = (ch - dh) * 0.5f
        val minPanX = boxR - dw - baseL
        val maxPanX = boxL - baseL
        val minPanY = boxB - dh - baseT
        val maxPanY = boxT - baseT
        imgScale = newScale
        imgPan = Offset(
            imgPan.x.coerceIn(min(minPanX, maxPanX), max(minPanX, maxPanX)),
            imgPan.y.coerceIn(min(minPanY, maxPanY), max(minPanY, maxPanY))
        )
    }

    fun applyCropAndGoToSheet() {
        val fg = enhancedFg ?: originalPhoto ?: return
        if (lastCanvasSize.width <= 0f || lastCanvasSize.height <= 0f) return
        isProcessing = true
        processingLabel = "Preparing HD photo..."
        val cw = lastCanvasSize.width
        val ch = lastCanvasSize.height
        val boxPx = Rect(cropBox.left * cw, cropBox.top * ch, cropBox.right * cw, cropBox.bottom * ch)
        val curScale = imgScale
        val curPan = imgPan
        val bgCol = selectedBgColor

        scope.launch(Dispatchers.Default) {
            val flat = PassportPhotoEngine.compositeOverBackground(fg, bgCol)
            val fitScale = min(cw / flat.width.toFloat(), ch / flat.height.toFloat())
            val effScale = (fitScale * curScale).coerceAtLeast(0.05f)
            val imgLeft = (cw - flat.width * effScale) * 0.5f + curPan.x
            val imgTop = (ch - flat.height * effScale) * 0.5f + curPan.y

            val srcLeft = ((boxPx.left - imgLeft) / effScale)
            val srcTop = ((boxPx.top - imgTop) / effScale)
            val srcRight = ((boxPx.right - imgLeft) / effScale)
            val srcBottom = ((boxPx.bottom - imgTop) / effScale)

            val outW = max(300, (srcRight - srcLeft).roundToInt().coerceAtMost(2000))
            val outH = max(300, (srcBottom - srcTop).roundToInt().coerceAtMost(2200))
            val cropped = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val cv = AndroidCanvas(cropped)
            cv.drawColor(bgCol ?: AndroidColor.WHITE)
            val dstLeft = (-srcLeft) * (outW / (srcRight - srcLeft).coerceAtLeast(1f))
            val dstTop = (-srcTop) * (outH / (srcBottom - srcTop).coerceAtLeast(1f))
            val dstRight = dstLeft + flat.width * (outW / (srcRight - srcLeft).coerceAtLeast(1f))
            val dstBottom = dstTop + flat.height * (outH / (srcBottom - srcTop).coerceAtLeast(1f))
            cv.drawBitmap(
                flat,
                null,
                AndroidRectF(dstLeft, dstTop, dstRight, dstBottom),
                AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.FILTER_BITMAP_FLAG)
            )
            flat.recycle()

            withContext(Dispatchers.Main) {
                croppedPhoto = cropped
                sheetScale = 1f
                sheetPan = Offset.Zero
                step = PassportStep.SHEET
                isProcessing = false
            }
        }
    }

    fun exportJpg() {
        val c = croppedPhoto ?: return
        isProcessing = true
        processingLabel = "Exporting ${selectedDpi} DPI JPG..."
        scope.launch(Dispatchers.IO) {
            try {
                val res = PassportPhotoEngine.savePassportJpg(
                    ctx, c, photoWidthIn, photoHeightIn, sheetType, sheetCount,
                    selectedDpi, selectedBgColor, selectedStrokeColor, strokeWidthVal, cutLines
                )
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    EprintNotifier.notifyImageSaved(savedUri = res.savedUri, mime = "image/jpeg")
                    if (res.actualDpi < selectedDpi) {
                        EprintNotifier.notifyInfo("Saved at ${res.actualDpi} DPI (use PDF for max)")
                    }
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    EprintNotifier.notifyError(EprintLang.t("Save JPG failed", "JPG सेव नहीं हुई"))
                }
            }
        }
    }

    fun exportPdf() {
        val c = croppedPhoto ?: return
        isProcessing = true
        processingLabel = "Exporting ${selectedDpi} DPI PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val res = PassportPhotoEngine.savePassportPdf(
                    ctx, c, photoWidthIn, photoHeightIn, sheetType, sheetCount,
                    selectedDpi, selectedBgColor, selectedStrokeColor, strokeWidthVal, cutLines
                )
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    EprintNotifier.notifyPdfSaved(savedUri = res.savedUri)
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isProcessing = false
                    EprintNotifier.notifyError(EprintLang.t("Save PDF failed", "PDF सेव नहीं हुई"))
                }
            }
        }
    }

    fun printSheet() {
        val c = croppedPhoto ?: return
        try {
            PassportPhotoEngine.printPassportSheet(
                ctx, c, photoWidthIn, photoHeightIn, sheetType, sheetCount,
                selectedDpi, selectedBgColor, selectedStrokeColor, strokeWidthVal, cutLines
            )
        } catch (e: Exception) {
            EprintNotifier.notifyError("Print failed")
        }
    }

    BackHandler {
        when {
            originalPhoto == null -> onBack()
            step == PassportStep.SHEET -> step = PassportStep.CROP
            step == PassportStep.CROP -> step = PassportStep.EDIT
            else -> onBack()
        }
    }

    val checkerPx = with(density) { 12.dp.toPx() }
    val sizeLabel = remember(photoWidthIn, photoHeightIn, sizeUnit) {
        val wDisp = photoWidthIn / sizeUnit.toInches
        val hDisp = photoHeightIn / sizeUnit.toInches
        "${String.format("%.2f", wDisp).trimEnd('0').trimEnd('.')} × ${String.format("%.2f", hDisp).trimEnd('0').trimEnd('.')} ${sizeUnit.label}"
    }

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
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    onClick = {
                        when {
                            originalPhoto == null -> onBack()
                            step == PassportStep.SHEET -> step = PassportStep.CROP
                            step == PassportStep.CROP -> step = PassportStep.EDIT
                            else -> onBack()
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF142631),
                    border = BorderStroke(1.dp, Color(0xFF254454))
                ) {
                    Box(Modifier.padding(8.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
                Column {
                    Text(
                        when {
                            originalPhoto == null -> EprintLang.t("Passport Photo + BG", "पासपोर्ट फ़ोटो + BG")
                            step == PassportStep.EDIT -> "BG & Enhance"
                            step == PassportStep.CROP -> "Crop Photo"
                            else -> "Print Sheet"
                        },
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp
                    )
                    if (originalPhoto != null) {
                        Text(
                            when (step) {
                                PassportStep.EDIT -> "Step 1 of 3 • BG, Smooth & Tone"
                                PassportStep.CROP -> "Step 2 of 3 • Pinch zoom & adjust frame"
                                PassportStep.SHEET -> {
                                    val pxW = (photoWidthIn * selectedDpi).roundToInt().coerceAtMost(2600)
                                    val pxH = (photoHeightIn * selectedDpi).roundToInt().coerceAtMost(2600)
                                    "Step 3 of 3 • $selectedDpi DPI • ${pxW}×${pxH} px"
                                }
                            },
                            color = Color(0xFF2DD4BF),
                            fontSize = 10.sp
                        )
                    }
                }
            }

            if (originalPhoto != null) {
                when (step) {
                    PassportStep.EDIT -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val canUndo = undoStack.isNotEmpty() && !isProcessing
                            val canRedo = redoStack.isNotEmpty() && !isProcessing
                            Surface(
                                onClick = { undoEdit() },
                                enabled = canUndo,
                                shape = RoundedCornerShape(9.dp),
                                color = if (canUndo) Color(0xFF142631) else Color(0xFF0E1B22),
                                border = BorderStroke(1.dp, if (canUndo) Color(0xFF2DD4BF) else Color(0xFF1E3745))
                            ) {
                                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Undo,
                                        "Undo",
                                        tint = if (canUndo) Color.White else Color(0xFF475569),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Surface(
                                onClick = { redoEdit() },
                                enabled = canRedo,
                                shape = RoundedCornerShape(9.dp),
                                color = if (canRedo) Color(0xFF142631) else Color(0xFF0E1B22),
                                border = BorderStroke(1.dp, if (canRedo) Color(0xFF2DD4BF) else Color(0xFF1E3745))
                            ) {
                                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Redo,
                                        "Redo",
                                        tint = if (canRedo) Color.White else Color(0xFF475569),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    step = PassportStep.CROP
                                    imgScale = 1f
                                    imgPan = Offset.Zero
                                },
                                enabled = !isProcessing,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                                modifier = Modifier.height(36.dp)
                            ) {
                                Text("Done", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                                Spacer(Modifier.width(3.dp))
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    PassportStep.CROP -> {
                        Button(
                            onClick = { applyCropAndGoToSheet() },
                            enabled = !isProcessing,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            contentPadding = PaddingValues(horizontal = 13.dp, vertical = 7.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Text("Next", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(16.dp))
                        }
                    }
                    PassportStep.SHEET -> {
                        // Highly noticeable W × H box right in top bar!
                        Surface(
                            onClick = { showSizeDialog = true },
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF1E3A4C),
                            border = BorderStroke(1.8.dp, Color(0xFF2DD4BF))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(Icons.Default.Straighten, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(15.dp))
                                Text(sizeLabel, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 11.5.sp)
                            }
                        }
                    }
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
            val origSafe = originalPhoto
            if (origSafe == null) {
                // Clean Entry Screen
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(28.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .background(
                                Brush.linearGradient(listOf(Color(0xFFE11D48), Color(0xFFFB7185))),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Face, null, tint = Color.White, modifier = Modifier.size(42.dp))
                    }
                    Text(EprintLang.t("Passport Photo Studio", "पासपोर्ट फ़ोटो स्टूडियो"), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        EprintLang.t(
                            "1-tap AI BG remove, Smooth Edge (0–5), Photo Enhance, custom BG & Border stroke, exact W/H crop, and 300–1200 DPI A4 (6/row) & 4×6 (5/row) sheets.",
                            "1-टैप AI BG रिमूव, स्मूद एज (0–5), फ़ोटो एन्हांस, बैकग्राउंड रंग, बॉर्डर, सटीक साइज़ और 300–1200 DPI A4 व 4×6 प्रिंट शीट।"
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
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(EprintLang.t("Add Gallery", "गैलरी से चुनें"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                        OutlinedButton(
                            onClick = { launchCamera() },
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF2DD4BF)),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp)
                        ) {
                            Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(EprintLang.t("Camera", "कैमरा"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
                }
            } else {
                when (step) {
                    // STEP 1: BG + Smooth + Stroke + Enhance Preview
                    PassportStep.EDIT -> {
                        val display = enhancedFg ?: smoothedFg ?: origSafe
                        Canvas(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                            val fit = min(size.width / display.width.toFloat(), size.height / display.height.toFloat())
                            val dw = display.width * fit
                            val dh = display.height * fit
                            val left = (size.width - dw) / 2f
                            val top = (size.height - dh) / 2f

                            val bgC = selectedBgColor
                            if (bgC != null) {
                                drawRect(Color(bgC), Offset(left, top), Size(dw, dh))
                            } else {
                                val cols = (dw / checkerPx).toInt() + 1
                                val rows = (dh / checkerPx).toInt() + 1
                                for (r in 0 until rows) {
                                    for (c in 0 until cols) {
                                        val cx = left + c * checkerPx
                                        val cy = top + r * checkerPx
                                        val cw = min(checkerPx, left + dw - cx)
                                        val ch = min(checkerPx, top + dh - cy)
                                        if (cw > 0f && ch > 0f) {
                                            drawRect(
                                                if ((r + c) % 2 == 0) Color(0xFFE5E7EB) else Color(0xFF9CA3AF),
                                                Offset(cx, cy), Size(cw, ch)
                                            )
                                        }
                                    }
                                }
                            }
                            drawImage(
                                image = display.asImageBitmap(),
                                dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                                dstSize = IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1)),
                                filterQuality = FilterQuality.Low
                            )
                            val stC = selectedStrokeColor
                            if (stC != null && strokeWidthVal > 0.2f) {
                                val px = (min(dw, dh) * (strokeWidthVal / 220f)).coerceAtLeast(2f)
                                drawRect(
                                    Color(stC),
                                    Offset(left + px / 2f, top + px / 2f),
                                    Size(dw - px, dh - px),
                                    style = Stroke(px)
                                )
                            }
                        }
                    }

                    // STEP 2: Interactive Crop Canvas (Thick white handles + 2-finger pinch-zoom & pan!)
                    PassportStep.CROP -> {
                        val display = enhancedFg ?: smoothedFg ?: origSafe
                        val handleGrabPx = with(density) { 28.dp.toPx() }
                        val bracketLenPx = with(density) { 22.dp.toPx() }
                        val lineThickPx = with(density) { 2.8.dp.toPx() }
                        val bracketThickPx = with(density) { 5.dp.toPx() }

                        var lastFittedKey by remember { mutableStateOf("") }
                        LaunchedEffect(cropMode, photoWidthIn, photoHeightIn, lastCanvasSize) {
                            if (lastCanvasSize.width > 0f && lastCanvasSize.height > 0f) {
                                val key = "${cropMode.name}_${photoWidthIn}_${photoHeightIn}"
                                if (key != lastFittedKey) {
                                    when (cropMode) {
                                        CropRatioMode.AUTO_PASSPORT -> fitCropBoxToRatio(1.3f / 1.5f, lastCanvasSize)
                                        CropRatioMode.RATIO_3X4 -> fitCropBoxToRatio(3f / 4f, lastCanvasSize)
                                        CropRatioMode.CUSTOM -> fitCropBoxToRatio((photoWidthIn / photoHeightIn).coerceIn(0.3f, 3.5f), lastCanvasSize)
                                        CropRatioMode.FREE -> Unit
                                    }
                                    lastFittedKey = key
                                }
                                clampPhotoToCoverBox()
                            }
                        }

                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(10.dp)
                                .clipToBounds()
                                .pointerInput(display, cropMode, photoWidthIn, photoHeightIn) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val cw = size.width.toFloat()
                                        val ch = size.height.toFloat()
                                        if (cw <= 0f || ch <= 0f) return@awaitEachGesture

                                        fun currentRectPx() = Rect(
                                            cropBox.left * cw,
                                            cropBox.top * ch,
                                            cropBox.right * cw,
                                            cropBox.bottom * ch
                                        )

                                        val startPt = down.position
                                        val r0 = currentRectPx()
                                        val mx = (r0.left + r0.right) * 0.5f
                                        val my = (r0.top + r0.bottom) * 0.5f

                                        val activeHandle = when {
                                            (startPt - Offset(r0.left, r0.top)).getDistance() <= handleGrabPx -> CropHandle.TL
                                            (startPt - Offset(r0.right, r0.top)).getDistance() <= handleGrabPx -> CropHandle.TR
                                            (startPt - Offset(r0.left, r0.bottom)).getDistance() <= handleGrabPx -> CropHandle.BL
                                            (startPt - Offset(r0.right, r0.bottom)).getDistance() <= handleGrabPx -> CropHandle.BR
                                            cropMode == CropRatioMode.FREE && abs(startPt.y - r0.top) <= handleGrabPx && startPt.x in r0.left..r0.right -> CropHandle.TOP
                                            cropMode == CropRatioMode.FREE && abs(startPt.y - r0.bottom) <= handleGrabPx && startPt.x in r0.left..r0.right -> CropHandle.BOTTOM
                                            cropMode == CropRatioMode.FREE && abs(startPt.x - r0.left) <= handleGrabPx && startPt.y in r0.top..r0.bottom -> CropHandle.LEFT
                                            cropMode == CropRatioMode.FREE && abs(startPt.x - r0.right) <= handleGrabPx && startPt.y in r0.top..r0.bottom -> CropHandle.RIGHT
                                            abs(startPt.x - mx) <= handleGrabPx && abs(startPt.y - r0.top) <= handleGrabPx -> CropHandle.TOP
                                            abs(startPt.x - mx) <= handleGrabPx && abs(startPt.y - r0.bottom) <= handleGrabPx -> CropHandle.BOTTOM
                                            abs(startPt.x - r0.left) <= handleGrabPx && abs(startPt.y - my) <= handleGrabPx -> CropHandle.LEFT
                                            abs(startPt.x - r0.right) <= handleGrabPx && abs(startPt.y - my) <= handleGrabPx -> CropHandle.RIGHT
                                            else -> CropHandle.NONE
                                        }

                                        val lockedRatio: Float? = when (cropMode) {
                                            CropRatioMode.AUTO_PASSPORT -> 1.3f / 1.5f
                                            CropRatioMode.RATIO_3X4 -> 3f / 4f
                                            CropRatioMode.CUSTOM -> (photoWidthIn / photoHeightIn).coerceIn(0.3f, 3.5f)
                                            CropRatioMode.FREE -> null
                                        }
                                        val minSide = min(cw, ch) * 0.2f
                                        var didPinch = false

                                        do {
                                            val event = awaitPointerEvent()
                                            val pressed = event.changes.filter { it.pressed }
                                            if (pressed.size >= 2) {
                                                didPinch = true
                                                val z = event.calculateZoom()
                                                val p = event.calculatePan()
                                                val oldS = imgScale
                                                val newS = (imgScale * z).coerceIn(0.55f, 6.5f)
                                                val cent = event.calculateCentroid(useCurrent = true)
                                                val adj = (cent - Offset(cw / 2f, ch / 2f) - imgPan) * (1f - newS / oldS)
                                                imgScale = newS
                                                imgPan = Offset(
                                                    (imgPan.x + p.x + adj.x).coerceIn(-cw * 1.4f, cw * 1.4f),
                                                    (imgPan.y + p.y + adj.y).coerceIn(-ch * 1.4f, ch * 1.4f)
                                                )
                                                event.changes.forEach { it.consume() }
                                            } else if (pressed.size == 1 && !didPinch) {
                                                val chg = pressed.first()
                                                val delta = chg.position - chg.previousPosition
                                                if (activeHandle == CropHandle.NONE) {
                                                    // Pan the underlying photo freely inside the locked box!
                                                    imgPan = Offset(
                                                        (imgPan.x + delta.x).coerceIn(-cw * 1.4f, cw * 1.4f),
                                                        (imgPan.y + delta.y).coerceIn(-ch * 1.4f, ch * 1.4f)
                                                    )
                                                } else {
                                                    val cur = currentRectPx()
                                                    var l = cur.left
                                                    var t = cur.top
                                                    var r = cur.right
                                                    var b = cur.bottom

                                                    if (lockedRatio == null) {
                                                        when (activeHandle) {
                                                            CropHandle.TL -> { l += delta.x; t += delta.y }
                                                            CropHandle.TR -> { r += delta.x; t += delta.y }
                                                            CropHandle.BL -> { l += delta.x; b += delta.y }
                                                            CropHandle.BR -> { r += delta.x; b += delta.y }
                                                            CropHandle.TOP -> t += delta.y
                                                            CropHandle.BOTTOM -> b += delta.y
                                                            CropHandle.LEFT -> l += delta.x
                                                            CropHandle.RIGHT -> r += delta.x
                                                            else -> Unit
                                                        }
                                                    } else {
                                                        val cx = (l + r) * 0.5f
                                                        val cy = (t + b) * 0.5f
                                                        var newW = r - l
                                                        when (activeHandle) {
                                                            CropHandle.TL, CropHandle.BL -> newW -= delta.x
                                                            CropHandle.TR, CropHandle.BR -> newW += delta.x
                                                            CropHandle.LEFT -> newW -= delta.x
                                                            CropHandle.RIGHT -> newW += delta.x
                                                            CropHandle.TOP -> newW -= delta.y * lockedRatio
                                                            CropHandle.BOTTOM -> newW += delta.y * lockedRatio
                                                            else -> Unit
                                                        }
                                                        val maxAllowedW = min(cw - 16f, (ch - 16f) * lockedRatio)
                                                        newW = newW.coerceIn(minSide, maxAllowedW.coerceAtLeast(minSide))
                                                        val newH = newW / lockedRatio
                                                        l = cx - newW * 0.5f
                                                        r = cx + newW * 0.5f
                                                        t = cy - newH * 0.5f
                                                        b = cy + newH * 0.5f
                                                    }

                                                    l = l.coerceIn(4f, cw - minSide)
                                                    t = t.coerceIn(4f, ch - minSide)
                                                    r = r.coerceIn(l + minSide, cw - 4f)
                                                    b = b.coerceIn(t + minSide, ch - 4f)
                                                    cropBox = Rect(l / cw, t / ch, r / cw, b / ch)
                                                }
                                                chg.consume()
                                            }
                                        } while (event.changes.any { it.pressed })
                                        clampPhotoToCoverBox()
                                    }
                                }
                        ) {
                            lastCanvasSize = size
                            val fit = min(size.width / display.width.toFloat(), size.height / display.height.toFloat())
                            val eff = fit * imgScale
                            val dw = display.width * eff
                            val dh = display.height * eff
                            val imgL = (size.width - dw) * 0.5f + imgPan.x
                            val imgT = (size.height - dh) * 0.5f + imgPan.y

                            val bgC = selectedBgColor
                            drawRect(Color(bgC ?: AndroidColor.WHITE), Offset(imgL, imgT), Size(dw, dh))
                            drawImage(
                                image = display.asImageBitmap(),
                                dstOffset = IntOffset(imgL.roundToInt(), imgT.roundToInt()),
                                dstSize = IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1)),
                                filterQuality = FilterQuality.Low
                            )

                            val l = cropBox.left * size.width
                            val t = cropBox.top * size.height
                            val r = cropBox.right * size.width
                            val b = cropBox.bottom * size.height

                            // Dark mask outside crop frame
                            val shade = Color.Black.copy(alpha = 0.58f)
                            drawRect(shade, Offset.Zero, Size(size.width, t))
                            drawRect(shade, Offset(0f, b), Size(size.width, size.height - b))
                            drawRect(shade, Offset(0f, t), Size(l, b - t))
                            drawRect(shade, Offset(r, t), Size(size.width - r, b - t))

                            // Live border stroke preview inside frame
                            val stC = selectedStrokeColor
                            if (stC != null && strokeWidthVal > 0.2f) {
                                val spx = (min(r - l, b - t) * (strokeWidthVal / 220f)).coerceAtLeast(2f)
                                drawRect(Color(stC), Offset(l + spx / 2f, t + spx / 2f), Size(r - l - spx, b - t - spx), style = Stroke(spx))
                            }

                            // Subtle rule-of-thirds grid
                            val thirdW = (r - l) / 3f
                            val thirdH = (b - t) / 3f
                            val gridCol = Color.White.copy(alpha = 0.35f)
                            drawLine(gridCol, Offset(l + thirdW, t), Offset(l + thirdW, b), 1f)
                            drawLine(gridCol, Offset(l + thirdW * 2f, t), Offset(l + thirdW * 2f, b), 1f)
                            drawLine(gridCol, Offset(l, t + thirdH), Offset(r, t + thirdH), 1f)
                            drawLine(gridCol, Offset(l, t + thirdH * 2f), Offset(r, t + thirdH * 2f), 1f)

                            // Thick white crop frame
                            drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Stroke(lineThickPx))

                            // Bold corner L-brackets
                            val bc = Color(0xFF2DD4BF)
                            // TL
                            drawLine(bc, Offset(l, t), Offset(l + bracketLenPx, t), bracketThickPx)
                            drawLine(bc, Offset(l, t), Offset(l, t + bracketLenPx), bracketThickPx)
                            // TR
                            drawLine(bc, Offset(r, t), Offset(r - bracketLenPx, t), bracketThickPx)
                            drawLine(bc, Offset(r, t), Offset(r, t + bracketLenPx), bracketThickPx)
                            // BL
                            drawLine(bc, Offset(l, b), Offset(l + bracketLenPx, b), bracketThickPx)
                            drawLine(bc, Offset(l, b), Offset(l, b - bracketLenPx), bracketThickPx)
                            // BR
                            drawLine(bc, Offset(r, b), Offset(r - bracketLenPx, b), bracketThickPx)
                            drawLine(bc, Offset(r, b), Offset(r, b - bracketLenPx), bracketThickPx)

                            // Thick center edge bars (easy to grab!)
                            val mx = (l + r) * 0.5f
                            val my = (t + b) * 0.5f
                            val eb = bracketLenPx * 0.7f
                            drawLine(Color.White, Offset(mx - eb, t), Offset(mx + eb, t), bracketThickPx)
                            drawLine(Color.White, Offset(mx - eb, b), Offset(mx + eb, b), bracketThickPx)
                            drawLine(Color.White, Offset(l, my - eb), Offset(l, my + eb), bracketThickPx)
                            drawLine(Color.White, Offset(r, my - eb), Offset(r, my + eb), bracketThickPx)
                        }

                        // Hint pill bottom-center
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xCC0A141A),
                            border = BorderStroke(1.dp, Color(0xFF335566)),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 8.dp)
                        ) {
                            Text(
                                "Drag handles to crop • Pinch / drag photo to fit",
                                color = Color(0xFFE2E8F0),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }

                    // STEP 3: Live 1:1 Studio Print Sheet Preview
                    PassportStep.SHEET -> {
                        val c = croppedPhoto ?: return@Box
                        val spec = remember(sheetType, sheetCount, photoWidthIn, photoHeightIn) {
                            PassportPhotoEngine.computeSheetSpec(sheetType, sheetCount, photoWidthIn, photoHeightIn)
                        }
                        val previewTile = remember(c, photoWidthIn, photoHeightIn, selectedBgColor, selectedStrokeColor, strokeWidthVal) {
                            PassportPhotoEngine.buildPassportTile(
                                c, photoWidthIn, photoHeightIn, 240, selectedBgColor, selectedStrokeColor, strokeWidthVal
                            )
                        }
                        val sheetBitmap = remember(previewTile, spec, cutLines) {
                            val maxSide = 1200f
                            val scale = min(maxSide / spec.sheetWidthIn, maxSide / spec.sheetHeightIn)
                            val bw = (spec.sheetWidthIn * scale).roundToInt().coerceAtLeast(100)
                            val bh = (spec.sheetHeightIn * scale).roundToInt().coerceAtLeast(100)
                            Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also {
                                PassportPhotoEngine.drawPassportSheet(
                                    AndroidCanvas(it), previewTile, spec, bw.toFloat(), bh.toFloat(), cutLines
                                )
                            }
                        }
                        var lastTapTimeMs by remember { mutableLongStateOf(0L) }
                        var lastTapPos by remember { mutableStateOf(Offset.Zero) }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clipToBounds()
                                .pointerInput(sheetBitmap) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val cw = size.width.toFloat()
                                        val ch = size.height.toFloat()
                                        if (cw <= 0f || ch <= 0f) return@awaitEachGesture

                                        var didMulti = false
                                        var totalDrag = 0f
                                        val startTime = System.currentTimeMillis()
                                        val startPos = down.position

                                        do {
                                            val event = awaitPointerEvent()
                                            val pressed = event.changes.filter { it.pressed }
                                            if (pressed.size >= 2) {
                                                didMulti = true
                                                val z = event.calculateZoom()
                                                val p = event.calculatePan()
                                                val oldS = sheetScale
                                                val newS = (sheetScale * z).coerceIn(1f, 6f)
                                                val cent = event.calculateCentroid(useCurrent = true)
                                                val adj = (cent - Offset(cw / 2f, ch / 2f) - sheetPan) * (1f - newS / oldS)
                                                sheetScale = newS
                                                if (newS <= 1.01f) {
                                                    sheetPan = Offset.Zero
                                                } else {
                                                    val maxPx = cw * (newS - 1f) * 0.6f
                                                    val maxPy = ch * (newS - 1f) * 0.6f
                                                    sheetPan = Offset(
                                                        (sheetPan.x + p.x + adj.x).coerceIn(-maxPx, maxPx),
                                                        (sheetPan.y + p.y + adj.y).coerceIn(-maxPy, maxPy)
                                                    )
                                                }
                                                event.changes.forEach { it.consume() }
                                            } else if (pressed.size == 1 && !didMulti) {
                                                val chg = pressed.first()
                                                val delta = chg.position - chg.previousPosition
                                                totalDrag += delta.getDistance()
                                                if (sheetScale > 1.01f) {
                                                    val maxPx = cw * (sheetScale - 1f) * 0.6f
                                                    val maxPy = ch * (sheetScale - 1f) * 0.6f
                                                    sheetPan = Offset(
                                                        (sheetPan.x + delta.x).coerceIn(-maxPx, maxPx),
                                                        (sheetPan.y + delta.y).coerceIn(-maxPy, maxPy)
                                                    )
                                                    chg.consume()
                                                }
                                            }
                                        } while (event.changes.any { it.pressed })

                                        if (!didMulti && totalDrag < 18f) {
                                            val now = System.currentTimeMillis()
                                            if (now - lastTapTimeMs < 290L && (startPos - lastTapPos).getDistance() < 60f) {
                                                sheetScale = 1f
                                                sheetPan = Offset.Zero
                                                lastTapTimeMs = 0L
                                            } else {
                                                lastTapTimeMs = now
                                                lastTapPos = startPos
                                            }
                                        }
                                        if (sheetScale <= 1.01f) {
                                            sheetScale = 1f
                                            sheetPan = Offset.Zero
                                        }
                                        @Suppress("UNUSED_VARIABLE")
                                        val _elapsed = startTime
                                    }
                                }
                        ) {
                            Canvas(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(14.dp)
                            ) {
                                val fit = min(size.width / sheetBitmap.width.toFloat(), size.height / sheetBitmap.height.toFloat())
                                val dw = sheetBitmap.width * fit * sheetScale
                                val dh = sheetBitmap.height * fit * sheetScale
                                val left = (size.width - dw) * 0.5f + sheetPan.x
                                val top = (size.height - dh) * 0.5f + sheetPan.y
                                drawRect(Color.Black.copy(alpha = 0.35f), Offset(left + 6f, top + 6f), Size(dw, dh))
                                drawImage(
                                    sheetBitmap.asImageBitmap(),
                                    dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                                    dstSize = IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1)),
                                    filterQuality = if (sheetScale > 1.4f) FilterQuality.Medium else FilterQuality.Low
                                )
                            }
                            if (sheetScale > 1.02f) {
                                Surface(
                                    onClick = {
                                        sheetScale = 1f
                                        sheetPan = Offset.Zero
                                    },
                                    shape = RoundedCornerShape(999.dp),
                                    color = Color(0xDD0A141A),
                                    border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(10.dp)
                                ) {
                                    Text(
                                        "${String.format("%.1f", sheetScale)}×  Reset",
                                        color = Color(0xFF2DD4BF),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (isProcessing) {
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
                        Text(processingLabel, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // ============================================================
        // BOTTOM CONTROLS PER STEP
        // ============================================================
        if (originalPhoto != null) {
            Surface(
                color = Color(0xFF101F27),
                border = BorderStroke(1.dp, Color(0xFF1E3745))
            ) {
                when (step) {
                    PassportStep.EDIT -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Row 1: 1-Tap AI Remove BG + Smooth 0..5 strip
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { runAiBgRemove() },
                                    enabled = !isProcessing,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (bgRemoved) Color(0xFF14532D) else Color(0xFF0F766E),
                                        contentColor = Color.White
                                    ),
                                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 8.dp),
                                    modifier = Modifier.height(38.dp)
                                ) {
                                    Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        if (bgRemoved) "BG Removed" else "AI Remove BG",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                // Non-destructive Smooth Edge 0..5
                                Row(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    (0..5).forEach { lvl ->
                                        val active = smoothLevel == lvl
                                        Surface(
                                            onClick = { if (bgRemoved && !isProcessing) applySmooth(lvl) else smoothLevel = lvl },
                                            shape = RoundedCornerShape(7.dp),
                                            color = if (active) Color(0xFF2DD4BF) else Color(0xFF172E3A),
                                            border = BorderStroke(1.dp, if (active) Color(0xFF5EEAD4) else Color(0xFF2A495B)),
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(34.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    "$lvl",
                                                    color = if (active) Color(0xFF042F2E) else Color.White,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.ExtraBold
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Active Inline Sub-Panel (BG / Border / Enhance)
                            when (editTab) {
                                EditPanelTab.BG -> {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        passportBgPresets.forEach { sw ->
                                            val sel = selectedBgColor == sw.androidColor
                                            ColorChipPill(sw.label, sw.androidColor, sel) {
                                                if (selectedBgColor != sw.androidColor) {
                                                    recordUndo()
                                                    selectedBgColor = sw.androidColor
                                                }
                                            }
                                        }
                                        Surface(
                                            onClick = { colorPickerForStroke = false; showColorPicker = true },
                                            shape = RoundedCornerShape(9.dp),
                                            color = Color(0xFF172C38),
                                            border = BorderStroke(1.2.dp, Color(0xFFF59E0B))
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Icon(Icons.Default.Palette, null, tint = Color(0xFFFBBF24), modifier = Modifier.size(14.dp))
                                                Text("Custom", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                                EditPanelTab.BORDER -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            strokePresets.forEach { sw ->
                                                val sel = selectedStrokeColor == sw.androidColor
                                                ColorChipPill(sw.label, sw.androidColor, sel) {
                                                    if (selectedStrokeColor != sw.androidColor) {
                                                        recordUndo()
                                                        selectedStrokeColor = sw.androidColor
                                                    }
                                                }
                                            }
                                            Surface(
                                                onClick = { colorPickerForStroke = true; showColorPicker = true },
                                                shape = RoundedCornerShape(9.dp),
                                                color = Color(0xFF172C38),
                                                border = BorderStroke(1.2.dp, Color(0xFFF59E0B))
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                                ) {
                                                    Icon(Icons.Default.Palette, null, tint = Color(0xFFFBBF24), modifier = Modifier.size(13.dp))
                                                    Text("Custom", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                        if (selectedStrokeColor != null) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text("Stroke", color = Color(0xFFCBD5E1), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(44.dp))
                                                Slider(
                                                    value = strokeWidthVal,
                                                    onValueChange = { strokeWidthVal = it },
                                                    valueRange = 0.5f..10f,
                                                    modifier = Modifier.weight(1f).height(24.dp),
                                                    colors = SliderDefaults.colors(
                                                        thumbColor = Color(0xFF2DD4BF),
                                                        activeTrackColor = Color(0xFF2DD4BF),
                                                        inactiveTrackColor = Color(0xFF254454)
                                                    )
                                                )
                                                Text("${String.format("%.1f", strokeWidthVal)}", color = Color(0xFF2DD4BF), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(26.dp))
                                            }
                                        }
                                    }
                                }
                                EditPanelTab.ENHANCE -> {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 204.dp)
                                            .verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Button(
                                                onClick = { runAutoEnhance() },
                                                enabled = !isProcessing,
                                                shape = RoundedCornerShape(9.dp),
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7), contentColor = Color.White),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                                modifier = Modifier.weight(1f).height(28.dp)
                                            ) {
                                                Icon(Icons.Default.AutoFixHigh, null, modifier = Modifier.size(14.dp))
                                                Spacer(Modifier.width(5.dp))
                                                Text("Auto Enhance", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    if (!enhanceParams.isDefault()) {
                                                        recordUndo()
                                                        enhanceParams = PhotoEnhanceParams()
                                                    }
                                                },
                                                shape = RoundedCornerShape(9.dp),
                                                border = BorderStroke(1.dp, Color(0xFF335566)),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                                modifier = Modifier.height(28.dp)
                                            ) {
                                                Text("Reset", color = Color(0xFFFCA5A5), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                        EnhanceSliderRow("Brightness", enhanceParams.brightness, -0.45f..0.45f, 0.02f, { recordUndo() }) {
                                            enhanceParams = enhanceParams.copy(brightness = it)
                                        }
                                        EnhanceSliderRow("Contrast", enhanceParams.contrast, -0.45f..0.45f, 0.02f, { recordUndo() }) {
                                            enhanceParams = enhanceParams.copy(contrast = it)
                                        }
                                        EnhanceSliderRow("Highlights", enhanceParams.highlights, -0.5f..0.5f, 0.02f, { recordUndo() }) {
                                            enhanceParams = enhanceParams.copy(highlights = it)
                                        }
                                        EnhanceSliderRow("Shadows", enhanceParams.shadows, -0.5f..0.5f, 0.02f, { recordUndo() }) {
                                            enhanceParams = enhanceParams.copy(shadows = it)
                                        }
                                        EnhanceSliderRow("Warmth", enhanceParams.warmth, -0.45f..0.45f, 0.02f, { recordUndo() }) {
                                            enhanceParams = enhanceParams.copy(warmth = it)
                                        }
                                        EnhanceSliderRow("Color", enhanceParams.saturation, -0.6f..0.6f, 0.02f, { recordUndo() }) {
                                            enhanceParams = enhanceParams.copy(saturation = it)
                                        }
                                        EnhanceSliderRow("Skin Smooth", enhanceParams.skinSmooth, 0f..1f, 0.05f, { recordUndo() }) {
                                            enhanceParams = enhanceParams.copy(skinSmooth = it)
                                        }
                                    }
                                }
                            }

                            // Row 3: 3 Clean Mode Toggle Buttons (BG | Border | Enhance) + Change Photo
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                StepTabButton("BG Color", Icons.Default.FormatColorFill, editTab == EditPanelTab.BG, Modifier.weight(1f)) {
                                    editTab = EditPanelTab.BG
                                }
                                StepTabButton("Border", Icons.Default.BorderStyle, editTab == EditPanelTab.BORDER, Modifier.weight(1f)) {
                                    editTab = EditPanelTab.BORDER
                                }
                                StepTabButton("Enhance", Icons.Default.Tune, editTab == EditPanelTab.ENHANCE, Modifier.weight(1f)) {
                                    editTab = EditPanelTab.ENHANCE
                                }
                                StepTabButton("New", Icons.Default.PhotoLibrary, false, Modifier.weight(0.75f)) {
                                    galleryPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                                }
                            }
                        }
                    }

                    // STEP 2: ONLY 4 Clean Ratios (Free | Auto 1.3×1.5 | 3×4 | W / H)
                    PassportStep.CROP -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                CropRatioMode.entries.forEach { m ->
                                    val active = cropMode == m
                                    Surface(
                                        onClick = {
                                            if (m == CropRatioMode.CUSTOM) {
                                                showSizeDialog = true
                                            } else {
                                                cropMode = m
                                                when (m) {
                                                    CropRatioMode.AUTO_PASSPORT -> {
                                                        photoWidthIn = 1.3f
                                                        photoHeightIn = 1.5f
                                                        sizeUnit = SizeUnit.IN
                                                    }
                                                    CropRatioMode.RATIO_3X4 -> {
                                                        photoWidthIn = 3f / 2.54f
                                                        photoHeightIn = 4f / 2.54f
                                                        sizeUnit = SizeUnit.CM
                                                    }
                                                    else -> Unit
                                                }
                                            }
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (active) Color(0xFF0F766E) else Color(0xFF152A35),
                                        border = BorderStroke(
                                            if (active) 1.6.dp else 1.dp,
                                            if (active) Color(0xFF2DD4BF) else Color(0xFF294859)
                                        ),
                                        modifier = Modifier.weight(1f).height(42.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                                            Text(
                                                m.label,
                                                color = if (active) Color.White else Color(0xFFCBD5E1),
                                                fontSize = if (m == CropRatioMode.AUTO_PASSPORT) 10.5.sp else 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                textAlign = TextAlign.Center,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    onClick = { showSizeDialog = true },
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color(0xFF1B3646),
                                    border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
                                ) {
                                    Text(
                                        "Size: $sizeLabel  ✎",
                                        color = Color.White,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                                TextButton(onClick = {
                                    imgScale = 1f
                                    imgPan = Offset.Zero
                                    clampPhotoToCoverBox()
                                }) {
                                    Text("Reset Zoom", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    // STEP 3: A4 Standard (6×7 | 5×6 | 5×7 | Single) + Row Adder + DPI + Border + Export
                    PassportStep.SHEET -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            // Clear "A4 Standard" heading + live photo count badge
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "A4 Standard",
                                    color = Color(0xFFCBD5E1),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                if (sheetType != PassportSheetType.SINGLE) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = Color(0xFF132F3B),
                                        border = BorderStroke(1.dp, Color(0xFF2DD4BF).copy(alpha = 0.6f))
                                    ) {
                                        Text(
                                            "$sheetCount / ${sheetType.maxCount} photos",
                                            color = Color(0xFF2DD4BF),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }

                            // Sheet Grid Modes: 6×7 | 5×6 | 5×7 | Single
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                PassportSheetType.entries.forEach { st ->
                                    val active = sheetType == st
                                    Surface(
                                        onClick = {
                                            sheetType = st
                                            sheetCount = when (st) {
                                                PassportSheetType.A4_6X7 -> if (sheetCount in 6..st.maxCount && sheetCount % 6 == 0) sheetCount else 6
                                                PassportSheetType.A4_5X6 -> if (sheetCount in 5..st.maxCount && sheetCount % 5 == 0) sheetCount else 5
                                                PassportSheetType.A4_5X7 -> if (sheetCount in 5..st.maxCount && sheetCount % 5 == 0) sheetCount else 5
                                                PassportSheetType.SINGLE -> 1
                                            }
                                            sheetScale = 1f
                                            sheetPan = Offset.Zero
                                        },
                                        shape = RoundedCornerShape(9.dp),
                                        color = if (active) Color(0xFF0F766E) else Color(0xFF152A35),
                                        border = BorderStroke(
                                            if (active) 1.5.dp else 1.dp,
                                            if (active) Color(0xFF2DD4BF) else Color(0xFF284656)
                                        ),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 6.dp)) {
                                            Text(
                                                st.label,
                                                color = if (active) Color.White else Color(0xFFCBD5E1),
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }

                            // Quick Count Presets + "+ row" button (6|12|24|+ or 5|10|15|+)
                            if (sheetType != PassportSheetType.SINGLE) {
                                val presets = if (sheetType == PassportSheetType.A4_6X7) {
                                    PassportPhotoEngine.a4SixCounts
                                } else {
                                    PassportPhotoEngine.a4FiveCounts
                                }
                                val isCustomCount = sheetCount !in presets
                                val atMax = sheetCount >= sheetType.maxCount
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "Photos",
                                        color = Color(0xFF94A3B8),
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.width(38.dp)
                                    )
                                    presets.forEach { cnt ->
                                        val sel = sheetCount == cnt
                                        Surface(
                                            onClick = { sheetCount = cnt },
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (sel) Color(0xFF2DD4BF) else Color(0xFF172E3A),
                                            border = BorderStroke(1.dp, if (sel) Color(0xFF5EEAD4) else Color(0xFF284656)),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 6.dp)) {
                                                Text(
                                                    "$cnt",
                                                    color = if (sel) Color(0xFF042F2E) else Color.White,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                    Surface(
                                        onClick = {
                                            if (sheetCount < sheetType.maxCount) {
                                                sheetCount = (sheetCount + sheetType.cols).coerceAtMost(sheetType.maxCount)
                                            } else {
                                                EprintNotifier.notifyError("Max ${sheetType.maxCount} photos")
                                            }
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isCustomCount) Color(0xFF2DD4BF) else Color(0xFF1A3A4A),
                                        border = BorderStroke(
                                            1.2.dp,
                                            if (isCustomCount) Color(0xFF5EEAD4) else Color(0xFF2DD4BF).copy(alpha = 0.7f)
                                        ),
                                        modifier = Modifier.weight(1.1f)
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp)) {
                                            val plusLabel = when {
                                                atMax -> "Max $sheetCount"
                                                isCustomCount -> "$sheetCount  +"
                                                else -> "+${sheetType.cols}"
                                            }
                                            Text(
                                                plusLabel,
                                                color = if (isCustomCount) Color(0xFF042F2E) else Color(0xFF2DD4BF),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }

                            // DPI Selector (300 | 600 | 900 | 1200)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text("DPI", color = Color(0xFFCBD5E1), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                PassportPhotoEngine.dpiOptions.forEach { d ->
                                    val sel = selectedDpi == d
                                    Surface(
                                        onClick = { selectedDpi = d },
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (sel) Color(0xFFF59E0B) else Color(0xFF152A35),
                                        border = BorderStroke(1.dp, if (sel) Color(0xFFFDE68A) else Color(0xFF284656)),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 6.dp)) {
                                            Text(
                                                "$d",
                                                color = if (sel) Color(0xFF1C1917) else Color.White,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.ExtraBold
                                            )
                                        }
                                    }
                                }
                            }

                            // Border quick toggle (brightly highlighted when expanded!) + Cut lines switch
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Surface(
                                    onClick = { showSheetBorderPanel = !showSheetBorderPanel },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (showSheetBorderPanel) Color(0xFF0F766E) else Color(0xFF152A35),
                                    border = BorderStroke(
                                        if (showSheetBorderPanel) 1.6.dp else 1.dp,
                                        if (showSheetBorderPanel || selectedStrokeColor != null) Color(0xFF2DD4BF) else Color(0xFF284656)
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.BorderStyle,
                                            null,
                                            tint = if (showSheetBorderPanel) Color.White else Color(0xFF2DD4BF),
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Text(
                                            if (selectedStrokeColor == null) "Border: Off" else "Border: ${String.format("%.1f", strokeWidthVal)}",
                                            color = Color.White,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Icon(
                                            if (showSheetBorderPanel) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            null,
                                            tint = if (showSheetBorderPanel) Color(0xFF99F6E4) else Color(0xFF94A3B8),
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                                if (sheetType != PassportSheetType.SINGLE) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("Cut Lines", color = Color(0xFFCBD5E1), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        Switch(
                                            checked = cutLines,
                                            onCheckedChange = { cutLines = it },
                                            modifier = Modifier.height(26.dp)
                                        )
                                    }
                                }
                            }

                            if (showSheetBorderPanel) {
                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        strokePresets.forEach { sw ->
                                            ColorChipPill(sw.label, sw.androidColor, selectedStrokeColor == sw.androidColor) {
                                                selectedStrokeColor = sw.androidColor
                                            }
                                        }
                                        Surface(
                                            onClick = { colorPickerForStroke = true; showColorPicker = true },
                                            shape = RoundedCornerShape(9.dp),
                                            color = Color(0xFF172C38),
                                            border = BorderStroke(1.2.dp, Color(0xFFF59E0B))
                                        ) {
                                            Text(
                                                "Custom",
                                                color = Color(0xFFFBBF24),
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp)
                                            )
                                        }
                                    }
                                    if (selectedStrokeColor != null) {
                                        Slider(
                                            value = strokeWidthVal,
                                            onValueChange = { strokeWidthVal = it },
                                            valueRange = 0.5f..10f,
                                            modifier = Modifier.height(22.dp),
                                            colors = SliderDefaults.colors(thumbColor = Color(0xFF2DD4BF), activeTrackColor = Color(0xFF2DD4BF), inactiveTrackColor = Color(0xFF254454))
                                        )
                                    }
                                }
                            }

                            // 3 Big Clear Export Buttons: Save JPG | Save PDF | Print
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Button(
                                    onClick = { exportJpg() },
                                    enabled = !isProcessing,
                                    shape = RoundedCornerShape(11.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                                    modifier = Modifier.weight(1f).height(44.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                ) {
                                    Icon(Icons.Default.Image, null, modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("Save JPG", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                                Button(
                                    onClick = { exportPdf() },
                                    enabled = !isProcessing,
                                    shape = RoundedCornerShape(11.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626), contentColor = Color.White),
                                    modifier = Modifier.weight(1f).height(44.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                ) {
                                    Icon(Icons.Default.PictureAsPdf, null, modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("Save PDF", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                                Button(
                                    onClick = { printSheet() },
                                    enabled = !isProcessing,
                                    shape = RoundedCornerShape(11.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB), contentColor = Color.White),
                                    modifier = Modifier.weight(1f).height(44.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                ) {
                                    Icon(Icons.Default.Print, null, modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("Print", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Noticeable, High-Contrast W × H Custom Size Dialog
    if (showSizeDialog) {
        SizeInputDialog(
            initialW = photoWidthIn / sizeUnit.toInches,
            initialH = photoHeightIn / sizeUnit.toInches,
            initialUnit = sizeUnit,
            onDismiss = { showSizeDialog = false },
            onApply = { wVal, hVal, unit ->
                sizeUnit = unit
                photoWidthIn = (wVal * unit.toInches).coerceIn(0.4f, 6f)
                photoHeightIn = (hVal * unit.toInches).coerceIn(0.4f, 6f)
                cropMode = CropRatioMode.CUSTOM
                showSizeDialog = false
            }
        )
    }

    // Working Rainbow Hue + Sat/Val + Hex Custom Color Picker Dialog
    if (showColorPicker) {
        val initialCol = if (colorPickerForStroke) (selectedStrokeColor ?: AndroidColor.BLACK) else (selectedBgColor ?: AndroidColor.WHITE)
        CustomColorPickerDialog(
            title = if (colorPickerForStroke) "Border Color" else "Background Color",
            initialColor = initialCol,
            onDismiss = { showColorPicker = false },
            onPick = { picked ->
                recordUndo()
                if (colorPickerForStroke) selectedStrokeColor = picked else selectedBgColor = picked
                showColorPicker = false
            }
        )
    }
}

@Composable
private fun ColorChipPill(label: String, androidColor: Int?, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(9.dp),
        color = if (selected) Color(0xFF0F766E) else Color(0xFF172C38),
        border = BorderStroke(if (selected) 1.6.dp else 1.dp, if (selected) Color(0xFF2DD4BF) else Color(0xFF2A495B))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(13.dp)
                    .clip(CircleShape)
                    .background(if (androidColor != null) Color(androidColor) else Color(0xFFCBD5E1))
                    .border(1.1.dp, Color.White, CircleShape)
            )
            Text(label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun StepTabButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) Color(0xFF0F766E) else Color(0xFF152A35),
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) Color(0xFF2DD4BF) else Color(0xFF233F4F)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, null, tint = if (selected) Color(0xFFFEF08A) else Color(0xFFCBD5E1), modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(label, color = if (selected) Color.White else Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun EnhanceSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    stepSize: Float,
    onChangeStart: () -> Unit,
    onChange: (Float) -> Unit
) {
    val latestOnChange by rememberUpdatedState(onChange)
    val latestOnStart by rememberUpdatedState(onChangeStart)
    val latestRange by rememberUpdatedState(range)
    val isBipolar = range.start < 0f && range.endInclusive > 0f

    Row(
        modifier = Modifier.fillMaxWidth().height(23.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            label,
            color = Color(0xFFE2E8F0),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.width(62.dp)
        )
        Surface(
            onClick = {
                latestOnStart()
                latestOnChange((value - stepSize).coerceIn(range.start, range.endInclusive))
            },
            shape = RoundedCornerShape(5.dp),
            color = Color(0xFF172E3A),
            border = BorderStroke(0.8.dp, Color(0xFF2E5266)),
            modifier = Modifier.size(width = 21.dp, height = 19.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text("−", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        Canvas(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        latestOnStart()
                        val r = latestRange
                        val span = (r.endInclusive - r.start).coerceAtLeast(0.0001f)
                        val pad = 7.dp.toPx()
                        fun updateAt(x: Float) {
                            val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                            val frac = ((x - pad) / usable).coerceIn(0f, 1f)
                            latestOnChange(r.start + frac * span)
                        }
                        updateAt(down.position.x)
                        down.consume()
                        do {
                            val ev = awaitPointerEvent()
                            val pt = ev.changes.firstOrNull { it.pressed } ?: break
                            updateAt(pt.position.x)
                            pt.consume()
                        } while (ev.changes.any { it.pressed })
                    }
                }
        ) {
            val pad = 7.dp.toPx()
            val cy = size.height * 0.5f
            val startX = pad
            val endX = (size.width - pad).coerceAtLeast(startX + 1f)
            val usable = endX - startX
            val span = (range.endInclusive - range.start).coerceAtLeast(0.0001f)
            val frac = ((value - range.start) / span).coerceIn(0f, 1f)
            val thumbX = startX + frac * usable
            val anchorX = if (isBipolar) {
                startX + ((0f - range.start) / span).coerceIn(0f, 1f) * usable
            } else {
                startX
            }

            // Crisp thin white track
            drawLine(
                color = Color.White.copy(alpha = 0.85f),
                start = Offset(startX, cy),
                end = Offset(endX, cy),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
            // Teal active segment
            drawLine(
                color = Color(0xFF2DD4BF),
                start = Offset(min(anchorX, thumbX), cy),
                end = Offset(max(anchorX, thumbX), cy),
                strokeWidth = 2.6.dp.toPx(),
                cap = StrokeCap.Round
            )
            // Crisp circular thumb
            val thumbR = 5.5.dp.toPx()
            drawCircle(color = Color(0xFF2DD4BF), radius = thumbR, center = Offset(thumbX, cy))
            drawCircle(color = Color.White, radius = thumbR, center = Offset(thumbX, cy), style = Stroke(1.5.dp.toPx()))
        }
        Surface(
            onClick = {
                latestOnStart()
                latestOnChange((value + stepSize).coerceIn(range.start, range.endInclusive))
            },
            shape = RoundedCornerShape(5.dp),
            color = Color(0xFF172E3A),
            border = BorderStroke(0.8.dp, Color(0xFF2E5266)),
            modifier = Modifier.size(width = 21.dp, height = 19.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text("+", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text(
            "${(value * 100f).roundToInt()}",
            color = Color(0xFF2DD4BF),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(26.dp),
            textAlign = TextAlign.End
        )
    }
}

@Composable
private fun SizeInputDialog(
    initialW: Float,
    initialH: Float,
    initialUnit: SizeUnit,
    onDismiss: () -> Unit,
    onApply: (Float, Float, SizeUnit) -> Unit
) {
    var unit by remember { mutableStateOf(initialUnit) }
    var wText by remember { mutableStateOf(String.format("%.2f", initialW).trimEnd('0').trimEnd('.')) }
    var hText by remember { mutableStateOf(String.format("%.2f", initialH).trimEnd('0').trimEnd('.')) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF13242E),
            border = BorderStroke(2.dp, Color(0xFF2DD4BF))
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Custom Width × Height", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                // Unit Selector
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SizeUnit.entries.forEach { u ->
                        val active = unit == u
                        Surface(
                            onClick = {
                                if (unit != u) {
                                    val wIn = (wText.toFloatOrNull() ?: initialW) * unit.toInches
                                    val hIn = (hText.toFloatOrNull() ?: initialH) * unit.toInches
                                    unit = u
                                    wText = String.format("%.2f", wIn / u.toInches).trimEnd('0').trimEnd('.')
                                    hText = String.format("%.2f", hIn / u.toInches).trimEnd('0').trimEnd('.')
                                }
                            },
                            shape = RoundedCornerShape(9.dp),
                            color = if (active) Color(0xFF2DD4BF) else Color(0xFF1C3544),
                            border = BorderStroke(1.dp, if (active) Color(0xFF99F6E4) else Color(0xFF335566)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 8.dp)) {
                                Text(u.label.uppercase(), color = if (active) Color(0xFF042F2E) else Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                            }
                        }
                    }
                }
                // High-contrast, clearly visible numeric boxes
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = wText,
                        onValueChange = { wText = it },
                        label = { Text("Width (${unit.label})", color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF2DD4BF),
                            unfocusedBorderColor = Color(0xFF64748B),
                            focusedContainerColor = Color(0xFF0A141A),
                            unfocusedContainerColor = Color(0xFF0A141A)
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = hText,
                        onValueChange = { hText = it },
                        label = { Text("Height (${unit.label})", color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF2DD4BF),
                            unfocusedBorderColor = Color(0xFF64748B),
                            focusedContainerColor = Color(0xFF0A141A),
                            unfocusedContainerColor = Color(0xFF0A141A)
                        ),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color(0xFF475569)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel", color = Color(0xFFCBD5E1), fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = {
                            val wv = wText.toFloatOrNull()?.takeIf { it > 0.1f } ?: initialW
                            val hv = hText.toFloatOrNull()?.takeIf { it > 0.1f } ?: initialH
                            onApply(wv, hv, unit)
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Set", fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomColorPickerDialog(
    title: String,
    initialColor: Int,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit
) {
    val startHsv = remember(initialColor) {
        FloatArray(3).also { AndroidColor.colorToHSV(initialColor, it) }
    }
    var hue by remember { mutableFloatStateOf(startHsv[0]) }
    var sat by remember { mutableFloatStateOf(startHsv[1]) }
    var value by remember { mutableFloatStateOf(startHsv[2]) }
    val pickedInt = remember(hue, sat, value) { AndroidColor.HSVToColor(floatArrayOf(hue, sat, value)) }
    var hexText by remember(pickedInt) { mutableStateOf(String.format("#%06X", 0xFFFFFF and pickedInt)) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF13242E),
            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(title, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(pickedInt))
                            .border(1.5.dp, Color.White, RoundedCornerShape(8.dp))
                    )
                }

                // Saturation / Value 2D pad
                val hueColor = Color(AndroidColor.HSVToColor(floatArrayOf(hue, 1f, 1f)))
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                sat = (down.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                value = 1f - (down.position.y / size.height.toFloat()).coerceIn(0f, 1f)
                                do {
                                    val e = awaitPointerEvent()
                                    val p = e.changes.firstOrNull { it.pressed } ?: break
                                    sat = (p.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                    value = 1f - (p.position.y / size.height.toFloat()).coerceIn(0f, 1f)
                                    p.consume()
                                } while (e.changes.any { it.pressed })
                            }
                        }
                ) {
                    drawRect(Brush.horizontalGradient(listOf(Color.White, hueColor)))
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                    val cx = sat * size.width
                    val cy = (1f - value) * size.height
                    drawCircle(Color.Black, 10.dp.toPx(), Offset(cx, cy), style = Stroke(3.dp.toPx()))
                    drawCircle(Color.White, 10.dp.toPx(), Offset(cx, cy), style = Stroke(1.8.dp.toPx()))
                }

                // Working Rainbow Hue Slider with visible draggable thumb
                val rainbow = remember {
                    listOf(
                        Color(0xFFFF0000), Color(0xFFFFFF00), Color(0xFF00FF00),
                        Color(0xFF00FFFF), Color(0xFF0000FF), Color(0xFFFF00FF), Color(0xFFFF0000)
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(16.dp)
                            .clip(RoundedCornerShape(8.dp))
                    ) {
                        drawRect(Brush.horizontalGradient(rainbow))
                    }
                    Slider(
                        value = hue,
                        onValueChange = { hue = it },
                        valueRange = 0f..360f,
                        modifier = Modifier.fillMaxWidth(),
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = Color.Transparent,
                            inactiveTrackColor = Color.Transparent
                        )
                    )
                }

                // Hex Color Input Box
                OutlinedTextField(
                    value = hexText,
                    onValueChange = { input ->
                        hexText = input.uppercase().take(7)
                        if (hexText.length == 7 && hexText.startsWith("#")) {
                            try {
                                val parsed = AndroidColor.parseColor(hexText)
                                val hsv = FloatArray(3)
                                AndroidColor.colorToHSV(parsed, hsv)
                                hue = hsv[0]; sat = hsv[1]; value = hsv[2]
                            } catch (_: Exception) {}
                        }
                    },
                    label = { Text("Hex Code", color = Color(0xFF2DD4BF)) },
                    singleLine = true,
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

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                        Text("Cancel", color = Color(0xFFCBD5E1))
                    }
                    Button(
                        onClick = { onPick(pickedInt) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White)
                    ) {
                        Text("Apply", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
