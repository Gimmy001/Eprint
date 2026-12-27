package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
fun StudioScreen(cards: List<Bitmap?>, onPick: (Int) -> Unit, onScan: (Int) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var copies by rememberSaveable { mutableIntStateOf(1) }
    var cut by rememberSaveable { mutableStateOf(true) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var full by remember { mutableStateOf(false) }
    var move by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val ready = cards.any { it != null }
    val colors = MaterialTheme.colorScheme

    fun export(pdf: Boolean) {
        val snapshot = cards.toList(); val n = copies; val lines = cut
        busy = true
        scope.launch {
            val message = try {
                withContext(Dispatchers.IO) {
                    save(ctx, pdf) { if (pdf) writePdf(it, snapshot, n, lines) else writeJpg(it, snapshot, n, lines) }
                }
                if (pdf) "Saved to Download/DocuSnap" else "Saved to Pictures/DocuSnap"
            } catch (e: Exception) { "Could not save. Check free storage and try again." }
            busy = false
            Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
        }
    }

    Scaffold(bottomBar = {
        NavigationBar {
            listOf("Upload" to Icons.Default.Upload, "Sheet" to Icons.Default.Description, "Layout" to Icons.Default.GridView)
                .forEachIndexed { i, (name, icon) ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i; full = false },
                        icon = { Icon(icon, null) },
                        label = { Text(name, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Medium) }
                    )
                }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF151B2E)).clipToBounds()) {
                Canvas(Modifier.fillMaxSize().pointerInput(move) {
                    if (move) detectDragGestures { change, d -> change.consume(); pan += d }
                }) {
                    val step = 24.dp.toPx()
                    var x = 0f
                    while (x < size.width) { drawLine(Color(0x18FFFFFF), Offset(x, 0f), Offset(x, size.height)); x += step }
                    var y = 0f
                    while (y < size.height) { drawLine(Color(0x18FFFFFF), Offset(0f, y), Offset(size.width, y)); y += step }
                    val s = minOf(size.width / A4W, size.height / A4H) * .86f * zoom
                    drawIntoCanvas {
                        val c = it.nativeCanvas
                        c.save()
                        c.translate((size.width - A4W * s) / 2 + pan.x, (size.height - A4H * s) / 2 + pan.y)
                        c.scale(s, s)
                        drawSheet(c, cards, copies, cut)
                        c.restore()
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
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (tab) {
                    0 -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Front", "Back").forEachIndexed { i, side ->
                            val hasCard = cards[i] != null
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = colors.surfaceVariant.copy(alpha = 0.45f),
                                border = BorderStroke(
                                    1.dp,
                                    if (hasCard) Color(0xFF22C55E).copy(alpha = 0.7f) else colors.outline.copy(alpha = 0.45f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Icon(
                                                imageVector = if (i == 0) Icons.Default.CreditCard else Icons.Default.Badge,
                                                contentDescription = null,
                                                tint = colors.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = "$side Card",
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                            )
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = if (hasCard) Color(0xFF16A34A).copy(alpha = 0.18f) else colors.outline.copy(alpha = 0.16f)
                                        ) {
                                            Text(
                                                text = if (hasCard) "Added ✓" else "Empty",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (hasCard) Color(0xFF22C55E) else colors.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Button(
                                            onClick = { onPick(i) },
                                            shape = RoundedCornerShape(10.dp),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = Color(0xFF4F46E5),
                                                contentColor = Color.White
                                            ),
                                            modifier = Modifier.weight(1.25f)
                                        ) {
                                            Icon(Icons.Default.Crop, contentDescription = null, modifier = Modifier.size(17.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Gallery Crop", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        OutlinedButton(
                                            onClick = { onScan(i) },
                                            shape = RoundedCornerShape(10.dp),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                            border = BorderStroke(1.5.dp, Color(0xFF38BDF8)),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF38BDF8)),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Default.DocumentScanner, contentDescription = null, modifier = Modifier.size(17.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Auto Scan", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                                "A4 • 300 DPI • Card Size 85.6 × 54 mm",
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
                                        color = if (selected) Color(0xFF4F46E5) else colors.surface,
                                        border = BorderStroke(1.5.dp, if (selected) Color(0xFF818CF8) else colors.outline.copy(alpha = 0.5f)),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 12.dp),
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
                        }
                    }
                    else -> Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.ContentCut, contentDescription = null, tint = colors.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "Dashed Cutting Lines",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier.weight(1f)
                            )
                            Switch(cut, { cut = it })
                        }
                    }
                }
                // Crisp full-width boxed export bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { export(true) },
                        enabled = ready && !busy,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 11.dp),
                        modifier = Modifier.weight(1.25f)
                    ) {
                        Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("A4 PDF", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { export(false) },
                        enabled = ready && !busy,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.2.dp, if (ready && !busy) colors.primary else colors.outline.copy(alpha = 0.35f)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 11.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("JPG", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            val snapshot = cards.toList(); val n = copies; val lines = cut
                            printPdf(ctx) { writePdf(it, snapshot, n, lines) }
                        },
                        enabled = ready,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.2.dp, if (ready) colors.primary else colors.outline.copy(alpha = 0.35f)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 11.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Print", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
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
        color = if (active) Color(0xFF4F46E5) else Color(0xFF1E293B),
        border = BorderStroke(1.dp, if (active) Color(0xFF818CF8) else Color(0xFF334155))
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
