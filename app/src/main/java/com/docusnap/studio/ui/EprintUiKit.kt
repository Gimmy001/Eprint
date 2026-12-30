package com.docusnap.studio.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File

/**
 * Lightweight reactive English / Hindi toggle persisted in SharedPreferences.
 */
object EprintLang {
    var isHindi by mutableStateOf(false)
        private set

    fun init(ctx: Context) {
        val prefs = ctx.getSharedPreferences("eprint_prefs", Context.MODE_PRIVATE)
        isHindi = prefs.getBoolean("lang_hi", false)
    }

    fun setHindi(ctx: Context, hindi: Boolean) {
        isHindi = hindi
        ctx.getSharedPreferences("eprint_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("lang_hi", hindi)
            .apply()
    }

    fun t(en: String, hi: String): String = if (isHindi) hi else en
}

/**
 * Subtle iPhone-like tactile feedback for magnetic guide snaps, toggles, and saves.
 */
object EprintHaptics {
    fun tick(view: View) {
        try {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        } catch (_: Exception) {}
    }

    fun confirm(view: View) {
        try {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        } catch (_: Exception) {}
    }
}

/**
 * Safe one-tap Share (WhatsApp / Gmail) and Quick Open helpers.
 */
object EprintShareHelper {
    fun shareCacheFile(ctx: Context, file: File, mime: String, chooserTitle: String = "Share via") {
        try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(intent, chooserTitle))
        } catch (e: Exception) {
            Toast.makeText(ctx, "Could not share: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun shareUri(ctx: Context, uri: Uri, mime: String, chooserTitle: String = "Share via") {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(intent, chooserTitle))
        } catch (e: Exception) {
            Toast.makeText(ctx, "Could not share: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun openUri(ctx: Context, uri: Uri, mime: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(intent, "Open with"))
        } catch (_: Exception) {
            Toast.makeText(ctx, "No app found to open this file.", Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * Reusable sleek collapsible bottom drawer with animated ^ / v chevron toggle.
 * Keeps tool previews big and clean while tucking secondary options neatly away!
 */
@Composable
fun EprintExpandableDrawer(
    expanded: Boolean,
    onToggle: () -> Unit,
    drawerLabel: String,
    modifier: Modifier = Modifier,
    expandedContent: @Composable ColumnScope.() -> Unit,
    primaryContent: @Composable RowScope.() -> Unit
) {
    val arrowRot by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(220),
        label = "chevronRot"
    )

    Surface(
        color = Color(0xFF0E1E28),
        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(
                listOf(
                    Color(0xFF2DD4BF).copy(alpha = if (expanded) 0.55f else 0.30f),
                    Color(0xFF1E3947)
                )
            )
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Top subtle handle + drawer toggle header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onToggle() }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = drawerLabel,
                    color = if (expanded) Color(0xFF2DD4BF) else Color(0xFF94A3B8),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Box(
                    modifier = Modifier
                        .width(34.dp)
                        .height(3.5.dp)
                        .background(Color(0xFF3A5A6A), RoundedCornerShape(999.dp))
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = if (expanded) EprintLang.t("Hide", "बंद करें") else EprintLang.t("More", "और"),
                        color = Color(0xFF2DD4BF),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowUp,
                        contentDescription = if (expanded) "Collapse options" else "Expand options",
                        tint = Color(0xFF2DD4BF),
                        modifier = Modifier.size(18.dp).rotate(arrowRot)
                    )
                }
            }

            // Expandable secondary controls panel
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(200)) + fadeOut(tween(140))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0B1820))
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    content = expandedContent
                )
            }

            // Always-visible compact primary action bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = primaryContent
            )
        }
    }
}
