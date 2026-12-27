package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.docusnap.studio.core.isConvex
import com.docusnap.studio.core.warp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val filters = listOf(
    "Original" to null,
    "Grey" to floatArrayOf(.3f,.59f,.11f,0f,0f, .3f,.59f,.11f,0f,0f, .3f,.59f,.11f,0f,0f, 0f,0f,0f,1f,0f),
    "Bright" to floatArrayOf(1.25f,0f,0f,0f,-10f, 0f,1.25f,0f,0f,-10f, 0f,0f,1.25f,0f,-10f, 0f,0f,0f,1f,0f),
)

private fun inset(b: Bitmap): List<Offset> {
    val w = b.width.toFloat(); val h = b.height.toFloat()
    return listOf(Offset(w*.08f, h*.08f), Offset(w*.92f, h*.08f), Offset(w*.92f, h*.92f), Offset(w*.08f, h*.92f))
}

@Composable
fun CropScreen(source: Bitmap, onCancel: () -> Unit, onAuto: () -> Unit, onDone: (Bitmap) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var img by remember(source) { mutableStateOf(source) }
    var corners by remember(source) { mutableStateOf(inset(source)) }
    var history by remember(source) { mutableStateOf(listOf<List<Offset>>()) }
    var active by remember { mutableIntStateOf(-1) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var filter by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    BackHandler(onBack = onCancel)

    /** Screen = origin + bitmap point * scale */
    fun transform(w: Float, h: Float): Pair<Float, Offset> {
        val s = minOf(w / img.width, h / img.height) * .9f * zoom
        return s to Offset((w - img.width * s) / 2, (h - img.height * s) / 2) + pan
    }

    Scaffold(
        topBar = {
            Row(Modifier.fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
                TextButton({ zoom = (zoom / 1.25f).coerceAtLeast(1f); if (zoom == 1f) pan = Offset.Zero }) { Text("−") }
                Text("${(zoom * 100).toInt()}%")
                TextButton({ zoom = (zoom * 1.25f).coerceAtMost(6f) }) { Text("+") }
            }
        },
        bottomBar = {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp)) {
                TextButton(onCancel) { Text("Cancel") }
                TextButton({ corners = history.last(); history = history.dropLast(1) }, enabled = history.isNotEmpty()) { Text("Undo") }
                TextButton(onAuto) { Text("Auto-Detect") }
                TextButton({ filter = (filter + 1) % filters.size }) { Text("Filter: ${filters[filter].first}") }
                TextButton({
                    val h = img.height.toFloat()
                    val r = corners.map { Offset(h - it.y, it.x) }
                    img = Bitmap.createBitmap(img, 0, 0, img.width, img.height,
                        android.graphics.Matrix().apply { postRotate(90f) }, true)
                    corners = listOf(r[3], r[0], r[1], r[2])
                    history = emptyList(); pan = Offset.Zero
                }) { Text("Rotate") }
                Button(enabled = !busy, onClick = {
                    if (!isConvex(corners)) {
                        Toast.makeText(ctx, "Corners are crossed. Drag them into a box shape.", Toast.LENGTH_SHORT).show()
                    } else {
                        busy = true
                        scope.launch { onDone(withContext(Dispatchers.Default) { warp(img, corners, filters[filter].second) }) }
                    }
                }) { Text("Done ✓") }
            }
        },
    ) { pad ->
        val image = remember(img) { img.asImageBitmap() }
        Canvas(Modifier.padding(pad).fillMaxSize().clipToBounds().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val (s, o) = transform(size.width.toFloat(), size.height.toFloat())
                val near = (0..3).minBy { (o + corners[it] * s - down.position).getDistance() }
                active = if ((o + corners[near] * s - down.position).getDistance() < 40.dp.toPx()) near else -1
                var saved = false
                drag(down.id) { change ->
                    val d = change.positionChange()
                    change.consume()
                    val i = active
                    if (i < 0) pan += d else {
                        if (!saved) { history = history + listOf(corners); saved = true }
                        corners = corners.toMutableList().also {
                            val p = it[i] + d / s
                            it[i] = Offset(p.x.coerceIn(0f, img.width.toFloat()), p.y.coerceIn(0f, img.height.toFloat()))
                        }
                    }
                }
                active = -1
            }
        }) {
            val (s, o) = transform(size.width, size.height)
            val cf = filters[filter].second?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }
            withTransform({ translate(o.x, o.y); scale(s, s, Offset.Zero) }) { drawImage(image, colorFilter = cf) }
            val pts = corners.map { o + it * s }
            val quad = Path().apply {
                moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) }; close()
            }
            val accent = if (isConvex(corners)) Color(0xFF4F46E5) else Color.Red
            drawPath(quad, accent, style = Stroke(2.dp.toPx()))
            pts.forEach { drawCircle(Color.White, 11.dp.toPx(), it); drawCircle(accent, 8.dp.toPx(), it) }

            if (active >= 0) {
                val c = corners[active]
                val r = 60.dp.toPx()
                val gap = Offset(0f, 120.dp.toPx())
                var at = pts[active] - gap
                if (at.y < r) at = pts[active] + gap
                at = Offset(at.x.coerceIn(r, maxOf(r, size.width - r)), at.y)
                clipPath(Path().apply { addOval(Rect(at, r)) }) {
                    drawRect(Color.Black)
                    withTransform({
                        translate(at.x - c.x * s * 3, at.y - c.y * s * 3); scale(s * 3, s * 3, Offset.Zero)
                    }) { drawImage(image, colorFilter = cf) }
                }
                drawCircle(Color.White, r, at, style = Stroke(3.dp.toPx()))
                val x = Offset(16.dp.toPx(), 0f); val y = Offset(0f, 16.dp.toPx())
                drawLine(Color.Red, at - x, at + x, 1.dp.toPx())
                drawLine(Color.Red, at - y, at + y, 1.dp.toPx())
            }
        }
    }
}
