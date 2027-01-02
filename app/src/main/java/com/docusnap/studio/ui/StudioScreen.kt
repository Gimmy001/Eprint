package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.docusnap.studio.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun StudioScreen(
    cards: List<Bitmap?>,
    onPick: (Int) -> Unit,
    onScan: (Int) -> Unit,
    onBack: () -> Unit = {},
    title: String = "ID Card A4 Print",
    initialDpi: Int = 300
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var copies by rememberSaveable { mutableIntStateOf(1) }
    var dpi by rememberSaveable { mutableIntStateOf(initialDpi) }
    var cut by rememberSaveable { mutableStateOf(true) }
    var roundCorners by rememberSaveable { mutableStateOf(false) }
    var largeFill by rememberSaveable { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var full by remember { mutableStateOf(false) }
    var move by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val ready = cards.any { it != null }
    val colors = MaterialTheme.colorScheme
    BackHandler(onBack = onBack)

    fun export(pdf: Boolean) {
        val snapshot = cards.toList(); val n = copies; val lines = cut; val fill = largeFill; val selDpi = dpi; val rounded = roundCorners
        busy = true
        scope.launch {
            val savedUri = try {
                withContext(Dispatchers.IO) {
                    save(ctx, pdf) {
                        if (pdf) writePdfLossless(ctx, it, snapshot, n, lines, fill, rounded)
                        else writeJpg(it, snapshot, n, lines, fill, selDpi, rounded)
                    }
                }
            } catch (_: Exception) { null }
            busy = false
            if (savedUri != null) {
                EprintNotifier.notifySaved(isPdf = pdf, savedUri = savedUri)
            } else {
                EprintNotifier.notifyError("Save failed")
            }
        }
    }

    fun shareSheetPdf() {
        val snapshot = cards.toList(); val n = copies; val lines = cut; val fill = largeFill; val rounded = roundCorners
        busy = true
        scope.launch(Dispatchers.IO) {
            try {
                val tmp = java.io.File(ctx.cacheDir, "ID_Card_Share_${System.nanoTime()}.pdf")
                tmp.outputStream().use { writePdfLossless(ctx, it, snapshot, n, lines, fill, rounded) }
                withContext(Dispatchers.Main) {
                    busy = false
                    EprintShareHelper.shareCacheFile(ctx, tmp, "application/pdf", "Share A4 PDF")
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    busy = false
                    EprintNotifier.notifyError("Share failed")
                }
            }
        }
    }

    Scaffold(bottomBar = {
        EprintBottomBar(
            items = listOf(
                "Upload" to Icons.Default.Upload,
                "Sheet" to Icons.Default.Description,
                "Layout" to Icons.Default.GridView
            ),
            selectedIndex = tab,
            isDark = colors.background.luminance() < 0.5f,
            style = EprintBarStyle.PILL_ACCENT,
            onSelect = { tab = it; full = false }
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF0B2222)).clipToBounds()) {
                Canvas(Modifier.fillMaxSize().pointerInput(move) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        val vw = size.width.toFloat()
                        val vh = size.height.toFloat()
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size >= 2) {
                                val z = event.calculateZoom()
                                val p = event.calculatePan()
                                val oldZ = zoom
                                val newZ = (zoom * z).coerceIn(0.6f, 6f)
                                val cent = event.calculateCentroid(useCurrent = true)
                                val adj = (cent - Offset(vw / 2f, vh / 2f) - pan) * (1f - newZ / oldZ)
                                zoom = newZ
                                pan = if (newZ <= 1.01f && z < 1f) Offset.Zero else pan + p + adj
                                event.changes.forEach { it.consume() }
                            } else if (pressed.size == 1 && (move || zoom > 1.02f)) {
                                val ch = pressed.first()
                                val d = ch.position - ch.previousPosition
                                pan += d
                                ch.consume()
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }) {
                    val step = 24.dp.toPx()
                    var x = 0f
                    while (x < size.width) { drawLine(Color(0x16FFFFFF), Offset(x, 0f), Offset(x, size.height)); x += step }
                    var y = 0f
                    while (y < size.height) { drawLine(Color(0x16FFFFFF), Offset(0f, y), Offset(size.width, y)); y += step }
                    val s = minOf(size.width / A4W, size.height / A4H) * .86f * zoom
                    drawIntoCanvas {
                        val c = it.nativeCanvas
                        c.save()
                        c.translate((size.width - A4W * s) / 2 + pan.x, (size.height - A4H * s) / 2 + pan.y)
                        c.scale(s, s)
                        drawSheet(c, cards, copies, cut, largeFill, roundCorners)
                        c.restore()
                    }
                }
                // Compact floating Back + Tool label pill at top-left
                Surface(
                    onClick = onBack,
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xCC0F172A),
                    border = BorderStroke(1.dp, Color(0xFF334155)),
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White, modifier = Modifier.size(16.dp))
                        Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                // Crisp boxed floating preview toolbar
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xE60F172A),
                    border = BorderStroke(1.dp, Color(0xFF334155))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MiniBoxButton("−", Icons.Default.ZoomOut, active = false) { zoom = (zoom / 1.25f).coerceAtLeast(.5f) }
                        MiniBoxButton("Fit", Icons.Default.FitScreen, active = false) { zoom = 1f; pan = Offset.Zero }
                        MiniBoxButton("+", Icons.Default.ZoomIn, active = false) { zoom = (zoom * 1.25f).coerceAtMost(6f) }
                        MiniBoxButton("Full", if (full) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, active = full) { full = !full }
                        MiniBoxButton("Move", Icons.Default.OpenWith, active = move) { move = !move }
                    }
                }
            }
            if (!full) Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                when (tab) {
                    0 -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Front", "Back").forEachIndexed { i, side ->
                            val hasCard = cards[i] != null
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.surfaceVariant.copy(alpha = 0.45f),
                                border = BorderStroke(
                                    1.dp,
                                    if (hasCard) Color(0xFF10B981).copy(alpha = 0.75f) else colors.outline.copy(alpha = 0.45f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                            Icon(
                                                imageVector = if (i == 0) Icons.Default.CreditCard else Icons.Default.Badge,
                                                contentDescription = null,
                                                tint = colors.primary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = if (i == 0) EprintLang.t("Front Card", "फ़्रंट कार्ड") else EprintLang.t("Back Card", "बैक कार्ड"),
                                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                                            )
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = if (hasCard) Color(0xFF10B981).copy(alpha = 0.18f) else colors.outline.copy(alpha = 0.16f)
                                        ) {
                                            Text(
                                                text = if (hasCard) EprintLang.t("Added ✓", "जुड़ गया ✓") else EprintLang.t("Empty", "खाली"),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (hasCard) Color(0xFF10B981) else colors.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                                    ) {
                                        Button(
                                            onClick = { onPick(i) },
                                            shape = RoundedCornerShape(9.dp),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 7.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = Color(0xFF0F766E),
                                                contentColor = Color.White
                                            ),
                                            modifier = Modifier.weight(1.15f).heightIn(min = 34.dp)
                                        ) {
                                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(5.dp))
                                            Text(EprintLang.t("Add Gallery", "गैलरी से चुनें"), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        OutlinedButton(
                                            onClick = { onScan(i) },
                                            shape = RoundedCornerShape(9.dp),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 7.dp),
                                            border = BorderStroke(1.3.dp, Color(0xFF06B6D4)),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF06B6D4)),
                                            modifier = Modifier.weight(1f).heightIn(min = 34.dp)
                                        ) {
                                            Icon(Icons.Default.DocumentScanner, contentDescription = null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(5.dp))
                                            Text(EprintLang.t("Auto Scan", "ऑटो स्कैन"), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    1 -> Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                if (largeFill) "A4 • $dpi DPI (${PdfCardSlicerEngine.sheetPixelLabel(dpi)}) • Large Print"
                                else "A4 • $dpi DPI (${PdfCardSlicerEngine.sheetPixelLabel(dpi)}) • 85.6 × 54 mm",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurfaceVariant
                            )
                            Text("Copies per Sheet", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                (1..4).forEach { n ->
                                    val selected = copies == n
                                    Surface(
                                        onClick = { copies = n },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) Color(0xFF0F766E) else colors.surface,
                                        border = BorderStroke(1.5.dp, if (selected) Color(0xFF2DD4BF) else colors.outline.copy(alpha = 0.5f)),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 10.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "$n",
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 15.sp,
                                                color = if (selected) Color.White else colors.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                            Text("Print Quality (DPI)", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(300, 600, 900, 1200).forEach { d ->
                                    val selected = dpi == d
                                    Surface(
                                        onClick = { dpi = d },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) Color(0xFFF59E0B) else colors.surface,
                                        border = BorderStroke(1.2.dp, if (selected) Color(0xFFFDE68A) else colors.outline.copy(alpha = 0.5f)),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "$d",
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 12.5.sp,
                                                color = if (selected) Color(0xFF1C1917) else colors.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = colors.surfaceVariant.copy(alpha = 0.45f),
                            border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Card Size on A4", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(false to "Exact 85.6×54mm", true to "Large (Tight Margins)").forEach { (isLarge, label) ->
                                        val selected = largeFill == isLarge
                                        Surface(
                                            onClick = { largeFill = isLarge },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (selected) Color(0xFF0F766E) else colors.surface,
                                            border = BorderStroke(1.2.dp, if (selected) Color(0xFF2DD4BF) else colors.outline.copy(alpha = 0.45f)),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Box(Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = label,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (selected) Color.White else colors.onSurface,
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
                // Single-tap toggles visible on all tabs (Cut Line ON/OFF & CR-80 Round 3.18mm ON/OFF)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Surface(
                        onClick = { cut = !cut },
                        shape = RoundedCornerShape(9.dp),
                        color = if (cut) Color(0xFF0F766E) else colors.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(
                            if (cut) 1.3.dp else 1.dp,
                            if (cut) Color(0xFF2DD4BF) else colors.outline.copy(alpha = 0.45f)
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                Icons.Default.ContentCut,
                                contentDescription = null,
                                tint = if (cut) Color.White else colors.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (cut) "Cut Line: ON" else "Cut Line: OFF",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (cut) Color.White else colors.onSurface,
                                maxLines = 1
                            )
                        }
                    }
                    Surface(
                        onClick = { roundCorners = !roundCorners },
                        shape = RoundedCornerShape(9.dp),
                        color = if (roundCorners) Color(0xFF0F766E) else colors.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(
                            if (roundCorners) 1.3.dp else 1.dp,
                            if (roundCorners) Color(0xFF2DD4BF) else colors.outline.copy(alpha = 0.45f)
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                Icons.Default.RoundedCorner,
                                contentDescription = null,
                                tint = if (roundCorners) Color.White else colors.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (roundCorners) "Round 3.18mm" else "Square Corners",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (roundCorners) Color.White else colors.onSurface,
                                maxLines = 1
                            )
                        }
                    }
                }
                // Crisp full-width boxed export bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Button(
                        onClick = { export(true) },
                        enabled = ready && !busy,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1.25f).heightIn(min = 38.dp)
                    ) {
                        Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("A4 PDF", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { export(false) },
                        enabled = ready && !busy,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.2.dp, if (ready && !busy) Color(0xFF0F766E) else colors.outline.copy(alpha = 0.35f)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 38.dp)
                    ) {
                        Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("JPG", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            val snapshot = cards.toList(); val n = copies; val lines = cut; val fill = largeFill; val selDpi = dpi; val rounded = roundCorners
                            printPdf(ctx, selDpi) { writePdf(it, snapshot, n, lines, fill, rounded) }
                        },
                        enabled = ready,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.2.dp, if (ready) Color(0xFF0F766E) else colors.outline.copy(alpha = 0.35f)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(0.95f).heightIn(min = 38.dp)
                    ) {
                        Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Print", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    Surface(
                        onClick = { if (ready && !busy) shareSheetPdf() },
                        shape = RoundedCornerShape(10.dp),
                        color = if (ready && !busy) Color(0xFF0F766E).copy(alpha = 0.14f) else Color.Transparent,
                        border = BorderStroke(1.2.dp, if (ready && !busy) Color(0xFF0F766E) else colors.outline.copy(alpha = 0.35f)),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Share, contentDescription = "Share PDF", tint = if (ready && !busy) Color(0xFF0F766E) else colors.outline.copy(alpha = 0.5f), modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniBoxButton(
    label: String,
    icon: ImageVector,
    active: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(9.dp),
        color = if (active) Color(0xFF0F766E) else Color(0xFF1E293B),
        border = BorderStroke(1.dp, if (active) Color(0xFF2DD4BF) else Color(0xFF334155))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(14.dp))
            Text(label, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
        }
    }
}
