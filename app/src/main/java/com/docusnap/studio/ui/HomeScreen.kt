package com.docusnap.studio.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class EprintTool(
    val id: String,
    val title: String,
    val subtitle: String,
    val category: String,
    val icon: ImageVector,
    val iconColor: Color,
    val isLive: Boolean = false
)

private val eprintTools = listOf(
    // CSC & Print Studio
    EprintTool("id_card_a4", "ID Card A4 Print", "Crop, scan & 300 DPI A4", "CSC & Print Studio", Icons.Default.Badge, Color(0xFF0F766E), isLive = true),
    EprintTool("eaadhaar_slicer", "e-Aadhaar Slicer", "Auto-snap bottom front/back", "CSC & Print Studio", Icons.Default.ContentCut, Color(0xFF0891B2), isLive = true),
    EprintTool("epan_slicer", "e-PAN Card Slicer", "Crop NSDL / UTI e-PAN PDF", "CSC & Print Studio", Icons.Default.CreditCard, Color(0xFF0284C7), isLive = true),
    EprintTool("evoter_slicer", "e-Voter Slicer", "Auto-snap e-EPIC cards", "CSC & Print Studio", Icons.Default.HowToVote, Color(0xFF0F766E), isLive = true),
    EprintTool("multi_card", "Multi-Card Sheet", "Multiple IDs on one A4", "CSC & Print Studio", Icons.Default.GridView, Color(0xFF0D9488)),
    EprintTool("xerox_clean", "Xerox B&W Cleaner", "Clean faded scans & shadows", "CSC & Print Studio", Icons.Default.AutoFixHigh, Color(0xFF475569)),
    EprintTool("bill_maker", "Bill / Receipt Maker", "Clean A4 invoice PDF", "CSC & Print Studio", Icons.Default.ReceiptLong, Color(0xFF16A34A)),

    // Photo & Form Studio
    EprintTool("bg_eraser", "Pro BG Eraser", "AI • Magic • Manual cutout", "Photo & Form Studio", Icons.Default.AutoAwesome, Color(0xFFFF6B35), isLive = true),
    EprintTool("passport_photo", "Passport Photo + BG", "6/row A4 & 5/row 4×6 grid", "Photo & Form Studio", Icons.Default.Face, Color(0xFFE11D48), isLive = true),
    EprintTool("kb_resizer", "Exact KB Resizer", "20 / 50 / 100 KB crisp output", "Photo & Form Studio", Icons.Default.PhotoSizeSelectLarge, Color(0xFF06B6D4)),
    EprintTool("photo_sign", "Photo + Sign Joiner", "Sarkari exam form strip", "Photo & Form Studio", Icons.Default.ViewAgenda, Color(0xFF10B981)),
    EprintTool("photo_dop", "Photo + Name & DOP", "Add name & date strip", "Photo & Form Studio", Icons.Default.PersonPin, Color(0xFFEC4899)),
    EprintTool("crop_rotate", "Free Crop & Rotate", "Pinch zoom, flip & ratios", "Photo & Form Studio", Icons.Default.CropRotate, Color(0xFF0EA5E9)),
    EprintTool("convert_exif", "Convert & EXIF Clean", "JPG/PNG/WebP & strip GPS", "Photo & Form Studio", Icons.Default.Transform, Color(0xFF9333EA)),
    EprintTool("qr_studio", "QR Code Studio", "Generate & live camera scan", "Photo & Form Studio", Icons.Default.QrCode2, Color(0xFF8B5CF6)),

    // PDF Suite
    EprintTool("pdf_unlock", "Unlock PDF", "Remove e-Aadhaar password", "PDF Suite", Icons.Default.LockOpen, Color(0xFFF59E0B)),
    EprintTool("pdf_lock", "Protect PDF", "Encrypt with password", "PDF Suite", Icons.Default.Lock, Color(0xFFD97706)),
    EprintTool("pdf_compress", "Compress PDF", "Vector-sharp smaller size", "PDF Suite", Icons.Default.Compress, Color(0xFFEF4444)),
    EprintTool("img_to_pdf", "Image to PDF", "300 DPI A4 PDF builder", "PDF Suite", Icons.Default.PictureAsPdf, Color(0xFFDC2626)),
    EprintTool("pdf_to_img", "PDF to HD Images", "Export 300 DPI pages", "PDF Suite", Icons.Default.Image, Color(0xFFE11D48)),
    EprintTool("pdf_merge", "Merge PDFs", "Combine & reorder PDFs", "PDF Suite", Icons.Default.CallMerge, Color(0xFFEA580C)),
    EprintTool("pdf_split", "Split / Extract", "Save selected pages", "PDF Suite", Icons.Default.CallSplit, Color(0xFFF97316)),
    EprintTool("pdf_sign", "Sign PDF", "Pad, resize, rotate & place", "PDF Suite", Icons.Default.Draw, Color(0xFF2563EB)),
    EprintTool("pdf_redact", "Mask & Blur Your Documents", "Auto & manual blur/pixelate/white", "PDF Suite", Icons.Default.Security, Color(0xFF00B894), isLive = true),
    EprintTool("pdf_rotate", "Rotate & Reorder", "Turn, sort or drop pages", "PDF Suite", Icons.Default.RotateRight, Color(0xFFB45309)),
    EprintTool("pdf_watermark", "Page No. & Watermark", "Number pages & text mark", "PDF Suite", Icons.Default.TextFields, Color(0xFF6366F1)),
    EprintTool("pdf_reader", "Fast PDF Reader", "Open, zoom & read PDFs", "PDF Suite", Icons.Default.MenuBook, Color(0xFF0F766E))
)

