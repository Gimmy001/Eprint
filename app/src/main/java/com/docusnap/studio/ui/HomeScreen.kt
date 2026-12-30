package com.docusnap.studio.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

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
    EprintTool("kb_resizer", "Photo Resizer & Compress", "MB to KB • HD sharp quality", "Photo & Form Studio", Icons.Default.PhotoSizeSelectLarge, Color(0xFF06B6D4), isLive = true),
    EprintTool("photo_sign", "Photo + Sign Joiner", "Sarkari exam form strip", "Photo & Form Studio", Icons.Default.ViewAgenda, Color(0xFF10B981), isLive = true),
    EprintTool("photo_dop", "Photo + Name & DOP", "Add name & date strip", "Photo & Form Studio", Icons.Default.PersonPin, Color(0xFFEC4899), isLive = true),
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
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var bottomTab by rememberSaveable { mutableIntStateOf(0) }
    var search by rememberSaveable { mutableStateOf("") }
    var lastBackPress by remember { mutableLongStateOf(0L) }
    val colors = MaterialTheme.colorScheme
    val cardBg = if (isDark) Color(0xFF13202E) else Color.White
    val cardBorder = if (isDark) Color(0xFF233647) else Color(0xFFE2E8F0)
    val accentTeal = Color(0xFF0F766E)
    val liveGreen = Color(0xFF10B981)

    // Smart Back navigation:
    // 1) My Files / Info tab -> jump back to Home tab
    // 2) Active search -> clear search
    // 3) Scrolled down on Home -> smooth scroll to top (double-tap exits safely)
    // 4) At Home top -> double-back exits app
    BackHandler {
        when {
            bottomTab != 0 -> bottomTab = 0
            search.isNotBlank() -> search = ""
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 -> {
                scope.launch { listState.animateScrollToItem(0) }
            }
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPress < 2000L) {
                    (ctx as? Activity)?.finish()
                } else {
                    lastBackPress = now
                    Toast.makeText(ctx, "Press back again to exit", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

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
                style = EprintBarStyle.GLASS_DOCK,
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
                    state = listState,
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

private fun lightenColor(c: Color, amount: Float): Color = Color(
    red = (c.red + (1f - c.red) * amount).coerceIn(0f, 1f),
    green = (c.green + (1f - c.green) * amount).coerceIn(0f, 1f),
    blue = (c.blue + (1f - c.blue) * amount).coerceIn(0f, 1f),
    alpha = c.alpha
)

private fun darkenColor(c: Color, amount: Float): Color = Color(
    red = (c.red * (1f - amount)).coerceIn(0f, 1f),
    green = (c.green * (1f - amount)).coerceIn(0f, 1f),
    blue = (c.blue * (1f - amount)).coerceIn(0f, 1f),
    alpha = c.alpha
)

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
            val iconBase = if (tool.id == "pdf_redact") Color(0xFF00B894) else tool.iconColor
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
                    color = if (tool.isLive) iconBase.copy(alpha = 0.78f) else cardBorder
                )
            ) {
                Column(modifier = Modifier.padding(13.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        val iconShape = RoundedCornerShape(12.dp)
                        val gradTop = lightenColor(iconBase, 0.30f)
                        val gradBot = darkenColor(iconBase, 0.16f)
                        val rimColor = lightenColor(iconBase, 0.56f)
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .then(
                                    if (tool.isLive) {
                                        Modifier.shadow(
                                            elevation = 6.dp,
                                            shape = iconShape,
                                            ambientColor = iconBase,
                                            spotColor = iconBase
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                                .clip(iconShape)
                                .background(
                                    brush = Brush.linearGradient(
                                        listOf(
                                            if (tool.isLive) gradTop else gradTop.copy(alpha = 0.78f),
                                            if (tool.isLive) iconBase else iconBase.copy(alpha = 0.78f),
                                            if (tool.isLive) gradBot else gradBot.copy(alpha = 0.78f)
                                        )
                                    ),
                                    shape = iconShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            // Subtle iOS-style top glossy glass sheen
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            0.0f to Color.White.copy(alpha = if (tool.isLive) 0.34f else 0.22f),
                                            0.44f to Color.White.copy(alpha = if (tool.isLive) 0.08f else 0.04f),
                                            0.50f to Color.Transparent
                                        )
                                    )
                            )
                            Surface(
                                shape = iconShape,
                                color = Color.Transparent,
                                border = BorderStroke(
                                    width = 1.25.dp,
                                    color = rimColor.copy(alpha = if (tool.isLive) 0.90f else 0.48f)
                                ),
                                modifier = Modifier.fillMaxSize()
                            ) {}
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

internal enum class EprintBarStyle {
    GLASS_DOCK,  // Reference #04: Floating frosted glass dock with glowing active chip (Home Screen)
    PILL_ACCENT  // Reference #02: Sleek floating bar with compact teal pill behind active icon only (Tool Windows)
}

/**
 * Shared buttery-smooth bottom navigation bar matching user's exact selected designs:
 * - GLASS_DOCK (#04): Home | My Files | Info
 * - PILL_ACCENT (#02): Upload | Sheet | Layout (and all editing tool windows)
 */
@Composable
internal fun EprintBottomBar(
    items: List<Pair<String, ImageVector>>,
    selectedIndex: Int,
    isDark: Boolean,
    style: EprintBarStyle = EprintBarStyle.GLASS_DOCK,
    onSelect: (Int) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        when (style) {
            EprintBarStyle.GLASS_DOCK -> {
                // #04 Glassmorphism Floating Dock
                val dockBg = if (isDark) {
                    Brush.horizontalGradient(
                        listOf(
                            Color(0xD6263A43),
                            Color(0xB8324B54),
                            Color(0xCC1E3139)
                        )
                    )
                } else {
                    Brush.horizontalGradient(
                        listOf(
                            Color(0xEBF1F8F9),
                            Color(0xF5FFFFFF),
                            Color(0xEBE8F4F5)
                        )
                    )
                }
                val dockBorder = if (isDark) {
                    Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = 0.42f),
                            Color(0xFF5EEAD4).copy(alpha = 0.25f)
                        )
                    )
                } else {
                    Brush.verticalGradient(
                        listOf(
                            Color(0xFF0F766E).copy(alpha = 0.26f),
                            Color(0xFF0F766E).copy(alpha = 0.14f)
                        )
                    )
                }
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color.Transparent,
                    shadowElevation = if (isDark) 8.dp else 6.dp,
                    border = BorderStroke(1.dp, dockBorder),
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(dockBg, RoundedCornerShape(18.dp))
                    ) {
                        // Subtle top diagonal frosted glass reflection
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(26.dp)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            Color.White.copy(alpha = if (isDark) 0.16f else 0.45f),
                                            Color.Transparent
                                        )
                                    )
                                )
                        )
                        Row(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            items.forEachIndexed { idx, (label, icon) ->
                                val active = idx == selectedIndex
                                val contentCol by animateColorAsState(
                                    targetValue = when {
                                        active -> Color.White
                                        isDark -> Color(0xFFD8E6E9)
                                        else -> Color(0xFF334155)
                                    },
                                    animationSpec = tween(140),
                                    label = "glassCol"
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) { onSelect(idx) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (active) {
                                        // Glowing translucent frosted glass active chip (#04)
                                        Surface(
                                            shape = RoundedCornerShape(13.dp),
                                            color = Color.Transparent,
                                            shadowElevation = 6.dp,
                                            border = BorderStroke(
                                                1.1.dp,
                                                Brush.verticalGradient(
                                                    listOf(
                                                        Color.White.copy(alpha = 0.85f),
                                                        Color(0xFF2DD4BF).copy(alpha = 0.85f)
                                                    )
                                                )
                                            ),
                                            modifier = Modifier.size(width = 62.dp, height = 46.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(
                                                        Brush.verticalGradient(
                                                            listOf(
                                                                Color.White.copy(alpha = 0.34f),
                                                                Color(0xFF0F766E).copy(alpha = 0.72f),
                                                                Color(0xFF14B8A6).copy(alpha = 0.88f)
                                                            )
                                                        )
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Column(
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    verticalArrangement = Arrangement.spacedBy(1.dp)
                                                ) {
                                                    Icon(icon, label, tint = Color.White, modifier = Modifier.size(20.dp))
                                                    Text(label, color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                                }
                                            }
                                        }
                                    } else {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Icon(icon, label, tint = contentCol, modifier = Modifier.size(20.dp))
                                            Text(label, color = contentCol, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            EprintBarStyle.PILL_ACCENT -> {
                // #02 Material 3 Pill Accent (compact teal capsule ONLY behind active icon + teal label!)
                val barBg = if (isDark) Color(0xFF0F212B) else Color.White
                val barBorder = if (isDark) Color(0xFF284857) else Color(0xFFD5E4E8)
                val activeTeal = if (isDark) Color(0xFF2DD4BF) else Color(0xFF0F766E)
                val activeCapsule = if (isDark) Color(0xFF134E4A).copy(alpha = 0.78f) else Color(0xFFCCFBF1)
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = barBg,
                    shadowElevation = if (isDark) 4.dp else 5.dp,
                    border = BorderStroke(1.dp, barBorder),
                    modifier = Modifier.fillMaxWidth().height(54.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        items.forEachIndexed { idx, (label, icon) ->
                            val active = idx == selectedIndex
                            val tintCol by animateColorAsState(
                                targetValue = when {
                                    active -> activeTeal
                                    isDark -> Color(0xFFD1DDE3)
                                    else -> Color(0xFF475569)
                                },
                                animationSpec = tween(140),
                                label = "pillTint"
                            )
                            val pillBg by animateColorAsState(
                                targetValue = if (active) activeCapsule else Color.Transparent,
                                animationSpec = tween(140),
                                label = "pillCapBg"
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) { onSelect(idx) },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(width = 48.dp, height = 26.dp)
                                        .background(pillBg, RoundedCornerShape(999.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(icon, label, tint = tintCol, modifier = Modifier.size(18.dp))
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = label,
                                    color = tintCol,
                                    fontSize = 10.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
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
    val prefs = remember { ctx.getSharedPreferences("eprint_prefs", Context.MODE_PRIVATE) }
    var hiddenUris by remember {
        mutableStateOf(prefs.getStringSet("hidden_my_files", emptySet())?.toSet() ?: emptySet())
    }
    var docs by remember(hiddenUris) {
        mutableStateOf(loadSavedEprintDocs(ctx, hiddenUris))
    }
    var showClearDialog by remember { mutableStateOf(false) }

    fun hideOne(uri: Uri) {
        val updated = hiddenUris + uri.toString()
        prefs.edit().putStringSet("hidden_my_files", updated).apply()
        hiddenUris = updated
        clearAppTempCache(ctx)
        Toast.makeText(ctx, "Removed from list (Gallery safe)", Toast.LENGTH_SHORT).show()
    }

    fun clearAllFromListAndCache() {
        val allNow = docs.map { it.uri.toString() }.toSet()
        val updated = hiddenUris + allNow
        prefs.edit().putStringSet("hidden_my_files", updated).apply()
        hiddenUris = updated
        clearAppTempCache(ctx)
        showClearDialog = false
        Toast.makeText(ctx, "List & app cache cleared (Gallery safe)", Toast.LENGTH_SHORT).show()
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("My Files", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        "Saved PDFs & prints in Download/Eprint and Pictures/Eprint",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (docs.isNotEmpty()) {
                    Surface(
                        onClick = { showClearDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFFEF4444).copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.45f))
                    ) {
                        Box(Modifier.padding(9.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.DeleteSweep,
                                contentDescription = "Clear all from list & cache",
                                tint = Color(0xFFEF4444),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
        if (docs.isEmpty()) {
            item {
                Surface(shape = RoundedCornerShape(14.dp), color = cardBg, border = BorderStroke(1.dp, cardBorder), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(38.dp), tint = Color(0xFF0F766E))
                        Spacer(Modifier.height(8.dp))
                        Text("No files in list", fontWeight = FontWeight.Bold)
                        Text(
                            "Saved files also stay safe in your Gallery & Download folder.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(docs, key = { it.uri.toString() }) { doc ->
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
                    Row(
                        Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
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
                        IconButton(
                            onClick = { hideOne(doc.uri) },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Remove from list",
                                tint = Color(0xFFEF4444).copy(alpha = 0.85f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear App List & Cache?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "This clears all items from Eprint's My Files list and frees temporary app cache.\n\nYour saved photos & PDFs in Phone Gallery and Download folder will stay 100% SAFE."
                )
            },
            confirmButton = {
                Button(
                    onClick = { clearAllFromListAndCache() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444), contentColor = Color.White)
                ) {
                    Text("Clear All", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/** Delete temporary app cache files while preserving active ID card draft slots. */
private fun clearAppTempCache(ctx: Context) {
    try {
        ctx.cacheDir?.listFiles()?.forEach { f ->
            if (f.name != "draft_0.jpg" && f.name != "draft_1.jpg") {
                if (f.isDirectory) f.deleteRecursively() else f.delete()
            }
        }
    } catch (_: Exception) {}
}

private fun loadSavedEprintDocs(ctx: Context, hiddenUris: Set<String> = emptySet()): List<SavedDoc> {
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
                    if (uri.toString() in hiddenUris) continue
                    results.add(
                        SavedDoc(
                            uri = uri,
                            name = cursor.getString(nameCol) ?: "Saved_File",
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
                        "All your ID cards, photos, and PDFs are processed directly on your device. Files are saved to your phone storage only when you tap Save or Print.",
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
