package com.docusnap.studio

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.docusnap.studio.core.SlicerCardType
import com.docusnap.studio.core.loadBitmap
import com.docusnap.studio.scan.rememberScanner
import com.docusnap.studio.ui.BgRemoverScreen
import com.docusnap.studio.ui.CropScreen
import com.docusnap.studio.ui.EprintGlassBannerHost
import com.docusnap.studio.ui.EprintLang
import com.docusnap.studio.ui.FreeCropRotateScreen
import com.docusnap.studio.ui.HomeScreen
import com.docusnap.studio.ui.ImageToPdfScreen
import com.docusnap.studio.ui.KbResizerScreen
import com.docusnap.studio.ui.MultiCardScreen
import com.docusnap.studio.ui.PassportPhotoScreen
import com.docusnap.studio.ui.PdfCardSlicerScreen
import com.docusnap.studio.ui.PdfCombineMode
import com.docusnap.studio.ui.PdfCompressScreen
import com.docusnap.studio.ui.PdfEditScreen
import com.docusnap.studio.ui.PdfMergeSplitScreen
import com.docusnap.studio.ui.PdfOrganizeScreen
import com.docusnap.studio.ui.PdfReaderScreen
import com.docusnap.studio.ui.PdfSecurityMode
import com.docusnap.studio.ui.PdfSecurityScreen
import com.docusnap.studio.ui.PdfSignScreen
import com.docusnap.studio.ui.PdfToImagesScreen
import com.docusnap.studio.ui.PdfWatermarkScreen
import com.docusnap.studio.ui.PhotoDopScreen
import com.docusnap.studio.ui.PhotoSignScreen
import com.docusnap.studio.ui.QrStudioScreen
import com.docusnap.studio.ui.RedactScreen
import com.docusnap.studio.ui.StudioScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EprintLang.init(this)
        val cacheDirRef = cacheDir
        Thread {
            try {
                cacheDirRef.listFiles()?.forEach { f ->
                    val n = f.name
                    if (f.isFile && n != "draft_0.jpg" && n != "draft_1.jpg") {
                        val staleTemp = n.startsWith("slicer_src_") ||
                            n.startsWith("slicer_unlocked_") ||
                            n.startsWith("pdf_unlocked_") ||
                            n.startsWith("Merged_PDF_") ||
                            n.startsWith("Split_PDF_") ||
                            n.startsWith("Multi_Card_Share_") ||
                            n.startsWith("Image_to_PDF_Share_") ||
                            n.startsWith("Cropped_Share_") ||
                            n.contains("_cam_")
                        if (staleTemp) f.delete()
                    }
                }
            } catch (_: Exception) {}
        }.start()
        val prefs = getSharedPreferences("eprint_prefs", Context.MODE_PRIVATE)
        setContent {
            val sysDark = isSystemInDarkTheme()
            var isDark by remember {
                mutableStateOf(if (prefs.contains("dark_mode")) prefs.getBoolean("dark_mode", sysDark) else sysDark)
            }
            val colors = if (isDark) {
                darkColorScheme(
                    primary = Color(0xFF2DD4BF),
                    onPrimary = Color(0xFF042F2E),
                    background = Color(0xFF0A141D),
                    surface = Color(0xFF13202E),
                    surfaceVariant = Color(0xFF1B2B3A),
                    onBackground = Color(0xFFF1F5F9),
                    onSurface = Color(0xFFF1F5F9)
                )
            } else {
                lightColorScheme(
                    primary = Color(0xFF0F766E),
                    onPrimary = Color.White,
                    background = Color(0xFFF4F7F9),
                    surface = Color.White,
                    surfaceVariant = Color(0xFFE6EEF1),
                    onBackground = Color(0xFF0F172A),
                    onSurface = Color(0xFF0F172A)
                )
            }
            MaterialTheme(colors) {
                Box(modifier = Modifier.fillMaxSize()) {
                    App(
                        isDark = isDark,
                        onToggleTheme = {
                            isDark = !isDark
                            prefs.edit().putBoolean("dark_mode", isDark).apply()
                        }
                    )
                    EprintGlassBannerHost()
                }
            }
        }
    }
}