private val categoryOrder = listOf("CSC & Print Studio", "Photo & Form Studio", "PDF Suite")

private data class SavedDoc(
    val uri: Uri,
    val name: String,
    val mime: String,
    val sizeBytes: Long
)

@Composable
fun HomeScreen(
    isDark: Boolean,
    onToggleTheme: () -> Unit,
    onOpenTool: (String) -> Unit
) {
    val ctx = LocalContext.current
    var bottomTab by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    val cardBg = if (isDark) Color(0xFF13202E) else Color.White
    val cardBorder = if (isDark) Color(0xFF233647) else Color(0xFFE2E8F0)
    val accentTeal = Color(0xFF0F766E)
    val liveGreen = Color(0xFF10B981)

    Scaffold(
        containerColor = colors.background,
        bottomBar = {
            EprintBottomBar(
                items = listOf(
                    "Home" to Icons.Default.GridView,
                    "My Files" to Icons.Default.FolderCopy,
                    "Info" to Icons.Default.VerifiedUser
                ),
                selectedIndex = bottomTab,
                isDark = isDark,
                onSelect = { bottomTab = it }
            )
        }
    ) { pad ->
        when (bottomTab) {
            0 -> {
                val filtered = remember(search) {
                    val q = search.trim().lowercase()
                    if (q.isEmpty()) eprintTools
                    else eprintTools.filter {
                        it.title.lowercase().contains(q) ||
                            it.subtitle.lowercase().contains(q) ||
                            it.category.lowercase().contains(q)
                    }
                }
                LazyColumn(
                    modifier = Modifier.padding(pad).fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Header: Eprint + Privacy Safe Pill + Theme Toggle
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Eprint",
                                fontSize = 24.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (isDark) Color.White else Color(0xFF042F2E)
                            )
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = liveGreen.copy(alpha = if (isDark) 0.18f else 0.12f),
                                    border = BorderStroke(1.dp, liveGreen.copy(alpha = 0.35f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.VerifiedUser, null, tint = liveGreen, modifier = Modifier.size(13.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Privacy Safe", color = liveGreen, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                IconButton(onClick = onToggleTheme, modifier = Modifier.size(34.dp)) {
                                    Icon(
                                        imageVector = if (isDark) Icons.Default.LightMode else Icons.Default.DarkMode,
                                        contentDescription = "Toggle theme",
                                        tint = if (isDark) Color(0xFF2DD4BF) else accentTeal
                                    )
                                }
                            }
                        }
                    }

                    // Search Bar
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = cardBg,
                            border = BorderStroke(1.dp, cardBorder)
                        ) {
                            OutlinedTextField(
                                value = search,
                                onValueChange = { search = it },
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = { Text("Search tools...", fontSize = 14.sp) },
                                leadingIcon = { Icon(Icons.Default.Search, null, tint = colors.onSurfaceVariant) },
                                trailingIcon = {
                                    if (search.isNotEmpty()) {
                                        IconButton(onClick = { search = "" }) {
                                            Icon(Icons.Default.Close, contentDescription = "Clear")
                                        }
                                    }
                                },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = accentTeal,
                                    unfocusedBorderColor = Color.Transparent,
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent
                                )
                            )
                        }
                    }

                    if (search.isNotBlank()) {
                        items(filtered.chunked(2)) { pair ->
                            ToolCardRow(pair, cardBg, cardBorder, isDark) { tool ->
                                if (tool.isLive) onOpenTool(tool.id)
                                else Toast.makeText(ctx, "${tool.title} — coming next!", Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else {
                        categoryOrder.forEach { cat ->
                            val catTools = eprintTools.filter { it.category == cat }
                            item(key = "hdr_$cat") {
                                Text(
                                    text = cat,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.onBackground,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }
                            items(catTools.chunked(2), key = { row -> "${cat}_${row.first().id}" }) { pair ->
                                ToolCardRow(pair, cardBg, cardBorder, isDark) { tool ->
                                    if (tool.isLive) onOpenTool(tool.id)
                                    else Toast.makeText(ctx, "${tool.title} — coming next!", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(10.dp)) }
                }
            }

            1 -> MyEprintFilesTab(Modifier.padding(pad), ctx, cardBg, cardBorder)
            2 -> EprintInfoTab(Modifier.padding(pad), isDark, onToggleTheme, cardBg, cardBorder)
        }
    }
}

@Composable
private fun ToolCardRow(
    pair: List<EprintTool>,
    cardBg: Color,
    cardBorder: Color,
    isDark: Boolean,
    onClick: (EprintTool) -> Unit
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        pair.forEach { tool ->
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onClick(tool) },
                shape = RoundedCornerShape(16.dp),
                color = cardBg,
                shadowElevation = if (isDark) 0.dp else 2.dp,
                border = BorderStroke(
                    width = if (tool.isLive) 1.5.dp else 1.dp,
                    color = if (tool.isLive) Color(0xFF10B981).copy(alpha = 0.7f) else cardBorder
                )
            ) {
                Column(modifier = Modifier.padding(13.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        val isGlowShield = tool.id == "pdf_redact"
                        Box(
                            modifier = Modifier
                                .size(if (isGlowShield) 40.dp else 38.dp)
                                .background(
                                    brush = if (isGlowShield) {
                                        Brush.linearGradient(
                                            listOf(Color(0xFF00D2A0), Color(0xFF059669))
                                        )
                                    } else {
                                        Brush.linearGradient(
                                            listOf(
                                                if (tool.isLive) tool.iconColor else tool.iconColor.copy(alpha = 0.75f),
                                                if (tool.isLive) tool.iconColor else tool.iconColor.copy(alpha = 0.75f)
                                            )
                                        )
                                    },
                                    shape = RoundedCornerShape(12.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isGlowShield) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color.Transparent,
                                    border = BorderStroke(1.5.dp, Color(0xFF99F6E4).copy(alpha = 0.9f)),
                                    modifier = Modifier.fillMaxSize()
                                ) {}
                            }
                            Icon(tool.icon, contentDescription = tool.title, tint = Color.White, modifier = Modifier.size(21.dp))
                        }
                        if (!tool.isLive) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color(0xFF64748B).copy(alpha = 0.16f)
                            ) {
                                Text(
                                    text = "Soon",
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = tool.title,
                        fontSize = 13.sp,
                        lineHeight = 15.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = tool.subtitle,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (pair.size == 1) Spacer(Modifier.weight(1f))
    }
}

/**
 * Shared glossy, buttery-smooth Teal active-pill bottom bar used across HomeScreen & StudioScreen.
 * Active tab fills smoothly with rich Eprint teal + glowing top sheen; inactive tabs stay clean white/crisp.
 */
@Composable
internal fun EprintBottomBar(
    items: List<Pair<String, ImageVector>>,
    selectedIndex: Int,
    isDark: Boolean,
    onSelect: (Int) -> Unit
) {
    val barBg = if (isDark) Color(0xFF0A1922) else Color.White
    val topLine = if (isDark) Color(0xFF1F4454) else Color(0xFFD5E4E8)
    Surface(
        color = barBg,
        tonalElevation = 0.dp,
        shadowElevation = if (isDark) 0.dp else 6.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
            HorizontalDivider(thickness = 1.dp, color = topLine)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEachIndexed { idx, (label, icon) ->
                    val active = idx == selectedIndex
                    val pillColor by animateColorAsState(
                        targetValue = if (active) Color(0xFF0F766E) else Color.Transparent,
                        animationSpec = tween(150),
                        label = "barPillColor"
                    )
                    val borderColor by animateColorAsState(
                        targetValue = if (active) Color(0xFF2DD4BF).copy(alpha = 0.85f) else Color.Transparent,
                        animationSpec = tween(150),
                        label = "barPillBorder"
                    )
                    val contentColor by animateColorAsState(
                        targetValue = when {
                            active -> Color.White
                            isDark -> Color.White.copy(alpha = 0.86f)
                            else -> Color(0xFF334155)
                        },
                        animationSpec = tween(150),
                        label = "barItemTint"
                    )
                    Surface(
                        shape = RoundedCornerShape(13.dp),
                        color = pillColor,
                        border = if (active) BorderStroke(1.dp, borderColor) else null,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(13.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { onSelect(idx) }
                    ) {
                        Box(
                            modifier = Modifier
                                .background(
                                    if (active) {
                                        Brush.verticalGradient(
                                            listOf(
                                                Color(0xFF14B8A6).copy(alpha = 0.28f),
                                                Color.Transparent
                                            )
                                        )
                                    } else {
                                        Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
                                    }
                                )
                                .padding(vertical = 6.dp, horizontal = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = label,
                                    tint = contentColor,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = label,
                                    color = contentColor,
                                    fontSize = 10.5.sp,
                                    fontWeight = if (active) FontWeight.ExtraBold else FontWeight.SemiBold,
                                    maxLines = 1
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
private fun MyEprintFilesTab(modifier: Modifier, ctx: Context, cardBg: Color, cardBorder: Color) {
    val docs = remember { loadSavedEprintDocs(ctx) }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("My Files", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Text("Saved PDFs & prints in Download/Eprint and Pictures/Eprint", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (docs.isEmpty()) {
            item {
                Surface(shape = RoundedCornerShape(14.dp), color = cardBg, border = BorderStroke(1.dp, cardBorder), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(38.dp), tint = Color(0xFF0F766E))
                        Spacer(Modifier.height(8.dp))
                        Text("No saved files yet", fontWeight = FontWeight.Bold)
                        Text("Open ID Card A4 Print and tap A4 PDF or JPG to save.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            items(docs) { doc ->
                Surface(
                    onClick = {
                        try {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(doc.uri, doc.mime)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            ctx.startActivity(Intent.createChooser(intent, "Open with"))
                        } catch (_: Exception) {
                            Toast.makeText(ctx, "No app found to open this file.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    color = cardBg,
                    border = BorderStroke(1.dp, cardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(
                            if (doc.mime.contains("pdf")) Icons.Default.PictureAsPdf else Icons.Default.Image,
                            null,
                            tint = if (doc.mime.contains("pdf")) Color(0xFFDC2626) else Color(0xFF0F766E),
                            modifier = Modifier.size(28.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(doc.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${(doc.sizeBytes / 1024L).coerceAtLeast(1L)} KB", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private fun loadSavedEprintDocs(ctx: Context): List<SavedDoc> {
    val results = mutableListOf<SavedDoc>()
    val projection = arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.MIME_TYPE,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.RELATIVE_PATH
    )
    val queries = listOf(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI to "Download/Eprint",
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/Eprint"
    )
    for ((collection, folder) in queries) {
        try {
            ctx.contentResolver.query(
                collection,
                projection,
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("$folder%"),
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = Uri.withAppendedPath(collection, id.toString())
                    results.add(
                        SavedDoc(
                            uri = uri,
                            name = cursor.getString(nameCol) ?: "Eprint_File",
                            mime = cursor.getString(mimeCol) ?: "application/octet-stream",
                            sizeBytes = cursor.getLong(sizeCol)
                        )
                    )
                }
            }
        } catch (_: Exception) {}
    }
    return results
}

@Composable
private fun EprintInfoTab(
    modifier: Modifier,
    isDark: Boolean,
    onToggleTheme: () -> Unit,
    cardBg: Color,
    cardBorder: Color
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Info & Appearance", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
        }
        item {
            Surface(shape = RoundedCornerShape(14.dp), color = cardBg, border = BorderStroke(1.dp, cardBorder), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(if (isDark) Icons.Default.DarkMode else Icons.Default.LightMode, null, tint = Color(0xFF0F766E))
                        Column {
                            Text("Dark Theme", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(if (isDark) "Midnight Teal active" else "Pearl White active", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Switch(checked = isDark, onCheckedChange = { onToggleTheme() })
                }
            }
        }
        item {
            Surface(shape = RoundedCornerShape(14.dp), color = cardBg, border = BorderStroke(1.dp, cardBorder), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.VerifiedUser, null, tint = Color(0xFF10B981))
                        Text("Your Documents Stay Private", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                    Text(
                        "All your ID cards, photos, and PDFs are processed directly on your device. Files are saved to your phone storage only when you tap A4 PDF, JPG, or Print.",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        item {
            Text("Eprint v1.0", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
