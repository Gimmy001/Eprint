package com.docusnap.studio.ui

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

enum class EprintBannerKind {
    IMAGE,
    PDF
}

data class EprintBannerEvent(
    val id: Long,
    val message: String,
    val kind: EprintBannerKind,
    val savedUri: Uri? = null,
    val mime: String? = null
)

/**
 * Global lightweight notifier that triggers an iOS-style translucent teal
 * glossy glass pill from the top of the screen for all Image & PDF saves.
 * Tapping the banner opens the saved file directly when [savedUri] is provided!
 */
object EprintNotifier {
    internal var current by mutableStateOf<EprintBannerEvent?>(null)
    private var counter = 0L

    fun notifyImageSaved(savedUri: Uri? = null, mime: String = "image/jpeg") {
        counter += 1L
        current = EprintBannerEvent(
            id = counter,
            message = EprintLang.t("Image Saved Your Gallery", "इमेज गैलरी में सेव हो गई"),
            kind = EprintBannerKind.IMAGE,
            savedUri = savedUri,
            mime = mime
        )
    }

    fun notifyPdfSaved(savedUri: Uri? = null) {
        counter += 1L
        current = EprintBannerEvent(
            id = counter,
            message = EprintLang.t("PDF Saved to Downloads", "PDF डाउनलोड में सेव हो गई"),
            kind = EprintBannerKind.PDF,
            savedUri = savedUri,
            mime = "application/pdf"
        )
    }

    fun notifySaved(isPdf: Boolean, savedUri: Uri? = null) {
        if (isPdf) notifyPdfSaved(savedUri) else notifyImageSaved(savedUri)
    }

    internal fun dismiss(id: Long? = null) {
        if (id == null || current?.id == id) {
            current = null
        }
    }
}

/**
 * Mount once at the root of MainActivity so every tool gets the same
 * iPhone-style translucent teal glass confirmation banner from the top.
 */
@Composable
fun EprintGlassBannerHost() {
    val ctx = LocalContext.current
    val event = EprintNotifier.current
    var visible by remember { mutableStateOf(false) }
    var shownEvent by remember { mutableStateOf<EprintBannerEvent?>(null) }

    LaunchedEffect(event?.id) {
        if (event != null) {
            shownEvent = event
            visible = true
            delay(2800L)
            visible = false
            delay(320L)
            EprintNotifier.dismiss(event.id)
        } else {
            visible = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(top = 12.dp, start = 20.dp, end = 20.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        AnimatedVisibility(
            visible = visible && shownEvent != null,
            enter = slideInVertically(
                initialOffsetY = { -it - 40 },
                animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
            ) + fadeIn(tween(180)) + scaleIn(initialScale = 0.88f, animationSpec = tween(220)),
            exit = slideOutVertically(
                targetOffsetY = { -it - 30 },
                animationSpec = tween(280)
            ) + fadeOut(tween(260)) + scaleOut(targetScale = 0.92f, animationSpec = tween(260))
        ) {
            val item = shownEvent ?: return@AnimatedVisibility
            val shape = RoundedCornerShape(999.dp)

            Surface(
                shape = shape,
                color = Color.Transparent,
                border = BorderStroke(
                    width = 1.15.dp,
                    brush = Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = 0.62f),
                            Color(0xFF5EEAD4).copy(alpha = 0.40f),
                            Color(0xFF0D9488).copy(alpha = 0.25f)
                        )
                    )
                ),
                modifier = Modifier
                    .shadow(
                        elevation = 16.dp,
                        shape = shape,
                        ambientColor = Color(0xFF14B8A6),
                        spotColor = Color(0xFF0F766E)
                    )
                    .clip(shape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        visible = false
                        val uri = item.savedUri
                        val mime = item.mime
                        if (uri != null && mime != null) {
                            EprintShareHelper.openUri(ctx, uri, mime)
                        }
                    }
            ) {
                Box(
                    modifier = Modifier
                        .background(
                            brush = Brush.verticalGradient(
                                listOf(
                                    Color(0xD614B8A6),
                                    Color(0xCC0D9488),
                                    Color(0xC20F766E)
                                )
                            )
                        )
                ) {
                    // Subtle iOS glass specular top sheen
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color.White.copy(alpha = 0.30f),
                                    0.42f to Color.White.copy(alpha = 0.08f),
                                    0.46f to Color.Transparent,
                                    1.0f to Color(0xFF042F2E).copy(alpha = 0.14f)
                                )
                            )
                    )
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .background(Color.White.copy(alpha = 0.22f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (item.kind == EprintBannerKind.PDF) {
                                    Icons.Default.PictureAsPdf
                                } else {
                                    Icons.Default.CheckCircle
                                },
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Column {
                            Text(
                                text = item.message,
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.15.sp,
                                maxLines = 1
                            )
                            if (item.savedUri != null) {
                                Text(
                                    text = EprintLang.t("Tap to open", "खोलने के लिए टैप करें"),
                                    color = Color.White.copy(alpha = 0.85f),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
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