@Composable
private fun App(
    isDark: Boolean,
    onToggleTheme: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val holder = rememberSaveableStateHolder()
    fun draft(i: Int) = File(ctx.cacheDir, "draft_$i.jpg")
    val cards = remember {
        mutableStateListOf<Bitmap?>(*Array(2) { BitmapFactory.decodeFile(draft(it).path) })
    }
    var activeTool by rememberSaveable { mutableStateOf("home") } // "home" or "id_card_a4"
    var slot by rememberSaveable { mutableIntStateOf(0) }
    var pendingScanSlot by rememberSaveable { mutableIntStateOf(0) }
    var cropping by remember { mutableStateOf<Bitmap?>(null) }

    fun put(i: Int, b: Bitmap) {
        cards[i] = b
        cropping = null
        scope.launch(Dispatchers.IO) {
            try {
                draft(i).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 96, it) }
            } catch (_: Exception) {}
        }
    }
    fun open(uri: Uri, then: (Bitmap) -> Unit) = scope.launch {
        try {
            then(withContext(Dispatchers.IO) { loadBitmap(ctx, uri) })
        } catch (e: Exception) {
            com.docusnap.studio.ui.EprintNotifier.notifyError("Cannot open image")
        }
    }

    val scan = rememberScanner { uri ->
        val target = pendingScanSlot
        open(uri) { put(target, it) }
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) open(uri) { cropping = it }
    }

    val source = cropping
    when {
        source != null -> {
            CropScreen(source, onCancel = { cropping = null }, onAuto = scan, onDone = { put(slot, it) })
        }
        activeTool == "id_card_a4" -> {
            holder.SaveableStateProvider("studio") {
                StudioScreen(
                    cards = cards,
                    onPick = { slot = it; picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                    onScan = { slot = it; pendingScanSlot = it; scan() },
                    onBack = { activeTool = "home" },
                    title = EprintLang.t("ID Card A4 Print", "ID कार्ड A4 प्रिंट")
                )
            }
        }
        activeTool == "bg_eraser" -> {
            BgRemoverScreen(onBack = { activeTool = "home" })
        }
        activeTool == "passport_photo" -> {
            PassportPhotoScreen(onBack = { activeTool = "home" })
        }
        activeTool == "eaadhaar_slicer" -> {
            PdfCardSlicerScreen(SlicerCardType.AADHAAR, onBack = { activeTool = "home" })
        }
        activeTool == "epan_slicer" -> {
            PdfCardSlicerScreen(SlicerCardType.PAN, onBack = { activeTool = "home" })
        }
        activeTool == "evoter_slicer" -> {
            PdfCardSlicerScreen(SlicerCardType.VOTER, onBack = { activeTool = "home" })
        }
        activeTool == "multi_card" -> {
            MultiCardScreen(onBack = { activeTool = "home" })
        }
        activeTool == "pdf_redact" -> {
            RedactScreen(onBack = { activeTool = "home" })
        }
        activeTool == "kb_resizer" -> {
            KbResizerScreen(onBack = { activeTool = "home" })
        }
        activeTool == "photo_sign" -> {
            PhotoSignScreen(onBack = { activeTool = "home" })
        }
        activeTool == "photo_dop" -> {
            PhotoDopScreen(onBack = { activeTool = "home" })
        }
        activeTool == "img_to_pdf" -> {
            ImageToPdfScreen(onBack = { activeTool = "home" })
        }
        activeTool == "pdf_merge" -> {
            PdfMergeSplitScreen(PdfCombineMode.MERGE, onBack = { activeTool = "home" })
        }
        activeTool == "pdf_split" -> {
            PdfMergeSplitScreen(PdfCombineMode.SPLIT, onBack = { activeTool = "home" })
        }
        activeTool == "crop_rotate" -> {
            FreeCropRotateScreen(onBack = { activeTool = "home" })
        }
        activeTool == "pdf_edit" -> {
            PdfEditScreen(onBack = { activeTool = "home" })
        }
        activeTool == "pdf_unlock" -> {
            PdfSecurityScreen(PdfSecurityMode.UNLOCK, onBack = { activeTool = "home" })
        }
        activeTool == "pdf_lock" -> {
            PdfSecurityScreen(PdfSecurityMode.PROTECT, onBack = { activeTool = "home" })
        }
        activeTool == "pdf_compress" -> {
            PdfCompressScreen(onBack = { activeTool = "home" })
        }
        activeTool == "pdf_to_img" -> {
            PdfToImagesScreen(onBack = { activeTool = "home" })
        }
        activeTool == "pdf_sign" -> {
            PdfSignScreen(onBack = { activeTool = "home" })
        }
        activeTool == "pdf_rotate" -> {
            PdfOrganizeScreen(onBack = { activeTool = "home" })
        }
        activeTool == "pdf_watermark" -> {
            PdfWatermarkScreen(onBack = { activeTool = "home" })
        }
        activeTool == "pdf_reader" -> {
            PdfReaderScreen(onBack = { activeTool = "home" })
        }
        activeTool == "qr_studio" -> {
            QrStudioScreen(onBack = { activeTool = "home" })
        }
        else -> {
            holder.SaveableStateProvider("home") {
                HomeScreen(
                    isDark = isDark,
                    onToggleTheme = onToggleTheme,
                    onOpenTool = { id -> activeTool = id }
                )
            }
        }
    }
}
