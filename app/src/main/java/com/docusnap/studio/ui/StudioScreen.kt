package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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
                    NavigationBarItem(tab == i, { tab = i; full = false }, { Icon(icon, null) }, label = { Text(name) })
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
                Surface(Modifier.align(Alignment.BottomCenter).padding(8.dp), shape = MaterialTheme.shapes.large) {
                    Row {
                        TextButton({ zoom = (zoom / 1.25f).coerceAtLeast(.5f) }) { Text("Zoom −") }
                        TextButton({ zoom = 1f; pan = Offset.Zero }) { Text("Fit") }
                        TextButton({ zoom = (zoom * 1.25f).coerceAtMost(6f) }) { Text("+") }
                        TextButton({ full = !full }) { Text("Full") }
                        TextButton({ move = !move }) { Text(if (move) "Move ✓" else "Move") }
                    }
                }
            }
            if (!full) Column(Modifier.padding(12.dp)) {
                when (tab) {
                    0 -> listOf("Front", "Back").forEachIndexed { i, side ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (cards[i] != null) "$side ✓" else side, Modifier.weight(1f))
                            TextButton({ onPick(i) }) { Text("Gallery + 4-corner crop") }
                            TextButton({ onScan(i) }) { Text("Auto scan") }
                        }
                    }
                    1 -> {
                        Text("A4, 300 DPI. Card size 85.6 × 54 mm. Copies per sheet:")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            (1..4).forEach { n -> FilterChip(copies == n, { copies = n }, { Text("$n") }) }
                        }
                    }
                    else -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Cutting lines", Modifier.weight(1f))
                        Switch(cut, { cut = it })
                    }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    Button({ export(true) }, enabled = ready && !busy) { Text("Download A4 PDF") }
                    OutlinedButton({ export(false) }, enabled = ready && !busy) { Text("Save JPG") }
                    OutlinedButton({
                        val snapshot = cards.toList(); val n = copies; val lines = cut
                        printPdf(ctx) { writePdf(it, snapshot, n, lines) }
                    }, enabled = ready) { Text("Print") }
                }
            }
        }
    }
}
