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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.docusnap.studio.core.PdfPasswordRequiredException
import com.docusnap.studio.core.PdfWrongPasswordException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class PdfSecurityMode { UNLOCK, PROTECT }

@Composable
fun PdfSecurityScreen(mode: PdfSecurityMode, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var readyFile by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var pageCount by remember { mutableIntStateOf(0) }
    var fileSizeBytes by remember { mutableLongStateOf(0L) }
    var previewBmp by remember { mutableStateOf<Bitmap?>(null) }
    var wasEncrypted by remember { mutableStateOf(false) }

    // Unlock dialog for opening an already-locked PDF
    var lockedTempFile by remember { mutableStateOf<File?>(null) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }

    // Protect mode fields
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showNewPw by remember { mutableStateOf(false) }
    var allowPrint by remember { mutableStateOf(true) }
    var allowCopy by remember { mutableStateOf(false) }

    var drawerExpanded by remember { mutableStateOf(mode == PdfSecurityMode.PROTECT) }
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
                val pv = PdfToolHelper.renderPage(unlocked, 0, maxSide = 1280, forPrint = true)
                val sz = unlocked.length()
                withContext(Dispatchers.Main) {
                    readyFile = unlocked
                    fileName = name
                    pageCount = count
                    fileSizeBytes = sz
                    previewBmp = pv
                    wasEncrypted = !password.isNullOrEmpty()
                    showUnlockDialog = false
                    unlockError = null
                    lockedTempFile = null
                    zoom = 1f; pan = Offset.Zero
                    isBusy = false
                    EprintHaptics.confirm(view)
                    if (mode == PdfSecurityMode.UNLOCK && password.isNullOrEmpty()) {
                        EprintNotifier.notifyInfo("PDF is already unlocked")
                    }
                }
            } catch (_: PdfPasswordRequiredException) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    lockedTempFile = file
                    fileName = name
                    unlockError = null
                    showUnlockDialog = true
                }
            } catch (_: PdfWrongPasswordException) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    unlockError = "Wrong password — try again"
                    showUnlockDialog = true
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    showUnlockDialog = false
                    EprintNotifier.notifyError("Cannot open PDF")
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
                    val tmp = PdfToolHelper.copyToCache(ctx, uri, "sec")
                    withContext(Dispatchers.Main) { ingest(tmp, name, null) }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        isBusy = false
                        EprintNotifier.notifyError("Cannot read PDF")
                    }
                }
            }
        }
    }

    fun buildOutputToCache(): File {
        val src = readyFile ?: error("No PDF loaded")
        PDFBoxResourceLoader.init(ctx.applicationContext)
        return if (mode == PdfSecurityMode.UNLOCK) {
            val out = File(ctx.cacheDir, "Unlocked_PDF_${System.nanoTime()}.pdf")
            PDDocument.load(src).use { doc ->
                doc.isAllSecurityToBeRemoved = true
                doc.save(out)
            }
            out
        } else {
            val pw = newPassword.trim()
            if (pw.isEmpty()) error("Enter password")
            val out = File(ctx.cacheDir, "Protected_PDF_${System.nanoTime()}.pdf")
            PDDocument.load(src).use { doc ->
                val ap = AccessPermission().apply {
                    setCanPrint(allowPrint)
                    setCanExtractContent(allowCopy)
                    setCanModify(false)
                    setCanModifyAnnotations(false)
                    setCanAssembleDocument(false)
                }
                val spp = StandardProtectionPolicy(pw, pw, ap).apply {
                    encryptionKeyLength = 128
                }
                doc.protect(spp)
                doc.save(out)
            }
            out
        }
    }

    val canSave = readyFile != null && (
        mode == PdfSecurityMode.UNLOCK ||
            (newPassword.trim().isNotEmpty() && newPassword.trim() == confirmPassword.trim())
        )

    fun saveOutput() {
        if (!canSave) {
            if (mode == PdfSecurityMode.PROTECT && newPassword.trim() != confirmPassword.trim()) {
                EprintNotifier.notifyError("Passwords don't match")
            } else if (mode == PdfSecurityMode.PROTECT) {
                EprintNotifier.notifyError("Enter password first")
            }
            return
        }
        isBusy = true
        busyLabel = if (mode == PdfSecurityMode.UNLOCK) "Saving unlocked PDF..." else "Encrypting PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val out = buildOutputToCache()
                val label = if (mode == PdfSecurityMode.UNLOCK) {
                    "Unlocked_PDF_${System.currentTimeMillis()}.pdf"
                } else {
                    "Protected_PDF_${System.currentTimeMillis()}.pdf"
                }
                val uri = PdfToolHelper.savePdfFileToDownloads(ctx, out, label)
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintNotifier.notifyPdfSaved(savedUri = uri)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError("Export failed")
                }
            }
        }
    }

    fun shareOutput() {
        if (!canSave) return
        isBusy = true
        busyLabel = "Preparing PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val out = buildOutputToCache()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, out, "application/pdf", "Share PDF")
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintNotifier.notifyError("Share failed")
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
        PdfToolTopBar(
            title = if (mode == PdfSecurityMode.UNLOCK) "Unlock PDF" else "Protect PDF",
            subtitle = if (readyFile != null) {
                "$pageCount page(s) • ${PdfToolHelper.formatSize(fileSizeBytes)} • Lossless vector"
            } else {
                if (mode == PdfSecurityMode.UNLOCK) "Remove password permanently" else "Encrypt with password (128-bit)"
            },
            onBack = onBack
        )

        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val bmp = previewBmp
            if (readyFile == null) {
                PdfEmptyPicker(
                    icon = if (mode == PdfSecurityMode.UNLOCK) Icons.Default.LockOpen else Icons.Default.Lock,
                    gradient = if (mode == PdfSecurityMode.UNLOCK) listOf(Color(0xFFF59E0B), Color(0xFFD97706))
                    else listOf(Color(0xFFD97706), Color(0xFFB45309)),
                    heading = if (mode == PdfSecurityMode.UNLOCK) "Remove PDF Password" else "Lock PDF with Password",
                    description = if (mode == PdfSecurityMode.UNLOCK) {
                        "Open any password-locked e-Aadhaar, PAN, or bank PDF and save a 100% lossless unlocked copy."
                    } else {
                        "Set a strong password and print/copy permissions. Zero quality loss — original vectors untouched."
                    },
                    onPick = { pdfPicker.launch(arrayOf("application/pdf")) }
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxSize().padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF13242E),
                        border = BorderStroke(1.dp, if (mode == PdfSecurityMode.UNLOCK && wasEncrypted) Color(0xFF10B981) else Color(0xFF284656)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                if (mode == PdfSecurityMode.UNLOCK) Icons.Default.LockOpen else Icons.Default.Lock,
                                null,
                                tint = if (mode == PdfSecurityMode.UNLOCK) Color(0xFF34D399) else Color(0xFFFBBF24),
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(fileName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (mode == PdfSecurityMode.UNLOCK) {
                                        if (wasEncrypted) "Unlocked successfully • Ready to save" else "No password lock found"
                                    } else {
                                        "Ready to encrypt • $pageCount page(s)"
                                    },
                                    color = if (mode == PdfSecurityMode.UNLOCK && wasEncrypted) Color(0xFF34D399) else Color(0xFF94A3B8),
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                    }

                    if (bmp != null) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .clipToBounds()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF0A141A))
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
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = remember(bmp) { bmp.asImageBitmap() },
                                contentDescription = "PDF preview",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(8.dp)
                                    .graphicsLayer(
                                        scaleX = zoom,
                                        scaleY = zoom,
                                        translationX = pan.x,
                                        translationY = pan.y
                                    )
                                    .background(Color.White)
                                    .border(1.dp, Color(0xFFCBD5E1))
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
                drawerLabel = if (mode == PdfSecurityMode.UNLOCK) "100% lossless vector unlock" else "Password & Permissions",
                expandedContent = {
                    if (mode == PdfSecurityMode.PROTECT) {
                        Column(
                            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = newPassword,
                                onValueChange = { newPassword = it },
                                label = { Text("New Password", color = Color(0xFF2DD4BF)) },
                                singleLine = true,
                                visualTransformation = if (showNewPw) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showNewPw = !showNewPw }) {
                                        Icon(
                                            if (showNewPw) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            null,
                                            tint = Color(0xFF2DD4BF)
                                        )
                                    }
                                },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    focusedBorderColor = Color(0xFF2DD4BF),
                                    unfocusedBorderColor = Color(0xFF64748B)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = confirmPassword,
                                onValueChange = { confirmPassword = it },
                                label = { Text("Confirm Password", color = Color(0xFF2DD4BF)) },
                                singleLine = true,
                                visualTransformation = if (showNewPw) VisualTransformation.None else PasswordVisualTransformation(),
                                isError = confirmPassword.isNotEmpty() && newPassword.trim() != confirmPassword.trim(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    focusedBorderColor = Color(0xFF2DD4BF),
                                    unfocusedBorderColor = Color(0xFF64748B)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(
                                    onClick = { allowPrint = !allowPrint; EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (allowPrint) Color(0xFF0F766E) else Color(0xFF152A35),
                                    border = BorderStroke(1.dp, if (allowPrint) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                        Text(if (allowPrint) "Print: Allowed" else "Print: Blocked", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Surface(
                                    onClick = { allowCopy = !allowCopy; EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (allowCopy) Color(0xFF0F766E) else Color(0xFF152A35),
                                    border = BorderStroke(1.dp, if (allowCopy) Color(0xFF2DD4BF) else Color(0xFF284656)),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                        Text(if (allowCopy) "Copy: Allowed" else "Copy: Blocked", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    } else {
                        Text(
                            "Removes password protection permanently using lossless PDFBox — every font, vector line & QR stays 100% original.",
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp
                        )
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
                        Icon(if (mode == PdfSecurityMode.UNLOCK) Icons.Default.LockOpen else Icons.Default.Lock, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(if (mode == PdfSecurityMode.UNLOCK) "Save Unlocked PDF" else "Save Locked PDF", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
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
