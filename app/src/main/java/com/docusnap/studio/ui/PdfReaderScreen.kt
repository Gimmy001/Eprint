package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private val NIGHT_INVERT_FILTER = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            -0.92f, 0f, 0f, 0f, 240f,
            0f, -0.92f, 0f, 0f, 240f,
            0f, 0f, -0.92f, 0f, 240f,
            0f, 0f, 0f, 1f, 0f
        )
    )
)

@Composable
fun PdfReaderScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var readyFile by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var pageCount by remember { mutableIntStateOf(0) }
    var fileSize by remember { mutableLongStateOf(0L) }

    var nightRead by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var showJumpDialog by remember { mutableStateOf(false) }

    var lockedTempFile by remember { mutableStateOf<File?>(null) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }

    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }

    // Memory-bounded LRU cache (~28 MB max) for blazing smooth scrolling on 100+ page PDFs!
    val pageCache = remember(readyFile) {
        object : LruCache<Int, Bitmap>(28 * 1024) {
            override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount / 1024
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
                    val prevReady = readyFile
                    val prevLocked = lockedTempFile
                    readyFile = unlocked
                    fileName = name
                    pageCount = count
                    fileSize = sz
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
                    val tmp = PdfToolHelper.copyToCache(ctx, uri, "read")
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

    BackHandler(onBack = onBack)

    val currentPageNum by remember { derivedStateOf { (listState.firstVisibleItemIndex + 1).coerceIn(1, pageCount.coerceAtLeast(1)) } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        PdfToolTopBar(
            title = if (fileName.isNotEmpty()) fileName else EprintLang.t("Fast PDF Reader", "फ़ास्ट PDF रीडर"),
            subtitle = if (readyFile != null) {
                EprintLang.t(
                    "Page $currentPageNum / $pageCount • ${PdfToolHelper.formatSize(fileSize)} • ${(zoom * 100).roundToInt()}%",
                    "पेज $currentPageNum / $pageCount • ${PdfToolHelper.formatSize(fileSize)} • ${(zoom * 100).roundToInt()}%"
                )
            } else EprintLang.t("Fast offline viewer with zoom & night mode", "ज़ूम और नाइट मोड के साथ ऑफ़लाइन PDF रीडर"),
            onBack = onBack,
            trailing = {
                if (readyFile != null) {
                    if (zoom > 1.05f) {
                        Surface(
                            onClick = { zoom = 1f; pan = Offset.Zero; EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF1A3A4A),
                            border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                        ) {
                            Text("Fit", color = Color(0xFF2DD4BF), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
                        }
                    }
                    IconButton(onClick = { nightRead = !nightRead; EprintHaptics.tick(view) }, modifier = Modifier.size(34.dp)) {
                        Icon(
                            if (nightRead) Icons.Default.LightMode else Icons.Default.DarkMode,
                            "Night mode",
                            tint = if (nightRead) Color(0xFFFBBF24) else Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(if (nightRead) Color(0xFF050A0E) else Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val file = readyFile
            if (file == null) {
                PdfEmptyPicker(
                    icon = Icons.Default.MenuBook,
                    gradient = listOf(Color(0xFF0F766E), Color(0xFF0D9488)),
                    heading = EprintLang.t("Fast Offline PDF Reader", "फ़ास्ट ऑफ़लाइन PDF रीडर"),
                    description = EprintLang.t(
                        "Open any PDF (even password-locked e-Aadhaar/PAN), read smoothly with pinch-zoom, jump to page, and night mode.",
                        "कोई भी PDF (पासवर्ड वाली ई-आधार/PAN सहित) खोलें, ज़ूम, पेज जंप और नाइट मोड के साथ आराम से पढ़ें।"
                    ),
                    onPick = { pdfPicker.launch(arrayOf("application/pdf")) }
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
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
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(pageCount) { idx ->
                        var pageBmp by remember(file, idx) { mutableStateOf(pageCache.get(idx)) }
                        LaunchedEffect(file, idx) {
                            if (pageBmp == null) {
                                val loaded = withContext(Dispatchers.IO) {
                                    PdfToolHelper.renderPage(file, idx, maxSide = 1600, forPrint = true)
                                }
                                if (loaded != null) {
                                    pageCache.put(idx, loaded)
                                    pageBmp = loaded
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 380.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (nightRead) Color(0xFF141A21) else Color.White),
                            contentAlignment = Alignment.Center
                        ) {
                            val bmp = pageBmp
                            if (bmp != null) {
                                Image(
                                    bitmap = remember(bmp) { bmp.asImageBitmap() },
                                    contentDescription = "Page ${idx + 1}",
                                    contentScale = ContentScale.FillWidth,
                                    colorFilter = if (nightRead) NIGHT_INVERT_FILTER else null,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Color(0xFF2DD4BF))
                            }
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xBB0A141A),
                                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                            ) {
                                Text("${idx + 1} / $pageCount", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                    }
                }
            }
            if (isBusy) PdfBusyPill(busyLabel)
        }

        if (readyFile != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0A141A))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = { if (!isBusy) pdfPicker.launch(arrayOf("application/pdf")) },
                    shape = RoundedCornerShape(9.dp),
                    color = Color(0xFF1A3A4A),
                    border = BorderStroke(1.dp, Color(0xFF284656)),
                    modifier = Modifier.size(38.dp)
                ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.FolderOpen, "Open PDF", tint = Color.White, modifier = Modifier.size(18.dp)) } }
                Button(
                    onClick = { showJumpDialog = true; EprintHaptics.tick(view) },
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                    modifier = Modifier.weight(1f).height(38.dp)
                ) {
                    Icon(Icons.Default.FindInPage, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Page $currentPageNum / $pageCount", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Surface(
                    onClick = {
                        readyFile?.let {
                            EprintHaptics.confirm(view)
                            EprintShareHelper.shareCacheFile(ctx, it, "application/pdf", "Share PDF")
                        }
                    },
                    shape = RoundedCornerShape(9.dp),
                    color = Color(0xFF1A3A4A),
                    border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                    modifier = Modifier.size(38.dp)
                ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Share, "Share", tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp)) } }
            }
        }
    }

    if (showJumpDialog) {
        var pgTxt by remember { mutableStateOf(currentPageNum.toString()) }
        Dialog(onDismissRequest = { showJumpDialog = false }) {
            Surface(shape = RoundedCornerShape(18.dp), color = Color(0xFF13242E), border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Jump to Page (1–$pageCount)", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    OutlinedTextField(
                        value = pgTxt,
                        onValueChange = { pgTxt = it.filter(Char::isDigit).take(4) },
                        label = { Text("Page number", color = Color(0xFF2DD4BF)) },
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
                        OutlinedButton(onClick = { showJumpDialog = false }, modifier = Modifier.weight(1f)) {
                            Text("Cancel", color = Color(0xFFCBD5E1))
                        }
                        Button(
                            onClick = {
                                val target = (pgTxt.toIntOrNull() ?: currentPageNum).coerceIn(1, pageCount.coerceAtLeast(1)) - 1
                                showJumpDialog = false
                                scope.launch { listState.scrollToItem(target) }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) { Text("Go", fontWeight = FontWeight.Bold) }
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
            onDismiss = { try { lockedTempFile?.delete() } catch (_: Exception) {}; showUnlockDialog = false; unlockError = null; lockedTempFile = null },
            onUnlock = { pw -> lockedTempFile?.let { ingest(it, fileName, pw) } }
        )
    }
}
