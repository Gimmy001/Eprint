package com.docusnap.studio.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.docusnap.studio.core.PdfPasswordRequiredException
import com.docusnap.studio.core.PdfWrongPasswordException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

internal object PdfToolHelper {

    fun queryName(ctx: Context, uri: Uri, fallback: String = "Document.pdf"): String {
        return try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) ?: fallback else fallback
            } ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }

    /**
     * Builds a clean user-friendly filename keeping the original base name and appending
     * `_<toolSuffix>` right before the extension — e.g. `Aadhar.pdf` -> `Aadhar_Unlocked.pdf`.
     * No timestamps; Android MediaStore auto-appends `(1)`, `(2)` on duplicate saves.
     */
    fun buildCleanOutputName(
        originalName: String?,
        toolSuffix: String,
        ext: String,
        fallbackBase: String = "Document"
    ): String {
        val cleanExt = ext.trim().removePrefix(".").lowercase().ifEmpty { "pdf" }
        val cleanSuffix = toolSuffix.trim().trim('_', ' ')
            .replace(Regex("[/\\\\:*?\"<>|]"), "_")
        val rawFile = (originalName ?: "").substringAfterLast('/').substringAfterLast('\\').trim()
        val withoutExt = if (rawFile.contains('.')) rawFile.substringBeforeLast('.') else rawFile
        val sanitized = withoutExt
            .replace(Regex("[/\\\\:*?\"<>|]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.', '_')
            .take(56)
            .trim(' ', '.', '_')
        val base = sanitized.ifEmpty { fallbackBase }
        val finalBase = if (cleanSuffix.isEmpty() || base.endsWith("_$cleanSuffix", ignoreCase = true)) {
            base
        } else {
            "${base}_${cleanSuffix}"
        }
        return "$finalBase.$cleanExt"
    }

    fun copyToCache(ctx: Context, uri: Uri, prefix: String): File {
        val out = File(ctx.cacheDir, "${prefix}_${System.nanoTime()}.pdf")
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            out.outputStream().use { input.copyTo(it) }
        } ?: error("Cannot read PDF")
        return out
    }

    fun openOrUnlock(ctx: Context, rawFile: File, password: String?): Pair<File, Int> {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        if (!password.isNullOrEmpty()) {
            val unlocked = File(ctx.cacheDir, "pdf_unlocked_${System.nanoTime()}.pdf")
            try {
                PDDocument.load(rawFile, password).use { doc ->
                    val count = doc.numberOfPages.coerceAtLeast(1)
                    doc.isAllSecurityToBeRemoved = true
                    doc.save(unlocked)
                    return unlocked to count
                }
            } catch (_: InvalidPasswordException) {
                unlocked.delete()
                throw PdfWrongPasswordException()
            } catch (e: Exception) {
                unlocked.delete()
                throw e
            }
        }
        val pfd = ParcelFileDescriptor.open(rawFile, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val renderer = try {
                PdfRenderer(pfd)
            } catch (_: SecurityException) {
                throw PdfPasswordRequiredException()
            }
            renderer.use { r -> return rawFile to r.pageCount.coerceAtLeast(1) }
        } finally {
            pfd.close()
        }
    }

    fun renderPage(
        file: File,
        pageIndex: Int,
        maxSide: Int = 1400,
        forPrint: Boolean = true
    ): Bitmap? {
        return try {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                PdfRenderer(pfd).use { r ->
                    if (pageIndex !in 0 until r.pageCount) return null
                    r.openPage(pageIndex).use { p ->
                        val pw = p.width.coerceAtLeast(1)
                        val ph = p.height.coerceAtLeast(1)
                        val ratio = maxSide.toFloat() / max(pw, ph).toFloat()
                        val tw = (pw * ratio).roundToInt().coerceAtLeast(64)
                        val th = (ph * ratio).roundToInt().coerceAtLeast(64)
                        val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                        AndroidCanvas(bmp).drawColor(AndroidColor.WHITE)
                        p.render(
                            bmp,
                            null,
                            null,
                            if (forPrint) PdfRenderer.Page.RENDER_MODE_FOR_PRINT else PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                        )
                        bmp
                    }
                }
            } finally {
                pfd.close()
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Render a PDF page at user-chosen DPI (300/600/900/1200) with automatic OOM-safe fallback.
     * Returns Pair(bitmap, actualDpiUsed).
     */
    fun renderPageAtDpi(
        file: File,
        pageIndex: Int,
        requestedDpi: Int
    ): Pair<Bitmap, Int>? {
        val candidates = listOf(requestedDpi, 900, 600, 450, 300).distinct().filter { it <= requestedDpi }
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            PdfRenderer(pfd).use { r ->
                if (pageIndex !in 0 until r.pageCount) return null
                r.openPage(pageIndex).use { p ->
                    val wIn = p.width.coerceAtLeast(1) / 72f
                    val hIn = p.height.coerceAtLeast(1) / 72f
                    for (tryDpi in candidates) {
                        val tw = (wIn * tryDpi).roundToInt().coerceAtLeast(100)
                        val th = (hIn * tryDpi).roundToInt().coerceAtLeast(100)
                        val pixels = tw.toLong() * th.toLong()
                        if (pixels > 42_000_000L && tryDpi > 300) continue
                        if (max(tw, th) > 6500 && tryDpi > 300) continue
                        try {
                            val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                            AndroidCanvas(bmp).drawColor(AndroidColor.WHITE)
                            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            return bmp to tryDpi
                        } catch (_: OutOfMemoryError) {
                            System.gc()
                        }
                    }
                    // Final ultra-safe fallback
                    val safeRatio = 2480f / max(p.width.coerceAtLeast(1), p.height.coerceAtLeast(1)).toFloat()
                    val tw = (p.width.coerceAtLeast(1) * safeRatio).roundToInt().coerceAtLeast(200)
                    val th = (p.height.coerceAtLeast(1) * safeRatio).roundToInt().coerceAtLeast(200)
                    val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                    AndroidCanvas(bmp).drawColor(AndroidColor.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    return bmp to 300
                }
            }
        } catch (_: Exception) {
            return null
        } finally {
            pfd.close()
        }
    }

    fun savePdfFileToDownloads(ctx: Context, srcFile: File, displayName: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Cannot create PDF")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                srcFile.inputStream().use { it.copyTo(out) }
            } ?: error("Cannot open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    fun saveImageBytesToGallery(ctx: Context, bytes: ByteArray, displayName: String, mime: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Cannot create image")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Cannot open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    fun injectJpegDpi(jpeg: ByteArray, dpi: Int): ByteArray {
        val safeDpi = dpi.coerceIn(72, 2400)
        val hi = ((safeDpi shr 8) and 0xFF).toByte()
        val lo = (safeDpi and 0xFF).toByte()
        if (jpeg.size >= 20 &&
            jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte() &&
            jpeg[2] == 0xFF.toByte() && jpeg[3] == 0xE0.toByte() &&
            jpeg[6] == 'J'.code.toByte() && jpeg[7] == 'F'.code.toByte() &&
            jpeg[8] == 'I'.code.toByte() && jpeg[9] == 'F'.code.toByte()
        ) {
            val out = jpeg.copyOf()
            out[13] = 1
            out[14] = hi; out[15] = lo
            out[16] = hi; out[17] = lo
            return out
        }
        if (jpeg.size >= 2 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) {
            val app0 = byteArrayOf(
                0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
                'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00,
                0x01, 0x01, 0x01, hi, lo, hi, lo, 0x00, 0x00
            )
            return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app0 + jpeg.copyOfRange(2, jpeg.size)
        }
        return jpeg
    }

    fun formatSize(bytes: Long): String {
        return if (bytes >= 1024L * 1024L) {
            String.format(Locale.US, "%.2f MB", bytes / (1024f * 1024f))
        } else {
            "${(bytes / 1024L).coerceAtLeast(1L)} KB"
        }
    }
}

@Composable
internal fun PdfToolTopBar(
    title: String,
    subtitle: String,
    onBack: () -> Unit,
    trailing: @Composable RowScope.() -> Unit = {}
) {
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
            Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = Color(0xFF2DD4BF), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

@Composable
internal fun PdfEmptyPicker(
    icon: ImageVector,
    gradient: List<Color>,
    heading: String,
    description: String,
    buttonLabel: String = EprintLang.t("Select PDF", "PDF चुनें"),
    onPick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.padding(28.dp)
    ) {
        Box(
            modifier = Modifier.size(80.dp).background(Brush.linearGradient(gradient), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(38.dp))
        }
        Text(heading, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
        Text(description, color = Color(0xFF94A3B8), fontSize = 12.5.sp, textAlign = TextAlign.Center)
        Button(
            onClick = onPick,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
        ) {
            Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(buttonLabel, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }
}

@Composable
internal fun PdfBusyPill(label: String) {
    Surface(shape = RoundedCornerShape(12.dp), color = Color(0xE60A141A), border = BorderStroke(1.dp, Color(0xFF2DD4BF))) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF2DD4BF))
            Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun PdfUnlockGlassDialog(
    fileName: String,
    passwordError: String?,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onUnlock: (String) -> Unit
) {
    var pw by remember { mutableStateOf("") }
    var showPw by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (!isBusy) { pw = ""; onDismiss() } }) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF13242E),
            border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(EprintLang.t("Unlock Protected PDF", "सुरक्षित PDF अनलॉक करें"), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                Text(fileName, color = Color(0xFF94A3B8), fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                OutlinedTextField(
                    value = pw,
                    onValueChange = { pw = it },
                    label = { Text(EprintLang.t("PDF Password", "PDF पासवर्ड"), color = Color(0xFF2DD4BF)) },
                    singleLine = true,
                    visualTransformation = if (showPw) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPw = !showPw }) {
                            Icon(
                                if (showPw) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showPw) "Hide" else "Show",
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
                passwordError?.let { Text(it, color = Color(0xFFF87171), fontSize = 11.sp) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { pw = ""; onDismiss() },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(EprintLang.t("Cancel", "रद्द करें"), color = Color(0xFFCBD5E1))
                    }
                    Button(
                        enabled = !isBusy && pw.isNotBlank(),
                        onClick = { onUnlock(pw.trim()) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(EprintLang.t("Unlock", "अनलॉक"), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
