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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.docusnap.studio.core.PdfPasswordRequiredException
import com.docusnap.studio.core.PdfWrongPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

private data class PdfImgThumb(val index: Int, val bmp: Bitmap)

@Composable
fun PdfToImagesScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var readyFile by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var totalPages by remember { mutableIntStateOf(0) }
    val thumbs = remember { mutableStateListOf<PdfImgThumb>() }
    val selectedPages = remember { mutableStateListOf<Int>() }

    var selectedDpi by remember { mutableIntStateOf(300) }
    var exportPng by remember { mutableStateOf(false) } // false = JPG Q100, true = Lossless PNG

    var lockedTempFile by remember { mutableStateOf<File?>(null) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }

    var drawerExpanded by remember { mutableStateOf(true) }
    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }

    fun ingest(file: File, name: String, password: String?) {
        isBusy = true
        busyLabel = if (password.isNullOrEmpty()) "Loading pages..." else "Unlocking PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val (unlocked, count) = PdfToolHelper.openOrUnlock(ctx, file, password)
                val limit = minOf(count, 60)
                val rendered = mutableListOf<PdfImgThumb>()
                for (i in 0 until limit) {
                    val tb = PdfToolHelper.renderPage(unlocked, i, maxSide = 260, forPrint = false)
                    if (tb != null) rendered.add(PdfImgThumb(i, tb))
                }
                withContext(Dispatchers.Main) {
                    val prevReady = readyFile
                    val prevLocked = lockedTempFile
                    readyFile = unlocked
                    fileName = name
                    totalPages = count
                    thumbs.clear(); thumbs.addAll(rendered)
                    selectedPages.clear(); selectedPages.addAll(rendered.map { it.index })
                    showUnlockDialog = false; unlockError = null; lockedTempFile = null
                    if (prevReady != null && prevReady != unlocked) prevReady.delete()
                    if (prevLocked != null && prevLocked != unlocked) prevLocked.delete()
                    if (file != unlocked) file.delete()
                    isBusy = false
                    EprintHaptics.confirm(view)
                    if (count > 60) EprintNotifier.notifyInfo("First 60 of $count pages shown")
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
            isBusy = true
            busyLabel = "Reading PDF..."
            scope.launch(Dispatchers.IO) {
                try {
                    val name = PdfToolHelper.queryName(ctx, uri, "Document.pdf")
                    val tmp = PdfToolHelper.copyToCache(ctx, uri, "p2i")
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

    fun exportSelectedImages() {
        val src = readyFile ?: return
        val pages = selectedPages.distinct().sorted()
        if (pages.isEmpty()) {
            EprintNotifier.notifyError(EprintLang.t("Select at least 1 page", "कम से कम 1 पेज चुनें"))
            return
        }
        isBusy = true
        busyLabel = "Exporting ${pages.size} page(s)..."
        val reqDpi = selectedDpi
        val isPng = exportPng
        scope.launch(Dispatchers.IO) {
            try {
                var lastUri: Uri? = null
                var lowestDpi = reqDpi
                pages.forEachIndexed { idx, pIdx ->
                    withContext(Dispatchers.Main) { busyLabel = "Rendering ${idx + 1}/${pages.size} (${reqDpi} DPI)..." }
                    val res = PdfToolHelper.renderPageAtDpi(src, pIdx, reqDpi) ?: return@forEachIndexed
                    val (bmp, actualDpi) = res
                    if (actualDpi < lowestDpi) lowestDpi = actualDpi
                    val bytes = ByteArrayOutputStream().use { baos ->
                        if (isPng) {
                            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
                            baos.toByteArray()
                        } else {
                            bmp.compress(Bitmap.CompressFormat.JPEG, 100, baos)
                            PdfToolHelper.injectJpegDpi(baos.toByteArray(), actualDpi)
                        }
                    }
                    bmp.recycle()
                    val ext = if (isPng) "png" else "jpg"
                    val mime = if (isPng) "image/png" else "image/jpeg"
                    val outName = PdfToolHelper.buildCleanOutputName(fileName, "P${pIdx + 1}", ext)
                    lastUri = PdfToolHelper.saveImageBytesToGallery(
                        ctx,
                        bytes,
                        outName,
                        mime
                    )
                }
                withContext(Dispatchers.Main) {
                    isBusy = false
                    if (lastUri != null) {
                        EprintHaptics.confirm(view)
                        EprintNotifier.notifyImageSaved(savedUri = lastUri, mime = if (isPng) "image/png" else "image/jpeg")
                        if (lowestDpi < reqDpi) {
                            EprintNotifier.notifyInfo("Memory safe: rendered at ${lowestDpi} DPI")
                        }
                    } else {
                        EprintNotifier.notifyError(EprintLang.t("Export failed", "सेव नहीं हुआ"))
                    }
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है")) }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError(EprintLang.t("Export failed", "सेव नहीं हुआ")) }
            }
        }
    }

    fun shareFirstSelected() {
        val src = readyFile ?: return
        val first = selectedPages.minOrNull() ?: return
        isBusy = true
        busyLabel = "Preparing image..."
        val reqDpi = selectedDpi
        val isPng = exportPng
        scope.launch(Dispatchers.IO) {
            try {
                val res = PdfToolHelper.renderPageAtDpi(src, first, reqDpi) ?: error("Render failed")
                val (bmp, actualDpi) = res
                val ext = if (isPng) "png" else "jpg"
                val mime = if (isPng) "image/png" else "image/jpeg"
                val outFile = File(ctx.cacheDir, "PDF_Share_P${first + 1}_${System.nanoTime()}.$ext")
                outFile.outputStream().use { out ->
                    if (isPng) {
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    } else {
                        val baos = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 100, baos)
                        out.write(PdfToolHelper.injectJpegDpi(baos.toByteArray(), actualDpi))
                    }
                }
                bmp.recycle()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, outFile, mime, "Share PDF Image")
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError(EprintLang.t("Not enough memory", "मेमोरी कम है")) }
            } catch (_: Exception) {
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
            title = EprintLang.t("PDF to HD Images", "PDF से HD इमेज"),
            subtitle = if (readyFile != null) {
                EprintLang.t(
                    "${selectedPages.size}/$totalPages selected • ${selectedDpi} DPI • ${if (exportPng) "PNG Lossless" else "JPG 100%"}",
                    "${selectedPages.size}/$totalPages चुने • ${selectedDpi} DPI • ${if (exportPng) "PNG लॉसलेस" else "JPG 100%"}"
                )
            } else EprintLang.t("Export pages at 300 / 600 / 900 / 1200 DPI", "300 / 600 / 900 / 1200 DPI में पेज सेव करें"),
            onBack = onBack
        )

        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            if (readyFile == null) {
                PdfEmptyPicker(
                    icon = Icons.Default.Image,
                    gradient = listOf(Color(0xFFE11D48), Color(0xFFBE123C)),
                    heading = EprintLang.t("Convert PDF to HD Images", "PDF को HD इमेज में बदलें"),
                    description = EprintLang.t(
                        "Select any PDF (supports password unlock), pick 300–1200 DPI and JPG 100% or Lossless PNG.",
                        "कोई भी PDF (पासवर्ड अनलॉक सहित) चुनें, 300–1200 DPI और JPG 100% या PNG लॉसलेस में सेव करें।"
                    ),
                    onPick = { pdfPicker.launch(arrayOf("application/pdf")) }
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(thumbs, key = { it.index }) { tb ->
                        val isSel = tb.index in selectedPages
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
                                    if (isSel) selectedPages.remove(tb.index) else selectedPages.add(tb.index)
                                    EprintHaptics.tick(view)
                                }
                        ) {
                            Image(
                                bitmap = remember(tb.bmp) { tb.bmp.asImageBitmap() },
                                contentDescription = "Page ${tb.index + 1}",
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
                                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xBB0A141A)).padding(vertical = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("P${tb.index + 1}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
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
                drawerLabel = "$selectedDpi DPI • ${if (exportPng) "PNG" else "JPG"} • ${selectedPages.size} pg",
                expandedContent = {
                    // DPI selector (300 | 600 | 900 | 1200)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("DPI", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 2.dp))
                        listOf(300, 600, 900, 1200).forEach { d ->
                            val sel = selectedDpi == d
                            Surface(
                                onClick = { selectedDpi = d; EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Color(0xFFF59E0B) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (sel) Color(0xFFFDE68A) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                    Text("$d", color = if (sel) Color(0xFF1C1917) else Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.ExtraBold)
                                }
                            }
                        }
                    }
                    // Format + quick select row
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf(false to "JPG 100%", true to "PNG Lossless").forEach { (png, lbl) ->
                            val sel = exportPng == png
                            Surface(
                                onClick = { exportPng = png; EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                    Text(lbl, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf(
                            "All" to { selectedPages.clear(); selectedPages.addAll(thumbs.map { it.index }) },
                            "Odd" to { selectedPages.clear(); selectedPages.addAll(thumbs.map { it.index }.filter { (it + 1) % 2 == 1 }) },
                            "Even" to { selectedPages.clear(); selectedPages.addAll(thumbs.map { it.index }.filter { (it + 1) % 2 == 0 }) },
                            "Clear" to { selectedPages.clear() }
                        ).forEach { (lbl, act) ->
                            Surface(
                                onClick = { act(); EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFF152A35),
                                border = BorderStroke(1.dp, Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                    Text(lbl, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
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
                        onClick = { exportSelectedImages() },
                        enabled = !isBusy && selectedPages.isNotEmpty(),
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Save ${selectedPages.size} Image(s)", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Surface(
                        onClick = { if (!isBusy && selectedPages.isNotEmpty()) shareFirstSelected() },
                        shape = RoundedCornerShape(9.dp),
                        color = if (selectedPages.isNotEmpty()) Color(0xFF1A3A4A) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (selectedPages.isNotEmpty()) Color(0xFF2DD4BF) else Color(0xFF284656)),
                        modifier = Modifier.size(36.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Share, "Share", tint = if (selectedPages.isNotEmpty()) Color(0xFF2DD4BF) else Color(0xFF64748B), modifier = Modifier.size(18.dp)) } }
                }
            )
        }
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
