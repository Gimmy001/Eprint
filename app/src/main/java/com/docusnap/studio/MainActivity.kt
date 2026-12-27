package com.docusnap.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.docusnap.studio.core.loadBitmap
import com.docusnap.studio.scan.rememberScanner
import com.docusnap.studio.ui.CropScreen
import com.docusnap.studio.ui.StudioScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val colors = if (isSystemInDarkTheme())
                darkColorScheme(background = Color(0xFF0A0F1F), surface = Color(0xFF0A0F1F))
            else lightColorScheme(background = Color(0xFFF8FAFC), surface = Color(0xFFF8FAFC))
            MaterialTheme(colors) { App() }
        }
    }
}

@Composable
private fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val holder = rememberSaveableStateHolder()
    fun draft(i: Int) = File(ctx.cacheDir, "draft_$i.jpg")
    val cards = remember {
        mutableStateListOf<Bitmap?>(*Array(2) { BitmapFactory.decodeFile(draft(it).path) })
    }
    var slot by rememberSaveable { mutableIntStateOf(0) }
    var cropping by remember { mutableStateOf<Bitmap?>(null) }

    fun put(i: Int, b: Bitmap) {
        cards[i] = b
        cropping = null
        scope.launch(Dispatchers.IO) {
            draft(i).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 96, it) }
        }
    }
    fun open(uri: Uri, then: (Bitmap) -> Unit) = scope.launch {
        try {
            then(withContext(Dispatchers.IO) { loadBitmap(ctx, uri) })
        } catch (e: Exception) {
            Toast.makeText(ctx, "Could not open this image", Toast.LENGTH_LONG).show()
        }
    }

    val scan = rememberScanner { uri -> open(uri) { put(slot, it) } }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) open(uri) { cropping = it }
    }

    val source = cropping
    if (source != null) {
        CropScreen(source, onCancel = { cropping = null }, onAuto = scan, onDone = { put(slot, it) })
    } else {
        holder.SaveableStateProvider("studio") { StudioScreen(
            cards,
            onPick = { slot = it; picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
            onScan = { slot = it; scan() },
        ) }
    }
}
