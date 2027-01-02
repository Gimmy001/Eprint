package com.docusnap.studio.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.docusnap.studio.core.LiveScanOutcome
import com.docusnap.studio.core.MakeBarcodeFormat
import com.docusnap.studio.core.ParsedCodeResult
import com.docusnap.studio.core.QrBarcodeEngine
import com.docusnap.studio.core.QrCodeKind
import com.docusnap.studio.core.QrEcLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class QrMakeInputType(val labelEn: String, val labelHi: String) {
    TEXT("Text", "टेक्स्ट"),
    URL("URL", "लिंक"),
    UPI("UPI", "UPI"),
    WIFI("Wi-Fi", "Wi-Fi"),
    PHONE("Phone", "फ़ोन"),
    EMAIL("Email", "ईमेल")
}

private val codeFgSwatches = listOf(
    AndroidColor.BLACK,
    AndroidColor.rgb(15, 118, 110),   // Eprint Teal
    AndroidColor.rgb(30, 58, 138),    // Deep Blue
    AndroidColor.rgb(109, 40, 217),   // Royal Violet
    AndroidColor.rgb(153, 27, 27),    // Dark Red
    AndroidColor.rgb(20, 83, 45)      // Forest Green
)

private val codeBgSwatches = listOf(
    AndroidColor.WHITE,
    AndroidColor.rgb(240, 253, 250),  // Mint Tint
    AndroidColor.rgb(254, 249, 195),  // Soft Cream
    AndroidColor.rgb(239, 246, 255),  // Sky Tint
    AndroidColor.rgb(248, 250, 252)   // Paper Grey
)

