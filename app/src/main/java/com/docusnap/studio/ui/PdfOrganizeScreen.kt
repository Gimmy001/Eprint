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
import androidx.compose.foundation.lazy.grid.itemsIndexed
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
import androidx.compose.ui.graphics.graphicsLayer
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class OrganizePageItem(
    val origIndex: Int,
    val thumb: Bitmap,
    val rotationDelta: Int = 0
)

@Composable
fun PdfOrganizeScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var readyFile by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var origTotal by remember { mutableIntStateOf(0) }
    val pages = remember { mutableStateListOf<OrganizePageItem>() }
    var originalOrder by remember { mutableStateOf<List<OrganizePageItem>>(emptyList()) }
    var selectedPos by remember { mutableIntStateOf(0) }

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
                val list = mutableListOf<OrganizePageItem>()
                for (i in 0 until limit) {
                    val bmp = PdfToolHelper.renderPage(unlocked, i, maxSide = 260, forPrint = false)
                    if (bmp != null) list.add(OrganizePageItem(i, bmp, 0))
                }
                withContext(Dispatchers.Main) {
                    val prevReady = readyFile
                    val prevLocked = lockedTempFile
                    readyFile = unlocked
                    fileName = name
                    origTotal = count
                    pages.clear(); pages.addAll(list)
                    originalOrder = list
                    selectedPos = 0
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
            isBusy = true; busyLabel = "Reading PDF..."
            scope.launch(Dispatchers.IO) {
                try {
                    val name = PdfToolHelper.queryName(ctx, uri, "Document.pdf")
                    val tmp = PdfToolHelper.copyToCache(ctx, uri, "org")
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

    fun buildOrganizedPdfToCache(): File {
        val src = readyFile ?: error("No PDF")
        val snap = pages.toList()
        if (snap.isEmpty()) error("No pages left")
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val out = File(ctx.cacheDir, "Organized_PDF_${System.nanoTime()}.pdf")
        PDDocument.load(src).use { inDoc ->
            PDDocument().use { outDoc ->
                snap.forEach { item ->
                    if (item.origIndex in 0 until inDoc.numberOfPages) {
                        val imported = outDoc.importPage(inDoc.getPage(item.origIndex))
                        val newRot = (((imported.rotation + item.rotationDelta) % 360) + 360) % 360
                        imported.rotation = newRot
                    }
                }
                outDoc.save(out)
            }
        }
        return out
    }

    fun saveOutput() {
        if (pages.isEmpty()) return
        isBusy = true
        busyLabel = "Saving lossless PDF..."
        scope.launch(Dispatchers.IO) {
            var out: File? = null
            try {
                val ready = buildOrganizedPdfToCache()
                out = ready
                val outName = PdfToolHelper.buildCleanOutputName(fileName, "Organized", "pdf")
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
        if (pages.isEmpty()) return
        isBusy = true
        busyLabel = "Preparing PDF..."
        scope.launch(Dispatchers.IO) {
            var out: File? = null
            try {
                val ready = buildOrganizedPdfToCache()
                out = ready
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, ready, "application/pdf", "Share Organized PDF")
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

    val safeSel = selectedPos.coerceIn(0, (pages.size - 1).coerceAtLeast(0))

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        PdfToolTopBar(
            title = EprintLang.t("Rotate & Reorder", "पेज रोटेट व क्रम"),
            subtitle = if (readyFile != null) {
                EprintLang.t("${pages.size} page(s) • Lossless vector", "${pages.size} पेज • लॉसलेस वेक्टर")
            } else EprintLang.t("Turn, sort or remove PDF pages", "पेज घुमाएँ, क्रम बदलें या हटाएँ"),
            onBack = onBack
        )

        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            if (readyFile == null) {
                PdfEmptyPicker(
                    icon = Icons.Default.RotateRight,
                    gradient = listOf(Color(0xFFB45309), Color(0xFF92400E)),
                    heading = EprintLang.t("Rotate, Reorder & Delete", "पेज घुमाएँ, सजाएँ और हटाएँ"),
                    description = EprintLang.t(
                        "Tap any page to rotate 90° left/right, move earlier/later, or delete — 100% lossless vector PDF.",
                        "किसी भी पेज पर टैप करके 90° बाएँ/दाएँ घुमाएँ, क्रम आगे-पीछे करें या हटाएँ — 100% लॉसलेस PDF।"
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
                    itemsIndexed(pages, key = { _, it -> it.origIndex }) { pos, item ->
                        val isSel = pos == safeSel
                        Box(
                            modifier = Modifier
                                .aspectRatio(0.72f)
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    width = if (isSel) 2.4.dp else 1.dp,
                                    color = if (isSel) Color(0xFF2DD4BF) else Color(0xFF284656),
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .background(Color(0xFF13242E))
                                .clickable { selectedPos = pos; EprintHaptics.tick(view) },
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = remember(item.thumb) { item.thumb.asImageBitmap() },
                                contentDescription = "Page ${pos + 1}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(4.dp)
                                    .graphicsLayer(rotationZ = item.rotationDelta.toFloat())
                                    .background(Color.White)
                            )
                            Box(
                                modifier = Modifier.align(Alignment.TopStart).background(if (isSel) Color(0xFF0F766E) else Color(0xCC0A141A), RoundedCornerShape(bottomEnd = 7.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text("${pos + 1}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                            }
                            if (item.rotationDelta % 360 != 0) {
                                Box(
                                    modifier = Modifier.align(Alignment.TopEnd).background(Color(0xDDF59E0B), RoundedCornerShape(bottomStart = 7.dp)).padding(horizontal = 5.dp, vertical = 2.dp)
                                ) {
                                    Text("${item.rotationDelta}°", color = Color(0xFF1C1917), fontSize = 9.sp, fontWeight = FontWeight.ExtraBold)
                                }
                            }
                        }
                    }
                }
            }
            if (isBusy) PdfBusyPill(busyLabel)
        }

        if (readyFile != null && pages.isNotEmpty()) {
            EprintExpandableDrawer(
                expanded = drawerExpanded,
                onToggle = { drawerExpanded = !drawerExpanded; EprintHaptics.tick(view) },
                drawerLabel = "Selected: Page ${safeSel + 1} of ${pages.size}",
                expandedContent = {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        @Composable
                        fun OrgBtn(icon: androidx.compose.ui.graphics.vector.ImageVector, lbl: String, tint: Color = Color.White, onClick: () -> Unit) {
                            Surface(
                                onClick = onClick,
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFF152A35),
                                border = BorderStroke(1.dp, Color(0xFF284656)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(Modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(icon, lbl, tint = tint, modifier = Modifier.size(16.dp))
                                    Text(lbl, color = tint, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        OrgBtn(Icons.Default.RotateLeft, "−90°") {
                            val cur = pages[safeSel]
                            pages[safeSel] = cur.copy(rotationDelta = (cur.rotationDelta + 270) % 360)
                            EprintHaptics.tick(view)
                        }
                        OrgBtn(Icons.Default.RotateRight, "+90°") {
                            val cur = pages[safeSel]
                            pages[safeSel] = cur.copy(rotationDelta = (cur.rotationDelta + 90) % 360)
                            EprintHaptics.tick(view)
                        }
                        OrgBtn(Icons.Default.ArrowBack, "Left") {
                            if (safeSel > 0) {
                                val moved = pages.removeAt(safeSel)
                                pages.add(safeSel - 1, moved)
                                selectedPos = safeSel - 1
                                EprintHaptics.tick(view)
                            }
                        }
                        OrgBtn(Icons.Default.ArrowForward, "Right") {
                            if (safeSel < pages.lastIndex) {
                                val moved = pages.removeAt(safeSel)
                                pages.add(safeSel + 1, moved)
                                selectedPos = safeSel + 1
                                EprintHaptics.tick(view)
                            }
                        }
                        OrgBtn(Icons.Default.DeleteOutline, "Drop", tint = Color(0xFFF87171)) {
                            if (pages.size > 1) {
                                pages.removeAt(safeSel)
                                selectedPos = safeSel.coerceIn(0, pages.lastIndex)
                                EprintHaptics.tick(view)
                            } else {
                                EprintNotifier.notifyError("Keep at least 1 page")
                            }
                        }
                        OrgBtn(Icons.Default.RestartAlt, "Reset", tint = Color(0xFF2DD4BF)) {
                            pages.clear(); pages.addAll(originalOrder)
                            selectedPos = 0
                            EprintHaptics.tick(view)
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
                        enabled = !isBusy && pages.isNotEmpty(),
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Save PDF (${pages.size}p)", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Surface(
                        onClick = { if (!isBusy && pages.isNotEmpty()) shareOutput() },
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF1A3A4A),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.size(36.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Share, "Share", tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp)) } }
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
