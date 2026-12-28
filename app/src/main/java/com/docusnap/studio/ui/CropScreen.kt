package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    var crosshairQuadLoupe by remember { mutableStateOf(true) }
    val colors = MaterialTheme.colorScheme
    BackHandler(onBack = onCancel)

    /** Screen = origin + bitmap point * scale */
    fun transform(w: Float, h: Float): Pair<Float, Offset> {
        val s = minOf(w / img.width, h / img.height) * .9f * zoom
        return s to Offset((w - img.width * s) / 2, (h - img.height * s) / 2) + pan
    }

    Scaffold(
        topBar = {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                Alignment.CenterVertically
            ) {
                Surface(
                    onClick = { zoom = (zoom / 1.25f).coerceAtLeast(1f); if (zoom == 1f) pan = Offset.Zero },
                    shape = RoundedCornerShape(10.dp),
                    color = colors.surfaceVariant,
                    border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.5f))
                ) {
                    Box(Modifier.padding(horizontal = 14.dp, vertical = 7.dp)) {
                        Icon(Icons.Default.ZoomOut, contentDescription = "Zoom out", modifier = Modifier.size(18.dp))
                    }
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.primaryContainer,
                    border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f))
                ) {
                    Text(
                        "${(zoom * 100).toInt()}%",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                    )
                }
                Surface(
                    onClick = { zoom = (zoom * 1.25f).coerceAtMost(6f) },
                    shape = RoundedCornerShape(10.dp),
                    color = colors.surfaceVariant,
                    border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.5f))
                ) {
                    Box(Modifier.padding(horizontal = 14.dp, vertical = 7.dp)) {
                        Icon(Icons.Default.ZoomIn, contentDescription = "Zoom in", modifier = Modifier.size(18.dp))
                    }
                }
                // Compact loupe style switch: + corner crosshair lines vs classic rounded-corner lens
                Surface(
                    onClick = {
                        crosshairQuadLoupe = !crosshairQuadLoupe
                        Toast.makeText(
                            ctx,
                            if (crosshairQuadLoupe) "Lens: + Corner Lines" else "Lens: Round Corner",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = if (crosshairQuadLoupe) Color(0xFF0F766E) else colors.surfaceVariant,
                    border = BorderStroke(
                        1.dp,
                        if (crosshairQuadLoupe) Color(0xFF2DD4BF) else colors.outline.copy(alpha = 0.5f)
                    )
                ) {
                    Box(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                        Icon(
                            if (crosshairQuadLoupe) Icons.Default.Add else Icons.Default.CropFree,
                            contentDescription = "Switch lens guide",
                            tint = if (crosshairQuadLoupe) Color.White else colors.onSurface,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        },
        bottomBar = {
            Surface(
                color = colors.surfaceVariant.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CropBoxButton("Cancel", Icons.Default.Close, enabled = true, modifier = Modifier.weight(1f), onClick = onCancel)
                    CropBoxButton(
                        "Undo",
                        Icons.AutoMirrored.Filled.Undo,
                        enabled = history.isNotEmpty(),
                        modifier = Modifier.weight(0.95f),
                        onClick = { corners = history.last(); history = history.dropLast(1) }
                    )
                    CropBoxButton("Auto", Icons.Default.DocumentScanner, enabled = true, modifier = Modifier.weight(0.95f), onClick = onAuto)
                    CropBoxButton(
                        filters[filter].first,
                        Icons.Default.Tune,
                        enabled = true,
                        modifier = Modifier.weight(1.05f),
                        onClick = { filter = (filter + 1) % filters.size }
                    )
                    CropBoxButton(
                        "Rotate",
                        Icons.Default.RotateRight,
                        enabled = true,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val h = img.height.toFloat()
                            val r = corners.map { Offset(h - it.y, it.x) }
                            img = Bitmap.createBitmap(img, 0, 0, img.width, img.height,
                                android.graphics.Matrix().apply { postRotate(90f) }, true)
                            corners = listOf(r[3], r[0], r[1], r[2])
                            history = emptyList(); pan = Offset.Zero
                        }
                    )
                    Button(
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 12.dp),
                        modifier = Modifier.weight(1.25f),
                        onClick = {
                            if (!isConvex(corners)) {
                                Toast.makeText(ctx, "Corners are crossed. Drag them into a box shape.", Toast.LENGTH_SHORT).show()
                            } else {
                                busy = true
                                scope.launch { onDone(withContext(Dispatchers.Default) { warp(img, corners, filters[filter].second) }) }
                            }
                        }
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Done", fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
                    }
                }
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
            val accent = if (isConvex(corners)) Color(0xFF0F766E) else Color.Red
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
                    }) {
                        drawImage(image, colorFilter = cf)
                        if (crosshairQuadLoupe) {
                            val zQuad = Path().apply {
                                moveTo(corners[0].x, corners[0].y)
                                corners.drop(1).forEach { lineTo(it.x, it.y) }
                                close()
                            }
                            drawPath(zQuad, Color.White, style = Stroke(3.2.dp.toPx() / (s * 3)))
                            drawPath(zQuad, accent, style = Stroke(1.8.dp.toPx() / (s * 3)))
                        }
                    }
                    if (crosshairQuadLoupe) {
                        // Full-diameter crisp thin + crosshair right through exact corner vertex
                        drawLine(Color(0xCC2DD4BF), Offset(at.x - r, at.y), Offset(at.x + r, at.y), 1.dp.toPx())
                        drawLine(Color(0xCC2DD4BF), Offset(at.x, at.y - r), Offset(at.x, at.y + r), 1.dp.toPx())
                    }
                }
                drawCircle(Color.White, r, at, style = Stroke(3.dp.toPx()))
                if (!crosshairQuadLoupe) {
                    val x = Offset(16.dp.toPx(), 0f); val y = Offset(0f, 16.dp.toPx())
                    drawLine(Color.Red, at - x, at + x, 1.dp.toPx())
                    drawLine(Color.Red, at - y, at + y, 1.dp.toPx())
                }
            }
        }
    }
}

@Composable
private fun CropBoxButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(11.dp),
        color = if (enabled) colors.surface else colors.surface.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, if (enabled) colors.outline.copy(alpha = 0.55f) else colors.outline.copy(alpha = 0.25f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.35f),
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.35f),
                maxLines = 1
            )
        }
    }
}
