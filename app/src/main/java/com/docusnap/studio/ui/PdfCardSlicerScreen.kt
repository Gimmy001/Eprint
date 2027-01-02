package com.docusnap.studio.ui

import android.graphics.Bitmap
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.docusnap.studio.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun PdfCardSlicerScreen(
    cardType: SlicerCardType,
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var sourceFile by remember { mutableStateOf<File?>(null) }
    var unlockedFile by remember { mutableStateOf<File?>(null) }
    var pageBmp by remember { mutableStateOf<Bitmap?>(null) }
    var pageCount by remember { mutableIntStateOf(1) }
    var pageIndex by remember { mutableIntStateOf(0) }

    var frontCorners by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var backCorners by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var activeSide by remember { mutableIntStateOf(0) } // 0 = Front, 1 = Back
    var activeCorner by remember { mutableIntStateOf(-1) }
    var crosshairQuadLoupe by remember { mutableStateOf(true) }

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var lastViewW by remember { mutableFloatStateOf(0f) }
    var lastViewH by remember { mutableFloatStateOf(0f) }
    var selectedDpi by remember { mutableIntStateOf(300) }

    fun zoomTowardActiveCard(targetZoom: Float) {
        val bmp = pageBmp ?: return
        val newZ = targetZoom.coerceIn(1f, 8f)
        if (newZ <= 1.01f) {
            zoom = 1f
            pan = Offset.Zero
            return
        }
        val activeList = if (activeSide == 0) frontCorners else backCorners
        if (activeList.size == 4 && lastViewW > 0f && lastViewH > 0f) {
            val cx = activeList.map { it.x }.average().toFloat()
            val cy = activeList.map { it.y }.average().toFloat()
            val newS = minOf(lastViewW / bmp.width, lastViewH / bmp.height) * 0.94f * newZ
            val newPan = Offset(
                (bmp.width * 0.5f - cx) * newS,
                (bmp.height * 0.5f - cy) * newS
            )
            zoom = newZ
            pan = newPan
        } else {
            zoom = newZ
        }
    }

    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }

    var showPasswordDialog by remember { mutableStateOf(false) }
    var passwordError by remember { mutableStateOf<String?>(null) }

    // Hand-off to StudioScreen once Front & Back are sliced
    var slicedCards by remember { mutableStateOf<List<Bitmap?>?>(null) }

    val readyPrint = slicedCards
    if (readyPrint != null) {
        val editable = remember(readyPrint) { mutableStateListOf<Bitmap?>(readyPrint[0], readyPrint[1]) }
        StudioScreen(
            cards = editable,
            onPick = { slicedCards = null },
            onScan = { slicedCards = null },
            onBack = { slicedCards = null },
            title = cardType.printTitle,
            initialDpi = selectedDpi
        )
        return
    }

    fun applyLoadedPage(page: RenderedPdfPage) {
        pageBmp = page.bitmap
        pageCount = page.pageCount
        pageIndex = page.pageIndex
        unlockedFile = page.unlockedFile
        val (f, b) = PdfCardSlicerEngine.detectCardQuads(page.bitmap, cardType)
        frontCorners = f
        backCorners = b
        activeSide = 0
        zoom = 1f
        pan = Offset.Zero
    }

    fun loadPdf(file: File, targetPage: Int, password: String?) {
        isBusy = true
        busyLabel = if (password.isNullOrEmpty()) "Opening PDF..." else "Unlocking PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val res = PdfCardSlicerEngine.openAndRenderPage(ctx, file, targetPage, password, 3508)
                withContext(Dispatchers.Main) {
                    applyLoadedPage(res)
                    showPasswordDialog = false
                    passwordError = null
                    isBusy = false
                }
            } catch (_: PdfPasswordRequiredException) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    passwordError = null
                    showPasswordDialog = true
                }
            } catch (_: PdfWrongPasswordException) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    passwordError = EprintLang.t("Wrong password — please check and try again.", "गलत पासवर्ड — फिर से जाँचकर प्रयास करें।")
                    showPasswordDialog = true
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("PDF too large for memory", "PDF मेमोरी के लिए बहुत बड़ी है"))
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError(EprintLang.t("Cannot open PDF", "PDF खुल नहीं सकी"))
                }
            }
        }
    }

    fun switchPage(newIdx: Int) {
        val f = unlockedFile ?: return
        if (newIdx !in 0 until pageCount) return
        isBusy = true
        busyLabel = "Loading page ${newIdx + 1}..."
        scope.launch(Dispatchers.IO) {
            try {
                val res = PdfCardSlicerEngine.renderUnlockedPage(f, newIdx, 3508)
                withContext(Dispatchers.Main) {
                    applyLoadedPage(res)
                    isBusy = false
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) {
                    EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है"))
                    isBusy = false
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    EprintNotifier.notifyError(EprintLang.t("Cannot load page", "पेज लोड नहीं हुआ"))
                    isBusy = false
                }
            }
        }
    }

    fun isAxisAlignedRect(c: List<Offset>): Boolean {
        if (c.size != 4) return false
        val tol = 5f
        return kotlin.math.abs(c[0].y - c[1].y) <= tol &&
            kotlin.math.abs(c[3].y - c[2].y) <= tol &&
            kotlin.math.abs(c[0].x - c[3].x) <= tol &&
            kotlin.math.abs(c[1].x - c[2].x) <= tol
    }

    fun sliceToPrintSheet() {
        val bmp = pageBmp ?: return
        if (frontCorners.size != 4 || backCorners.size != 4) return
        if (!isConvex(frontCorners) || !isConvex(backCorners)) {
            EprintNotifier.notifyError("Invalid corners")
            return
        }
        isBusy = true
        busyLabel = "Rendering Ultra-HD cards ($selectedDpi DPI)..."
        val fc = frontCorners
        val bc = backCorners
        val d = selectedDpi
        val pdfFile = unlockedFile
        val pIdx = pageIndex
        val pw = bmp.width
        val ph = bmp.height
        scope.launch(Dispatchers.Default) {
            val fWarped = (if (pdfFile != null && isAxisAlignedRect(fc)) {
                PdfCardSlicerEngine.sliceCardFromPdfVector(pdfFile, pIdx, pw, ph, fc, d)
            } else null) ?: PdfCardSlicerEngine.prepareCardForDpi(warp(bmp, fc, null), d, false)

            val bWarped = (if (pdfFile != null && isAxisAlignedRect(bc)) {
                PdfCardSlicerEngine.sliceCardFromPdfVector(pdfFile, pIdx, pw, ph, bc, d)
            } else null) ?: PdfCardSlicerEngine.prepareCardForDpi(warp(bmp, bc, null), d, false)

            withContext(Dispatchers.Main) {
                slicedCards = listOf(fWarped, bWarped)
                isBusy = false
            }
        }
    }

    val pdfPicker = rememberLauncherForActivityResult(OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            isBusy = true
            busyLabel = "Reading PDF..."
            scope.launch(Dispatchers.IO) {
                try {
                    val temp = PdfCardSlicerEngine.copyUriToTempPdf(ctx, uri, cardType.id)
                    withContext(Dispatchers.Main) {
                        val prevSrc = sourceFile
                        if (prevSrc != null && prevSrc != temp) try { prevSrc.delete() } catch (_: Exception) {}
                        sourceFile = temp
                        loadPdf(temp, cardType.defaultPageIndex, null)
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
                        EprintNotifier.notifyError(EprintLang.t("Cannot open PDF", "PDF खुल नहीं सकी"))
                    }
                }
            }
        }
    }

    val imgPicker = rememberLauncherForActivityResult(PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            isBusy = true
            busyLabel = "Loading image..."
            scope.launch(Dispatchers.IO) {
                try {
                    val bmp = loadBitmap(ctx, uri, 2600)
                    withContext(Dispatchers.Main) {
                        try { sourceFile?.delete() } catch (_: Exception) {}
                        try { unlockedFile?.delete() } catch (_: Exception) {}
                        sourceFile = null
                        unlockedFile = null
                        pageBmp = bmp
                        pageCount = 1
                        pageIndex = 0
                        val (f, b) = PdfCardSlicerEngine.detectCardQuads(bmp, cardType)
                        frontCorners = f
                        backCorners = b
                        activeSide = 0
                        zoom = 1f
                        pan = Offset.Zero
                        isBusy = false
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
                        EprintNotifier.notifyError(EprintLang.t("Cannot open image", "फ़ोटो खुल नहीं सकी"))
                    }
                }
            }
        }
    }

    BackHandler(onBack = onBack)

    val accentColor = when (cardType) {
        SlicerCardType.AADHAAR -> Color(0xFF0891B2)
        SlicerCardType.PAN -> Color(0xFF0284C7)
        SlicerCardType.VOTER -> Color(0xFF0F766E)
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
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

            if (pageBmp == null) {
                val localizedTitle = when (cardType) {
                    SlicerCardType.AADHAAR -> EprintLang.t("e-Aadhaar Slicer", "ई-आधार स्लाइसर")
                    SlicerCardType.PAN -> EprintLang.t("e-PAN Card Slicer", "ई-पैन कार्ड स्लाइसर")
                    SlicerCardType.VOTER -> EprintLang.t("e-Voter Slicer", "ई-वोटर स्लाइसर")
                }
                Text(localizedTitle, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
            } else {
                // Front / Back switch pills
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(0 to "Front", 1 to "Back").forEach { (idx, lbl) ->
                        val active = activeSide == idx
                        val col = if (idx == 0) Color(0xFF0F766E) else Color(0xFF0284C7)
                        Surface(
                            onClick = { activeSide = idx },
                            shape = RoundedCornerShape(9.dp),
                            color = if (active) col else Color(0xFF142631),
                            border = BorderStroke(1.2.dp, if (active) Color(0xFF5EEAD4) else Color(0xFF254454)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 7.dp)) {
                                Text(lbl, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Loupe Mode Toggle: + Corner Crosshair Lines vs Classic Round-Corner Lens
                Surface(
                    onClick = {
                        crosshairQuadLoupe = !crosshairQuadLoupe
                        EprintNotifier.notifyInfo(if (crosshairQuadLoupe) "Lens: + Lines" else "Lens: Round")
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = if (crosshairQuadLoupe) Color(0xFF0F766E) else Color(0xFF142631),
                    border = BorderStroke(1.dp, if (crosshairQuadLoupe) Color(0xFF2DD4BF) else Color(0xFF254454))
                ) {
                    Box(Modifier.padding(8.dp)) {
                        Icon(
                            if (crosshairQuadLoupe) Icons.Default.Add else Icons.Default.CropFree,
                            contentDescription = "Switch lens guide",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Slice -> Print Sheet
                Button(
                    onClick = { sliceToPrintSheet() },
                    enabled = !isBusy,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 7.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    Text("Done", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Spacer(Modifier.width(3.dp))
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(15.dp))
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
            val bmp = pageBmp
            if (bmp == null) {
                val localizedTitle = when (cardType) {
                    SlicerCardType.AADHAAR -> EprintLang.t("e-Aadhaar Slicer", "ई-आधार स्लाइसर")
                    SlicerCardType.PAN -> EprintLang.t("e-PAN Card Slicer", "ई-पैन कार्ड स्लाइसर")
                    SlicerCardType.VOTER -> EprintLang.t("e-Voter Slicer", "ई-वोटर स्लाइसर")
                }
                val localizedDesc = when (cardType) {
                    SlicerCardType.AADHAAR -> EprintLang.t(
                        "Auto-snap bottom Front & Back cards from UIDAI e-Aadhaar PDF (unlocks password too).",
                        "UIDAI ई-आधार PDF से नीचे के फ्रंट व बैक कार्ड ऑटो-कट करें (पासवर्ड अनलॉक सहित)।"
                    )
                    SlicerCardType.PAN -> EprintLang.t(
                        "Auto-snap cut-out Front & Back PAN cards from NSDL / UTIITSL e-PAN PDF.",
                        "NSDL / UTIITSL e-PAN PDF से फ्रंट व बैक PAN कार्ड ऑटो-कट करें।"
                    )
                    SlicerCardType.VOTER -> EprintLang.t(
                        "Auto-snap upper Front & Back EPIC cards from e-Voter PDF with crisp corners.",
                        "ई-वोटर PDF से फ्रंट व बैक EPIC कार्ड साफ़ किनारों के साथ ऑटो-कट करें।"
                    )
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(28.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .background(accentColor, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            when (cardType) {
                                SlicerCardType.AADHAAR -> Icons.Default.ContentCut
                                SlicerCardType.PAN -> Icons.Default.CreditCard
                                SlicerCardType.VOTER -> Icons.Default.HowToVote
                            },
                            null,
                            tint = Color.White,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                    Text(localizedTitle, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        localizedDesc,
                        color = Color(0xFF94A3B8),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 14.dp)
                        ) {
                            Icon(Icons.Default.PictureAsPdf, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(EprintLang.t("Select PDF", "PDF चुनें"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                        OutlinedButton(
                            onClick = { imgPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF2DD4BF)),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(EprintLang.t("Image", "फ़ोटो"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                    }
                }
            } else {
                val image = remember(bmp) { bmp.asImageBitmap() }
                fun transform(w: Float, h: Float): Pair<Float, Offset> {
                    val s = minOf(w / bmp.width, h / bmp.height) * 0.94f * zoom
                    return s to Offset((w - bmp.width * s) / 2f, (h - bmp.height * s) / 2f) + pan
                }

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .pointerInput(bmp) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val vw = size.width.toFloat()
                                val vh = size.height.toFloat()
                                val (s0, o0) = transform(vw, vh)
                                val activeList = if (activeSide == 0) frontCorners else backCorners
                                val otherList = if (activeSide == 0) backCorners else frontCorners

                                if (activeList.size == 4) {
                                    val nearIdx = (0..3).minBy { (o0 + activeList[it] * s0 - down.position).getDistance() }
                                    val nearDist = (o0 + activeList[nearIdx] * s0 - down.position).getDistance()
                                    if (nearDist < 38.dp.toPx()) {
                                        activeCorner = nearIdx
                                    } else {
                                        val otherNear = if (otherList.size == 4) {
                                            (0..3).minBy { (o0 + otherList[it] * s0 - down.position).getDistance() }
                                        } else -1
                                        val otherDist = if (otherNear >= 0) {
                                            (o0 + otherList[otherNear] * s0 - down.position).getDistance()
                                        } else Float.MAX_VALUE
                                        if (otherNear >= 0 && otherDist < 30.dp.toPx()) {
                                            activeSide = if (activeSide == 0) 1 else 0
                                            activeCorner = otherNear
                                        } else {
                                            activeCorner = -1
                                        }
                                    }
                                }

                                var didPinch = false
                                do {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.size >= 2) {
                                        didPinch = true
                                        activeCorner = -1
                                        val z = event.calculateZoom()
                                        val p = event.calculatePan()
                                        val oldZ = zoom
                                        val newZ = (zoom * z).coerceIn(1f, 8f)
                                        val cent = event.calculateCentroid(useCurrent = true)
                                        val adj = (cent - Offset(vw / 2f, vh / 2f) - pan) * (1f - newZ / oldZ)
                                        zoom = newZ
                                        if (newZ <= 1.01f) {
                                            zoom = 1f
                                            pan = Offset.Zero
                                        } else {
                                            val maxX = (bmp.width * minOf(vw / bmp.width, vh / bmp.height) * 0.94f * newZ) * 0.65f + vw * 0.35f
                                            val maxY = (bmp.height * minOf(vw / bmp.width, vh / bmp.height) * 0.94f * newZ) * 0.65f + vh * 0.35f
                                            pan = Offset(
                                                (pan.x + p.x + adj.x).coerceIn(-maxX, maxX),
                                                (pan.y + p.y + adj.y).coerceIn(-maxY, maxY)
                                            )
                                        }
                                        event.changes.forEach { it.consume() }
                                    } else if (pressed.size == 1 && !didPinch) {
                                        val ch = pressed.first()
                                        val d = ch.position - ch.previousPosition
                                        val (s, _) = transform(vw, vh)
                                        val cIdx = activeCorner
                                        if (cIdx < 0) {
                                            val maxX = (bmp.width * s) * 0.65f + vw * 0.35f
                                            val maxY = (bmp.height * s) * 0.65f + vh * 0.35f
                                            pan = Offset(
                                                (pan.x + d.x).coerceIn(-maxX, maxX),
                                                (pan.y + d.y).coerceIn(-maxY, maxY)
                                            )
                                        } else {
                                            val curList = if (activeSide == 0) frontCorners else backCorners
                                            val updated = curList.toMutableList().also {
                                                val np = it[cIdx] + d / s
                                                it[cIdx] = Offset(
                                                    np.x.coerceIn(0f, bmp.width.toFloat()),
                                                    np.y.coerceIn(0f, bmp.height.toFloat())
                                                )
                                            }
                                            if (activeSide == 0) frontCorners = updated else backCorners = updated
                                        }
                                        ch.consume()
                                    }
                                } while (event.changes.any { it.pressed })
                                activeCorner = -1
                            }
                        }
                ) {
                    lastViewW = size.width
                    lastViewH = size.height
                    val (s, o) = transform(size.width, size.height)
                    withTransform({ translate(o.x, o.y); scale(s, s, Offset.Zero) }) {
                        drawImage(image, filterQuality = if (zoom > 1.3f) FilterQuality.Medium else FilterQuality.Low)
                    }

                    // Draw inactive quad first, then active quad on top in crisp Teal (#0F766E)
                    listOf(1 - activeSide, activeSide).forEach { sideIdx ->
                        val corners = if (sideIdx == 0) frontCorners else backCorners
                        if (corners.size != 4) return@forEach
                        val isActive = sideIdx == activeSide
                        val pts = corners.map { o + it * s }
                        val quad = Path().apply {
                            moveTo(pts[0].x, pts[0].y)
                            pts.drop(1).forEach { lineTo(it.x, it.y) }
                            close()
                        }
                        val col = when {
                            !isConvex(corners) -> Color.Red
                            sideIdx == 0 -> Color(0xFF0F766E)
                            else -> Color(0xFF0284C7)
                        }
                        drawPath(quad, col.copy(alpha = if (isActive) 0.14f else 0.06f))
                        drawPath(quad, Color.White.copy(alpha = if (isActive) 0.85f else 0.45f), style = Stroke(if (isActive) 3.6.dp.toPx() else 2.dp.toPx()))
                        drawPath(quad, col, style = Stroke(if (isActive) 2.2.dp.toPx() else 1.5.dp.toPx()))
                        if (isActive) {
                            pts.forEach {
                                drawCircle(Color.White, 11.dp.toPx(), it)
                                drawCircle(col, 8.dp.toPx(), it)
                            }
                        } else {
                            pts.forEach {
                                drawCircle(Color.White.copy(alpha = 0.7f), 6.dp.toPx(), it)
                                drawCircle(col.copy(alpha = 0.8f), 4.dp.toPx(), it)
                            }
                        }
                    }

                    // 3x Circular Magnifier Loupe (+ Corner Lines mode vs Classic Round Corner mode)
                    if (activeCorner >= 0) {
                        val corners = if (activeSide == 0) frontCorners else backCorners
                        if (corners.size == 4) {
                            val c = corners[activeCorner]
                            val pt = o + c * s
                            val r = 60.dp.toPx()
                            val gap = Offset(0f, 120.dp.toPx())
                            var at = pt - gap
                            if (at.y < r) at = pt + gap
                            at = Offset(at.x.coerceIn(r, maxOf(r, size.width - r)), at.y)
                            val lineCol = if (isConvex(corners)) {
                                if (activeSide == 0) Color(0xFF0F766E) else Color(0xFF0284C7)
                            } else Color.Red

                            clipPath(Path().apply { addOval(Rect(at, r)) }) {
                                drawRect(Color.Black)
                                withTransform({
                                    translate(at.x - c.x * s * 3f, at.y - c.y * s * 3f)
                                    scale(s * 3f, s * 3f, Offset.Zero)
                                }) {
                                    drawImage(image, filterQuality = FilterQuality.Low)
                                    if (crosshairQuadLoupe) {
                                        val zQuad = Path().apply {
                                            moveTo(corners[0].x, corners[0].y)
                                            corners.drop(1).forEach { lineTo(it.x, it.y) }
                                            close()
                                        }
                                        drawPath(zQuad, Color.White, style = Stroke(3.2.dp.toPx() / (s * 3f)))
                                        drawPath(zQuad, lineCol, style = Stroke(1.8.dp.toPx() / (s * 3f)))
                                    }
                                }
                                if (crosshairQuadLoupe) {
                                    drawLine(Color(0xCC2DD4BF), Offset(at.x - r, at.y), Offset(at.x + r, at.y), 1.dp.toPx())
                                    drawLine(Color(0xCC2DD4BF), Offset(at.x, at.y - r), Offset(at.x, at.y + r), 1.dp.toPx())
                                }
                            }
                            drawCircle(Color.White, r, at, style = Stroke(3.dp.toPx()))
                            if (!crosshairQuadLoupe) {
                                val x = Offset(16.dp.toPx(), 0f); val y = Offset(0f, 16.dp.toPx())
                                drawLine(Color.Red, at - x, at + x, 1.2.dp.toPx())
                                drawLine(Color.Red, at - y, at + y, 1.2.dp.toPx())
                            }
                        }
                    }
                }
            }

            if (isBusy) {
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
                        Text(busyLabel, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // ============================================================
        // BOTTOM BAR (Zoom, Auto Snap, Page Switch & 300-1200 DPI)
        // ============================================================
        if (pageBmp != null) {
            Surface(color = Color(0xFF101F27), border = BorderStroke(1.dp, Color(0xFF1E3745))) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Zoom Out / Reset / In (centers right on the active Front/Back card!)
                        SmallSlicerBtn(Icons.Default.ZoomOut, null) {
                            zoomTowardActiveCard(zoom / 1.35f)
                        }
                        SmallSlicerBtn(null, "${(zoom * 100).toInt()}%") { zoom = 1f; pan = Offset.Zero }
                        SmallSlicerBtn(Icons.Default.ZoomIn, null) {
                            zoomTowardActiveCard(zoom * 1.35f)
                        }

                        Spacer(Modifier.weight(1f))

                        if (pageCount > 1) {
                            SmallSlicerBtn(Icons.Default.ChevronLeft, null) { switchPage(pageIndex - 1) }
                            Text("${pageIndex + 1}/$pageCount", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            SmallSlicerBtn(Icons.Default.ChevronRight, null) { switchPage(pageIndex + 1) }
                        }

                        // Auto Snap re-run
                        Surface(
                            onClick = {
                                val bmp = pageBmp ?: return@Surface
                                val (f, b) = PdfCardSlicerEngine.detectCardQuads(bmp, cardType)
                                frontCorners = f; backCorners = b
                                EprintNotifier.notifyInfo("Front & Back snapped")
                            },
                            shape = RoundedCornerShape(9.dp),
                            color = Color(0xFF0F766E),
                            border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Default.AutoFixHigh, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                Text("Auto", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        // New File
                        SmallSlicerBtn(Icons.Default.FolderOpen, null) {
                            pdfPicker.launch(arrayOf("application/pdf"))
                        }
                    }

                    // DPI Selector (300 | 600 | 900 | 1200) before Print Sheet
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("DPI", color = Color(0xFFCBD5E1), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        listOf(300, 600, 900, 1200).forEach { d ->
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
                }
            }
        }
    }

    // PDF Unlock Password Dialog
    if (showPasswordDialog) {
        var pwd by remember { mutableStateOf("") }
        var showPwd by remember { mutableStateOf(false) }
        Dialog(onDismissRequest = { showPasswordDialog = false }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF13242E),
                border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.LockOpen, null, tint = Color(0xFF2DD4BF))
                        Text("Unlock Protected PDF", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    }
                    Text(cardType.passwordHint, color = Color(0xFF94A3B8), fontSize = 11.5.sp)
                    OutlinedTextField(
                        value = pwd,
                        onValueChange = { pwd = it; passwordError = null },
                        label = { Text("PDF Password", color = Color(0xFF2DD4BF)) },
                        singleLine = true,
                        visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPwd = !showPwd }) {
                                Icon(
                                    if (showPwd) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    null,
                                    tint = Color(0xFFCBD5E1)
                                )
                            }
                        },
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
                    passwordError?.let {
                        Text(it, color = Color(0xFFFCA5A5), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                if (unlockedFile == null) {
                                    try { sourceFile?.delete() } catch (_: Exception) {}
                                    sourceFile = null
                                }
                                showPasswordDialog = false
                                passwordError = null
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(EprintLang.t("Cancel", "रद्द करें"), color = Color(0xFFCBD5E1))
                        }
                        Button(
                            onClick = {
                                val f = sourceFile ?: return@Button
                                if (pwd.isBlank()) {
                                    passwordError = "Please enter the password."
                                } else {
                                    loadPdf(f, cardType.defaultPageIndex, pwd.trim())
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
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

@Composable
private fun SmallSlicerBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    label: String?,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(9.dp),
        color = Color(0xFF152A35),
        border = BorderStroke(1.dp, Color(0xFF284656))
    ) {
        Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
            if (icon != null) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(16.dp))
            } else if (label != null) {
                Text(label, color = Color(0xFF2DD4BF), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