@Composable
fun QrStudioScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var topTab by remember { mutableIntStateOf(0) } // 0 = Scan, 1 = Create
    var createSubTab by remember { mutableIntStateOf(0) } // 0 = QR Maker, 1 = Barcode Maker
    var galleryQrOnly by remember { mutableStateOf(true) }
    var isBusy by remember { mutableStateOf(false) }

    var activeResult by remember { mutableStateOf<ParsedCodeResult?>(null) }
    var history by remember { mutableStateOf(QrBarcodeEngine.loadHistory(ctx)) }
    var showHistory by remember { mutableStateOf(false) }
    var lastScanQrMode by remember { mutableStateOf(true) }

    // QR Maker state
    var qrInputType by remember { mutableStateOf(QrMakeInputType.TEXT) }
    var qrText by remember { mutableStateOf("") }
    var qrUrl by remember { mutableStateOf("https://") }
    var upiId by remember { mutableStateOf("") }
    var upiName by remember { mutableStateOf("") }
    var upiAmount by remember { mutableStateOf("") }
    var upiNote by remember { mutableStateOf("") }
    var wifiSsid by remember { mutableStateOf("") }
    var wifiPass by remember { mutableStateOf("") }
    var wifiSec by remember { mutableStateOf("WPA") }
    var qrPhone by remember { mutableStateOf("") }
    var qrEmail by remember { mutableStateOf("") }
    var qrEcLevel by remember { mutableStateOf(QrEcLevel.M) }
    var qrExportSize by remember { mutableIntStateOf(1024) }
    var qrFgColor by remember { mutableIntStateOf(AndroidColor.BLACK) }
    var qrBgColor by remember { mutableIntStateOf(AndroidColor.WHITE) }
    var qrPreviewBmp by remember { mutableStateOf<Bitmap?>(null) }

    // Barcode Maker state
    var bcFormat by remember { mutableStateOf(MakeBarcodeFormat.CODE_128) }
    var bcInput by remember { mutableStateOf("") }
    var bcShowText by remember { mutableStateOf(true) }
    var bcHeightIdx by remember { mutableIntStateOf(1) } // 0=260, 1=360, 2=480
    var bcFgColor by remember { mutableIntStateOf(AndroidColor.BLACK) }
    var bcBgColor by remember { mutableIntStateOf(AndroidColor.WHITE) }
    var bcPreviewBmp by remember { mutableStateOf<Bitmap?>(null) }
    var bcNormalized by remember { mutableStateOf<String?>(null) }
    var bcError by remember { mutableStateOf<String?>(null) }

    fun copyText(label: String, text: String) {
        try {
            val cb = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cb?.setPrimaryClip(ClipData.newPlainText(label, text))
            EprintHaptics.tick(view)
            EprintNotifier.notifyInfo(EprintLang.t("Copied", "कॉपी हो गया"))
        } catch (_: Exception) {
            EprintNotifier.notifyError(EprintLang.t("Copy failed", "कॉपी नहीं हुआ"))
        }
    }

    fun recordResult(res: ParsedCodeResult) {
        activeResult = res
        history = QrBarcodeEngine.saveHistoryItem(ctx, res)
        EprintHaptics.confirm(view)
    }

    fun triggerLiveScan(qrOnly: Boolean) {
        lastScanQrMode = qrOnly
        QrBarcodeEngine.startLiveScan(ctx, qrOnly) { outcome ->
            when (outcome) {
                is LiveScanOutcome.Found -> recordResult(outcome.result)
                LiveScanOutcome.Canceled -> Unit
                is LiveScanOutcome.Failed -> {
                    EprintNotifier.notifyError(
                        EprintLang.t("Scanner unavailable", "स्कैनर उपलब्ध नहीं")
                    )
                }
            }
        }
    }

    val galleryPicker = rememberLauncherForActivityResult(PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            val isQrFilter = galleryQrOnly
            isBusy = true
            scope.launch(Dispatchers.IO) {
                try {
                    val found = QrBarcodeEngine.scanGalleryUri(ctx, uri, isQrFilter)
                    withContext(Dispatchers.Main) {
                        isBusy = false
                        if (found != null) {
                            recordResult(found)
                        } else {
                            EprintNotifier.notifyError(
                                if (isQrFilter) EprintLang.t("No QR found", "कोई QR नहीं मिला")
                                else EprintLang.t("No barcode found", "कोई बारकोड नहीं मिला")
                            )
                        }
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
                        EprintNotifier.notifyError(EprintLang.t("Cannot scan image", "फ़ोटो स्कैन नहीं हुई"))
                    }
                }
            }
        }
    }

    // Build real QR payload string from user inputs
    val qrPayload = remember(
        qrInputType, qrText, qrUrl, upiId, upiName, upiAmount, upiNote,
        wifiSsid, wifiPass, wifiSec, qrPhone, qrEmail
    ) {
        when (qrInputType) {
            QrMakeInputType.TEXT -> qrText.trim()
            QrMakeInputType.URL -> {
                val u = qrUrl.trim()
                if (u.isEmpty() || u == "https://" || u == "http://") "" else u
            }
            QrMakeInputType.UPI -> {
                val pa = upiId.trim()
                if (pa.isEmpty() || !pa.contains("@")) "" else {
                    val sb = StringBuilder("upi://pay?pa=${Uri.encode(pa)}")
                    if (upiName.trim().isNotEmpty()) sb.append("&pn=${Uri.encode(upiName.trim())}")
                    val am = upiAmount.trim()
                    if (am.isNotEmpty() && am.toDoubleOrNull() != null) sb.append("&am=${Uri.encode(am)}")
                    sb.append("&cu=INR")
                    if (upiNote.trim().isNotEmpty()) sb.append("&tn=${Uri.encode(upiNote.trim())}")
                    sb.toString()
                }
            }
            QrMakeInputType.WIFI -> {
                val s = wifiSsid.trim()
                if (s.isEmpty()) "" else {
                    val escS = s.replace("\\", "\\\\").replace(";", "\\;").replace(":", "\\:")
                    val escP = wifiPass.replace("\\", "\\\\").replace(";", "\\;").replace(":", "\\:")
                    val pPart = if (wifiSec == "nopass") "" else "P:$escP;"
                    "WIFI:T:$wifiSec;S:$escS;$pPart;"
                }
            }
            QrMakeInputType.PHONE -> {
                val ph = qrPhone.trim()
                if (ph.isEmpty()) "" else "tel:$ph"
            }
            QrMakeInputType.EMAIL -> {
                val em = qrEmail.trim()
                if (em.isEmpty() || !em.contains("@")) "" else "mailto:$em"
            }
        }
    }

    // Live QR generation
    LaunchedEffect(qrPayload, qrFgColor, qrBgColor, qrEcLevel, qrExportSize, topTab, createSubTab) {
        if (topTab != 1 || createSubTab != 0) return@LaunchedEffect
        if (qrPayload.isEmpty()) {
            qrPreviewBmp = null
            return@LaunchedEffect
        }
        delay(90L)
        val gen = withContext(Dispatchers.Default) {
            try {
                QrBarcodeEngine.generateQrBitmap(
                    content = qrPayload,
                    sizePx = qrExportSize,
                    fgColor = qrFgColor,
                    bgColor = qrBgColor,
                    ecLevel = qrEcLevel
                )
            } catch (_: OutOfMemoryError) {
                System.gc()
                null
            } catch (_: Exception) {
                null
            }
        }
        qrPreviewBmp = gen
    }

    // Live Barcode generation
    LaunchedEffect(bcInput, bcFormat, bcShowText, bcHeightIdx, bcFgColor, bcBgColor, topTab, createSubTab) {
        if (topTab != 1 || createSubTab != 1) return@LaunchedEffect
        if (bcInput.isBlank()) {
            bcNormalized = null
            bcError = null
            bcPreviewBmp = null
            return@LaunchedEffect
        }
        delay(90L)
        val (norm, err) = QrBarcodeEngine.normalizeBarcodeInput(bcInput, bcFormat)
        bcNormalized = norm
        bcError = err
        if (norm == null) {
            bcPreviewBmp = null
            return@LaunchedEffect
        }
        val barH = when (bcHeightIdx) {
            0 -> 260
            2 -> 480
            else -> 360
        }
        val gen = withContext(Dispatchers.Default) {
            try {
                QrBarcodeEngine.generateBarcodeBitmap(
                    normalizedData = norm,
                    format = bcFormat,
                    targetWidthPx = 1200,
                    barHeightPx = barH,
                    fgColor = bcFgColor,
                    bgColor = bcBgColor,
                    showText = bcShowText
                )
            } catch (_: OutOfMemoryError) {
                System.gc()
                null
            } catch (_: Exception) {
                null
            }
        }
        bcPreviewBmp = gen
    }

    fun saveGenerated(bmp: Bitmap?, isQr: Boolean) {
        if (bmp == null) {
            EprintNotifier.notifyError(EprintLang.t("Enter valid data first", "पहले सही जानकारी डालें"))
            return
        }
        isBusy = true
        val base = if (isQr) "QR_${qrInputType.labelEn}" else "Barcode_${bcFormat.label.replace(' ', '_')}"
        val outName = PdfToolHelper.buildCleanOutputName(base, "HD", "png", fallbackBase = "Code")
        scope.launch(Dispatchers.IO) {
            try {
                val uri = QrBarcodeEngine.saveBitmapToGallery(ctx, bmp, outName, asPng = true)
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintNotifier.notifyImageSaved(savedUri = uri, mime = "image/png")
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

    fun shareGenerated(bmp: Bitmap?, isQr: Boolean) {
        if (bmp == null) return
        isBusy = true
        scope.launch(Dispatchers.IO) {
            try {
                val name = if (isQr) "Eprint_QR_${System.nanoTime()}.png" else "Eprint_Barcode_${System.nanoTime()}.png"
                val out = File(ctx.cacheDir, name)
                out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, out, "image/png", EprintLang.t("Share Code", "कोड शेयर करें"))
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // ==================== TOP BAR ====================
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
                    EprintLang.t("QR & Barcode Studio", "QR व बारकोड स्टूडियो"),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    EprintLang.t("Google Scanner • No camera permission", "गूगल स्कैनर • बिना कैमरा परमिशन"),
                    color = Color(0xFF2DD4BF),
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                onClick = { showHistory = true; EprintHaptics.tick(view) },
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF142631),
                border = BorderStroke(1.dp, Color(0xFF2DD4BF).copy(alpha = 0.55f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Default.History, "History", tint = Color(0xFF2DD4BF), modifier = Modifier.size(16.dp))
                    if (history.isNotEmpty()) {
                        Text("${history.size}", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // ==================== TOP MODE SWITCH (SCAN | CREATE) ====================
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            shape = RoundedCornerShape(14.dp),
            color = Color(0xFF11202A),
            border = BorderStroke(1.dp, Color(0xFF233E4E))
        ) {
            Row(modifier = Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    0 to (Icons.Default.QrCodeScanner to EprintLang.t("Scan", "स्कैन")),
                    1 to (Icons.Default.QrCode2 to EprintLang.t("Create", "बनाएँ"))
                ).forEach { (idx, pair) ->
                    val sel = topTab == idx
                    Surface(
                        onClick = { topTab = idx; EprintHaptics.tick(view) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (sel) Color(0xFF0F766E) else Color.Transparent,
                        border = if (sel) BorderStroke(1.dp, Color(0xFF5EEAD4).copy(alpha = 0.65f)) else null,
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 9.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(pair.first, null, tint = if (sel) Color.White else Color(0xFF94A3B8), modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                pair.second,
                                color = if (sel) Color.White else Color(0xFF94A3B8),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // ==================== BODY ====================
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (topTab == 0) {
                // ---------- SCAN ENTRY WINDOW ----------
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Card 1: QR Code Scanner
                    ScannerEntryCard(
                        icon = Icons.Default.QrCodeScanner,
                        gradient = listOf(Color(0xFF8B5CF6), Color(0xFF0F766E)),
                        borderAccent = Color(0xFFA78BFA),
                        title = EprintLang.t("QR Code Scanner", "QR कोड स्कैनर"),
                        description = EprintLang.t(
                            "Scan UPI payment QRs, Wi-Fi, Website links, Contacts, Text & Document QRs with real decoded details.",
                            "UPI पेमेंट QR, Wi-Fi, वेबसाइट लिंक, कॉन्टैक्ट व टेक्स्ट QR की असली जानकारी तुरंत स्कैन करें।"
                        ),
                        liveLabel = EprintLang.t("Scan Live", "लाइव स्कैन"),
                        galleryLabel = EprintLang.t("Upload Gallery", "गैलरी से चुनें"),
                        onLiveClick = { triggerLiveScan(qrOnly = true) },
                        onGalleryClick = {
                            galleryQrOnly = true
                            lastScanQrMode = true
                            galleryPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                        }
                    )

                    // Card 2: Barcode Scanner
                    ScannerEntryCard(
                        icon = Icons.Default.ViewWeek,
                        gradient = listOf(Color(0xFF0891B2), Color(0xFF0F766E)),
                        borderAccent = Color(0xFF22D3EE),
                        title = EprintLang.t("Barcode Scanner", "बारकोड स्कैनर"),
                        description = EprintLang.t(
                            "Scan packet & product line codes (EAN-13, EAN-8, UPC-A, CODE 128, CODE 39, ITF) with Modulo-10 checksum & country check.",
                            "पैकेट व प्रोडक्ट लाइनों वाले बारकोड (EAN-13, EAN-8, UPC-A, CODE 128, ITF) असली नंबर और देश की जानकारी के साथ स्कैन करें।"
                        ),
                        liveLabel = EprintLang.t("Scan Live", "लाइव स्कैन"),
                        galleryLabel = EprintLang.t("Upload Gallery", "गैलरी से चुनें"),
                        onLiveClick = { triggerLiveScan(qrOnly = false) },
                        onGalleryClick = {
                            galleryQrOnly = false
                            lastScanQrMode = false
                            galleryPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                        }
                    )

                    // Trust Badge
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFF0F2028),
                        border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Default.VerifiedUser, null, tint = Color(0xFF10B981), modifier = Modifier.size(20.dp))
                            Text(
                                EprintLang.t(
                                    "Google Built-in Scanner • Zero Camera Permission • 100% Real Decoded Details • History stays offline on your phone.",
                                    "गूगल इनबिल्ट स्कैनर • बिना कैमरा परमिशन • 100% असली जानकारी • हिस्ट्री केवल आपके फ़ोन में ऑफ़लाइन रहती है।"
                                ),
                                color = Color(0xFFCBD5E1),
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                        }
                    }

                    // Quick recent scans preview
                    if (history.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                EprintLang.t("Recent Scans", "हाल के स्कैन"),
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.5.sp
                            )
                            Text(
                                EprintLang.t("View All", "सभी देखें"),
                                color = Color(0xFF2DD4BF),
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.5.sp,
                                modifier = Modifier.clickable { showHistory = true }
                            )
                        }
                        history.take(3).forEach { item ->
                            HistoryRowCard(
                                item = item,
                                onClick = { activeResult = item },
                                onCopy = { copyText(item.formatName, item.rawValue) }
                            )
                        }
                    }
                }
            } else {
                // ---------- CREATE MODE (QR MAKER | BARCODE MAKER) ----------
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Sub-switch: QR Maker | Barcode Maker
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            0 to EprintLang.t("QR Maker", "QR मेकर"),
                            1 to EprintLang.t("Barcode Maker", "बारकोड मेकर")
                        ).forEach { (idx, lbl) ->
                            val sel = createSubTab == idx
                            Surface(
                                onClick = { createSubTab = idx; EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (sel) Color(0xFF134E4A) else Color(0xFF13242E),
                                border = BorderStroke(1.2.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 8.dp)) {
                                    Text(
                                        lbl,
                                        color = if (sel) Color.White else Color(0xFF94A3B8),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.5.sp
                                    )
                                }
                            }
                        }
                    }

                    if (createSubTab == 0) {
                        // ---------- QR MAKER ----------
                        val contrast = QrBarcodeEngine.contrastRatio(qrFgColor, qrBgColor)
                        // Preview box
                        CodePreviewBox(
                            bmp = qrPreviewBmp,
                            emptyHint = EprintLang.t("Enter details below to generate sharp QR", "शार्प QR बनाने के लिए नीचे जानकारी भरें"),
                            lowContrast = contrast < 3.0f,
                            bgArgb = qrBgColor
                        )

                        // Save / Share row
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = { saveGenerated(qrPreviewBmp, isQr = true) },
                                enabled = qrPreviewBmp != null && !isBusy,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                                modifier = Modifier.weight(1.3f).height(42.dp)
                            ) {
                                Icon(Icons.Default.Download, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(EprintLang.t("Save PNG", "PNG सेव करें"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                            OutlinedButton(
                                onClick = { shareGenerated(qrPreviewBmp, isQr = true) },
                                enabled = qrPreviewBmp != null && !isBusy,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.2.dp, Color(0xFF2DD4BF)),
                                modifier = Modifier.weight(1f).height(42.dp)
                            ) {
                                Icon(Icons.Default.Share, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(EprintLang.t("Share", "शेयर"), color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }

                        // Type pills
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            QrMakeInputType.entries.forEach { t ->
                                val sel = qrInputType == t
                                Surface(
                                    onClick = { qrInputType = t; EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(20.dp),
                                    color = if (sel) Color(0xFF0F766E) else Color(0xFF13242E),
                                    border = BorderStroke(1.dp, if (sel) Color(0xFF5EEAD4) else Color(0xFF284656))
                                ) {
                                    Text(
                                        EprintLang.t(t.labelEn, t.labelHi),
                                        color = if (sel) Color.White else Color(0xFFCBD5E1),
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
                                    )
                                }
                            }
                        }

                        // Dynamic input fields
                        when (qrInputType) {
                            QrMakeInputType.TEXT -> StudioField(
                                value = qrText,
                                onValueChange = { qrText = it },
                                label = EprintLang.t("Text / Message", "टेक्स्ट / संदेश"),
                                singleLine = false
                            )
                            QrMakeInputType.URL -> StudioField(
                                value = qrUrl,
                                onValueChange = { qrUrl = it },
                                label = EprintLang.t("Website URL", "वेबसाइट लिंक"),
                                keyboardType = KeyboardType.Uri
                            )
                            QrMakeInputType.UPI -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                StudioField(upiId, { upiId = it }, EprintLang.t("UPI ID (e.g. name@upi)", "UPI ID (जैसे name@upi)"))
                                StudioField(upiName, { upiName = it }, EprintLang.t("Payee Name (optional)", "नाम (वैकल्पिक)"))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Box(Modifier.weight(1f)) {
                                        StudioField(upiAmount, { upiAmount = it }, EprintLang.t("Amount ₹ (opt)", "राशि ₹ (वैकल्पिक)"), keyboardType = KeyboardType.Decimal)
                                    }
                                    Box(Modifier.weight(1f)) {
                                        StudioField(upiNote, { upiNote = it }, EprintLang.t("Note (opt)", "नोट (वैकल्पिक)"))
                                    }
                                }
                            }
                            QrMakeInputType.WIFI -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                StudioField(wifiSsid, { wifiSsid = it }, EprintLang.t("Network Name (SSID)", "Wi-Fi का नाम (SSID)"))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf("WPA", "WEP", "nopass").forEach { sec ->
                                        val sel = wifiSec == sec
                                        Surface(
                                            onClick = { wifiSec = sec },
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (sel) Color(0xFF0F766E) else Color(0xFF13242E),
                                            border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656))
                                        ) {
                                            Text(
                                                if (sec == "nopass") EprintLang.t("Open", "खुला") else sec,
                                                color = Color.White,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                }
                                if (wifiSec != "nopass") {
                                    StudioField(wifiPass, { wifiPass = it }, EprintLang.t("Wi-Fi Password", "Wi-Fi पासवर्ड"))
                                }
                            }
                            QrMakeInputType.PHONE -> StudioField(
                                value = qrPhone,
                                onValueChange = { qrPhone = it },
                                label = EprintLang.t("Phone Number", "फ़ोन नंबर"),
                                keyboardType = KeyboardType.Phone
                            )
                            QrMakeInputType.EMAIL -> StudioField(
                                value = qrEmail,
                                onValueChange = { qrEmail = it },
                                label = EprintLang.t("Email Address", "ईमेल पता"),
                                keyboardType = KeyboardType.Email
                            )
                        }

                        // Error Correction & Resolution
                        Text(EprintLang.t("Error Correction", "त्रुटि सुरक्षा (EC)"), color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            QrEcLevel.entries.forEach { ec ->
                                val sel = qrEcLevel == ec
                                Surface(
                                    onClick = { qrEcLevel = ec },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (sel) Color(0xFF0F766E) else Color(0xFF13242E),
                                    border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 7.dp)) {
                                        Text(ec.label, color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }

                        Text(EprintLang.t("Export Resolution", "एक्सपोर्ट साइज"), color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(512, 1024, 2048).forEach { sz ->
                                val sel = qrExportSize == sz
                                Surface(
                                    onClick = { qrExportSize = sz },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (sel) Color(0xFF0F766E) else Color(0xFF13242E),
                                    border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 7.dp)) {
                                        Text("${sz}px", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }

                        // Color swatches
                        ColorSwatchRow(EprintLang.t("QR Color", "QR रंग"), codeFgSwatches, qrFgColor) { qrFgColor = it }
                        ColorSwatchRow(EprintLang.t("Background", "बैकग्राउंड"), codeBgSwatches, qrBgColor) { qrBgColor = it }
                    } else {
                        // ---------- BARCODE MAKER ----------
                        val contrast = QrBarcodeEngine.contrastRatio(bcFgColor, bcBgColor)
                        CodePreviewBox(
                            bmp = bcPreviewBmp,
                            emptyHint = EprintLang.t("Enter value below to generate sharp barcode", "शार्प बारकोड बनाने के लिए नीचे नंबर/टेक्स्ट डालें"),
                            lowContrast = contrast < 3.0f,
                            bgArgb = bcBgColor
                        )

                        // Save / Share row
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = { saveGenerated(bcPreviewBmp, isQr = false) },
                                enabled = bcPreviewBmp != null && !isBusy,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                                modifier = Modifier.weight(1.3f).height(42.dp)
                            ) {
                                Icon(Icons.Default.Download, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(EprintLang.t("Save PNG", "PNG सेव करें"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                            OutlinedButton(
                                onClick = { shareGenerated(bcPreviewBmp, isQr = false) },
                                enabled = bcPreviewBmp != null && !isBusy,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.2.dp, Color(0xFF2DD4BF)),
                                modifier = Modifier.weight(1f).height(42.dp)
                            ) {
                                Icon(Icons.Default.Share, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(EprintLang.t("Share", "शेयर"), color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }

                        // Format pills
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            MakeBarcodeFormat.entries.forEach { fmt ->
                                val sel = bcFormat == fmt
                                Surface(
                                    onClick = { bcFormat = fmt; EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(20.dp),
                                    color = if (sel) Color(0xFF0F766E) else Color(0xFF13242E),
                                    border = BorderStroke(1.dp, if (sel) Color(0xFF5EEAD4) else Color(0xFF284656))
                                ) {
                                    Text(
                                        fmt.label,
                                        color = if (sel) Color.White else Color(0xFFCBD5E1),
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
                                    )
                                }
                            }
                        }

                        StudioField(
                            value = bcInput,
                            onValueChange = { bcInput = it },
                            label = EprintLang.t(bcFormat.hintEn, bcFormat.hintHi),
                            keyboardType = if (bcFormat.numericOnly) KeyboardType.Number else KeyboardType.Ascii
                        )

                        bcError?.let { err ->
                            Text(err, color = Color(0xFFFCA5A5), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                        bcNormalized?.let { norm ->
                            if (bcFormat == MakeBarcodeFormat.EAN_13 || bcFormat == MakeBarcodeFormat.EAN_8 || bcFormat == MakeBarcodeFormat.UPC_A) {
                                Text(
                                    EprintLang.t("Full Valid Code: $norm (Check digit: ${norm.last()})", "सही पूरा कोड: $norm (चेक अंक: ${norm.last()})"),
                                    color = Color(0xFF5EEAD4),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        // Show Text + Bar Height
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                onClick = { bcShowText = !bcShowText },
                                shape = RoundedCornerShape(10.dp),
                                color = if (bcShowText) Color(0xFF0F766E) else Color(0xFF13242E),
                                border = BorderStroke(1.dp, if (bcShowText) Color(0xFF2DD4BF) else Color(0xFF284656))
                            ) {
                                Text(
                                    EprintLang.t(if (bcShowText) "Text: ON" else "Text: OFF", if (bcShowText) "नंबर: चालू" else "नंबर: बंद"),
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                )
                            }
                            listOf(0 to "S", 1 to "M", 2 to "L").forEach { (idx, lbl) ->
                                val sel = bcHeightIdx == idx
                                Surface(
                                    onClick = { bcHeightIdx = idx },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (sel) Color(0xFF0F766E) else Color(0xFF13242E),
                                    border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 7.dp)) {
                                        Text("${EprintLang.t("Height", "ऊँचाई")} $lbl", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }

                        ColorSwatchRow(EprintLang.t("Bar Color", "बार रंग"), codeFgSwatches, bcFgColor) { bcFgColor = it }
                        ColorSwatchRow(EprintLang.t("Background", "बैकग्राउंड"), codeBgSwatches, bcBgColor) { bcBgColor = it }
                    }

                    Spacer(Modifier.height(10.dp))
                }
            }

            if (isBusy) {
                Box(Modifier.fillMaxSize().background(Color(0x66000000)), contentAlignment = Alignment.Center) {
                    PdfBusyPill(EprintLang.t("Scanning...", "स्कैन हो रहा है..."))
                }
            }
        }
    }

    // ==================== REAL DECODED RESULT DIALOG ====================
    val shownResult = activeResult
    if (shownResult != null) {
        CodeResultGlassDialog(
            result = shownResult,
            onDismiss = { activeResult = null },
            onCopy = { lbl, txt -> copyText(lbl, txt) },
            onOpenAction = { uriStr ->
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriStr))
                    ctx.startActivity(intent)
                } catch (_: Exception) {
                    EprintNotifier.notifyError(EprintLang.t("No app found to open", "खोलने के लिए कोई ऐप नहीं मिला"))
                }
            },
            onShare = {
                try {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shownResult.rawValue)
                    }
                    ctx.startActivity(Intent.createChooser(intent, EprintLang.t("Share via", "शेयर करें")))
                } catch (_: Exception) {
                    EprintNotifier.notifyError(EprintLang.t("Share failed", "शेयर नहीं हुआ"))
                }
            },
            onScanAgain = {
                activeResult = null
                triggerLiveScan(lastScanQrMode)
            }
        )
    }

    // ==================== OFFLINE HISTORY DIALOG ====================
    if (showHistory) {
        Dialog(onDismissRequest = { showHistory = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.75f),
                shape = RoundedCornerShape(20.dp),
                color = Color(0xFF0E1D26),
                border = BorderStroke(1.2.dp, Color(0xFF2DD4BF).copy(alpha = 0.7f))
            ) {
                Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            EprintLang.t("Scan History (${history.size})", "स्कैन हिस्ट्री (${history.size})"),
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 16.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (history.isNotEmpty()) {
                            Text(
                                EprintLang.t("Clear All", "सब साफ़"),
                                color = Color(0xFFF87171),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable {
                                    QrBarcodeEngine.clearHistory(ctx)
                                    history = emptyList()
                                    EprintNotifier.notifyInfo(EprintLang.t("History cleared", "हिस्ट्री साफ़ हुई"))
                                }
                            )
                        }
                        IconButton(onClick = { showHistory = false }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.Close, "Close", tint = Color.White)
                        }
                    }
                    if (history.isEmpty()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(
                                EprintLang.t("No scans saved yet", "अभी कोई स्कैन सेव नहीं है"),
                                color = Color(0xFF94A3B8),
                                fontSize = 13.sp
                            )
                        }
                    } else {
                        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(history, key = { "${it.timestampMs}_${it.rawValue}" }) { item ->
                                HistoryRowCard(
                                    item = item,
                                    onClick = {
                                        showHistory = false
                                        activeResult = item
                                    },
                                    onCopy = { copyText(item.formatName, item.rawValue) },
                                    onDelete = {
                                        history = QrBarcodeEngine.removeHistoryItem(ctx, item)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScannerEntryCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    gradient: List<Color>,
    borderAccent: Color,
    title: String,
    description: String,
    liveLabel: String,
    galleryLabel: String,
    onLiveClick: () -> Unit,
    onGalleryClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF12232D),
        border = BorderStroke(1.3.dp, borderAccent.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier.size(52.dp).background(Brush.linearGradient(gradient), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, null, tint = Color.White, modifier = Modifier.size(28.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.5.sp)
                    Text(description, color = Color(0xFF94A3B8), fontSize = 11.5.sp, lineHeight = 15.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = onLiveClick,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                    contentPadding = PaddingValues(vertical = 12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.CenterFocusStrong, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(liveLabel, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onGalleryClick,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.3.dp, Color(0xFF2DD4BF)),
                    contentPadding = PaddingValues(vertical = 12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.PhotoLibrary, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(galleryLabel, color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun CodePreviewBox(
    bmp: Bitmap?,
    emptyHint: String,
    lowContrast: Boolean,
    bgArgb: Int
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (bmp != null) Color(bgArgb) else Color(0xFF0E1B22))
                .border(1.2.dp, Color(0xFF284656), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (bmp != null) {
                Image(
                    bitmap = remember(bmp) { bmp.asImageBitmap() },
                    contentDescription = "Generated code preview",
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.None,
                    modifier = Modifier.fillMaxSize().padding(14.dp)
                )
            } else {
                Text(emptyHint, color = Color(0xFF64748B), fontSize = 12.5.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(20.dp))
            }
        }
        if (lowContrast) {
            Text(
                EprintLang.t("⚠ Low color contrast — scanners may fail to read", "⚠ रंगों का अंतर कम है — स्कैनर पढ़ने में दिक्कत आ सकती है"),
                color = Color(0xFFFBBF24),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun StudioField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, color = Color(0xFF5EEAD4), fontSize = 12.sp) },
        singleLine = singleLine,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedBorderColor = Color(0xFF2DD4BF),
            unfocusedBorderColor = Color(0xFF335263),
            focusedContainerColor = Color(0xFF0E1D26),
            unfocusedContainerColor = Color(0xFF0E1D26)
        ),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun ColorSwatchRow(
    label: String,
    swatches: List<Int>,
    selectedArgb: Int,
    onPick: (Int) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(78.dp))
        swatches.forEach { argb ->
            val sel = argb == selectedArgb
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .border(
                        width = if (sel) 2.5.dp else 1.dp,
                        color = if (sel) Color(0xFF2DD4BF) else Color(0xFF475569),
                        shape = CircleShape
                    )
                    .clickable { onPick(argb) }
            )
        }
    }
}

@Composable
private fun HistoryRowCard(
    item: ParsedCodeResult,
    onClick: () -> Unit,
    onCopy: () -> Unit,
    onDelete: (() -> Unit)? = null
) {
    val dateFmt = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF13242E),
        border = BorderStroke(1.dp, Color(0xFF254454)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier.size(36.dp).background(
                    if (item.isQr) Color(0xFF8B5CF6).copy(alpha = 0.2f) else Color(0xFF06B6D4).copy(alpha = 0.2f),
                    RoundedCornerShape(10.dp)
                ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (item.isQr) Icons.Default.QrCode2 else Icons.Default.ViewWeek,
                    null,
                    tint = if (item.isQr) Color(0xFFA78BFA) else Color(0xFF22D3EE),
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "${EprintLang.t(item.kind.labelEn, item.kind.labelHi)} • ${item.formatName}",
                    color = Color(0xFF5EEAD4),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(item.rawValue, color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(dateFmt.format(Date(item.timestampMs)), color = Color(0xFF64748B), fontSize = 9.5.sp)
            }
            IconButton(onClick = onCopy, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.ContentCopy, "Copy", tint = Color(0xFF2DD4BF), modifier = Modifier.size(16.dp))
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.DeleteOutline, "Delete", tint = Color(0xFFF87171), modifier = Modifier.size(17.dp))
                }
            }
        }
    }
}

@Composable
private fun CodeResultGlassDialog(
    result: ParsedCodeResult,
    onDismiss: () -> Unit,
    onCopy: (String, String) -> Unit,
    onOpenAction: (String) -> Unit,
    onShare: () -> Unit,
    onScanAgain: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.93f).heightIn(max = 620.dp),
            shape = RoundedCornerShape(22.dp),
            color = Color(0xF20D1E28),
            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
        ) {
            Column(
                modifier = Modifier.padding(18.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Header
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier.size(38.dp).background(
                            if (result.isQr) Color(0xFF8B5CF6).copy(alpha = 0.25f) else Color(0xFF06B6D4).copy(alpha = 0.25f),
                            RoundedCornerShape(11.dp)
                        ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (result.isQr) Icons.Default.QrCode2 else Icons.Default.ViewWeek,
                            null,
                            tint = if (result.isQr) Color(0xFFC4B5FD) else Color(0xFF67E8F9),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            EprintLang.t(result.kind.labelEn, result.kind.labelHi),
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 16.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(result.formatName, color = Color(0xFF2DD4BF), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            result.checksumValid?.let { ok ->
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (ok) Color(0xFF10B981).copy(alpha = 0.22f) else Color(0xFFEF4444).copy(alpha = 0.22f)
                                ) {
                                    Text(
                                        if (ok) "Checksum Valid ✓" else "Checksum Invalid ✗",
                                        color = if (ok) Color(0xFF6EE7B7) else Color(0xFFFCA5A5),
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Close, "Close", tint = Color.White)
                    }
                }

                // Real parsed fields
                result.fields.forEach { (k, v) ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF132631),
                        border = BorderStroke(1.dp, Color(0xFF254454)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(k, color = Color(0xFF5EEAD4), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    v,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontFamily = if (!result.isQr && k == "Value") FontFamily.Monospace else FontFamily.Default,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            IconButton(onClick = { onCopy(k, v) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.ContentCopy, "Copy $k", tint = Color(0xFF2DD4BF), modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }

                // Primary real action button (UPI / Link / Phone / Email / Google Search)
                val actUri = result.actionUri
                if (actUri != null) {
                    Button(
                        onClick = { onOpenAction(actUri) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (result.kind == QrCodeKind.UPI) Color(0xFF10B981) else Color(0xFF0F766E),
                            contentColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth().height(44.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(7.dp))
                        Text(
                            EprintLang.t(result.actionLabelEn ?: "Open", result.actionLabelHi ?: "खोलें"),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.5.sp
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { onCopy("Decoded", result.rawValue) },
                        shape = RoundedCornerShape(11.dp),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.ContentCopy, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(EprintLang.t("Copy", "कॉपी"), color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onShare,
                        shape = RoundedCornerShape(11.dp),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Share, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(EprintLang.t("Share", "शेयर"), color = Color(0xFF2DD4BF), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }

                TextButton(onClick = onScanAgain, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Icon(Icons.Default.QrCodeScanner, null, tint = Color(0xFF5EEAD4), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(EprintLang.t("Scan Another", "एक और स्कैन करें"), color = Color(0xFF5EEAD4), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
