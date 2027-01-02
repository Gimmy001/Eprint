package com.docusnap.studio.core

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.provider.MediaStore
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.EnumMap
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class QrCodeKind(val labelEn: String, val labelHi: String) {
    UPI("UPI Payment", "UPI पेमेंट"),
    WIFI("Wi-Fi Network", "Wi-Fi नेटवर्क"),
    URL("Website / Link", "वेबसाइट / लिंक"),
    PHONE("Phone Number", "फ़ोन नंबर"),
    EMAIL("Email", "ईमेल"),
    SMS("SMS Message", "SMS संदेश"),
    VCARD("Contact Card", "कॉन्टैक्ट कार्ड"),
    GEO("Map Location", "मैप लोकेशन"),
    BARCODE("Product Barcode", "प्रोडक्ट बारकोड"),
    TEXT("Plain Text", "साधारण टेक्स्ट")
}

enum class QrEcLevel(val label: String, val zxing: ErrorCorrectionLevel) {
    L("L 7%", ErrorCorrectionLevel.L),
    M("M 15%", ErrorCorrectionLevel.M),
    Q("Q 25%", ErrorCorrectionLevel.Q),
    H("H 30%", ErrorCorrectionLevel.H)
}

enum class MakeBarcodeFormat(
    val label: String,
    val zxing: BarcodeFormat,
    val hintEn: String,
    val hintHi: String,
    val numericOnly: Boolean
) {
    CODE_128("CODE 128", BarcodeFormat.CODE_128, "Letters, digits or symbols (e.g. ORD-2027-01)", "अक्षर, अंक या चिह्न (जैसे ORD-2027-01)", false),
    EAN_13("EAN-13", BarcodeFormat.EAN_13, "12 digits (13th check digit auto-calculated)", "12 अंक डालें (13वाँ चेक अंक ऑटो बनेगा)", true),
    EAN_8("EAN-8", BarcodeFormat.EAN_8, "7 digits (8th check digit auto-calculated)", "7 अंक डालें (8वाँ चेक अंक ऑटो बनेगा)", true),
    UPC_A("UPC-A", BarcodeFormat.UPC_A, "11 digits (12th check digit auto-calculated)", "11 अंक डालें (12वाँ चेक अंक ऑटो बनेगा)", true),
    CODE_39("CODE 39", BarcodeFormat.CODE_39, "Uppercase A-Z, 0-9, - . space", "कैपिटल A-Z, 0-9, - . स्पेस", false),
    ITF("ITF", BarcodeFormat.ITF, "Even count of digits (e.g. 12345678)", "सम संख्या में अंक (जैसे 12345678)", true)
}

data class ParsedCodeResult(
    val rawValue: String,
    val formatName: String,
    val isQr: Boolean,
    val kind: QrCodeKind,
    val fields: List<Pair<String, String>>,
    val checksumValid: Boolean? = null,
    val countryOrigin: String? = null,
    val actionUri: String? = null,
    val actionLabelEn: String? = null,
    val actionLabelHi: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

sealed class LiveScanOutcome {
    data class Found(val result: ParsedCodeResult) : LiveScanOutcome()
    data object Canceled : LiveScanOutcome()
    data class Failed(val message: String) : LiveScanOutcome()
}

object QrBarcodeEngine {

    private const val HISTORY_PREF = "eprint_prefs"
    private const val HISTORY_KEY = "qr_barcode_history_v1"
    private const val MAX_HISTORY = 20

    private val barcode1DFormats = intArrayOf(
        Barcode.FORMAT_EAN_13,
        Barcode.FORMAT_EAN_8,
        Barcode.FORMAT_UPC_A,
        Barcode.FORMAT_UPC_E,
        Barcode.FORMAT_CODE_128,
        Barcode.FORMAT_CODE_39,
        Barcode.FORMAT_CODE_93,
        Barcode.FORMAT_ITF,
        Barcode.FORMAT_CODABAR
    )

    fun mlKitFormatName(fmt: Int): String = when (fmt) {
        Barcode.FORMAT_QR_CODE -> "QR Code"
        Barcode.FORMAT_AZTEC -> "Aztec"
        Barcode.FORMAT_DATA_MATRIX -> "Data Matrix"
        Barcode.FORMAT_PDF417 -> "PDF417"
        Barcode.FORMAT_EAN_13 -> "EAN-13"
        Barcode.FORMAT_EAN_8 -> "EAN-8"
        Barcode.FORMAT_UPC_A -> "UPC-A"
        Barcode.FORMAT_UPC_E -> "UPC-E"
        Barcode.FORMAT_CODE_128 -> "CODE 128"
        Barcode.FORMAT_CODE_39 -> "CODE 39"
        Barcode.FORMAT_CODE_93 -> "CODE 93"
        Barcode.FORMAT_ITF -> "ITF"
        Barcode.FORMAT_CODABAR -> "Codabar"
        else -> "Code"
    }

    /**
     * Launch Google's built-in Code Scanner (ZERO CAMERA permission, zero Allow/Deny dialog).
     * qrOnly = true  -> QR Code formats only (including Aztec / Data Matrix for govt/pass docs)
     * qrOnly = false -> 1D linear Barcodes only (EAN, UPC, CODE-128, CODE-39, ITF, etc.)
     */
    fun startLiveScan(
        ctx: Context,
        qrOnly: Boolean,
        onOutcome: (LiveScanOutcome) -> Unit
    ) {
        try {
            val builder = GmsBarcodeScannerOptions.Builder().enableAutoZoom()
            if (qrOnly) {
                builder.setBarcodeFormats(
                    Barcode.FORMAT_QR_CODE,
                    Barcode.FORMAT_AZTEC,
                    Barcode.FORMAT_DATA_MATRIX
                )
            } else {
                builder.setBarcodeFormats(
                    Barcode.FORMAT_EAN_13,
                    Barcode.FORMAT_EAN_8,
                    Barcode.FORMAT_UPC_A,
                    Barcode.FORMAT_UPC_E,
                    Barcode.FORMAT_CODE_128,
                    Barcode.FORMAT_CODE_39,
                    Barcode.FORMAT_CODE_93,
                    Barcode.FORMAT_ITF,
                    Barcode.FORMAT_CODABAR
                )
            }
            val scanner = GmsBarcodeScanning.getClient(ctx, builder.build())
            scanner.startScan()
                .addOnSuccessListener { barcode ->
                    val raw = barcode.rawValue?.trim().orEmpty()
                    if (raw.isEmpty()) {
                        onOutcome(LiveScanOutcome.Failed("Empty code"))
                    } else {
                        val fmtName = mlKitFormatName(barcode.format)
                        val isQr = barcode.format == Barcode.FORMAT_QR_CODE ||
                            barcode.format == Barcode.FORMAT_AZTEC ||
                            barcode.format == Barcode.FORMAT_DATA_MATRIX
                        onOutcome(LiveScanOutcome.Found(parseDecodedCode(raw, fmtName, isQr)))
                    }
                }
                .addOnCanceledListener {
                    onOutcome(LiveScanOutcome.Canceled)
                }
                .addOnFailureListener { e ->
                    onOutcome(LiveScanOutcome.Failed(e.localizedMessage ?: "Scanner unavailable"))
                }
        } catch (e: Exception) {
            onOutcome(LiveScanOutcome.Failed(e.localizedMessage ?: "Scanner unavailable"))
        }
    }

    /** Offline ML Kit scan on a Gallery photo or screenshot (respects qrOnly filter). */
    suspend fun scanGalleryUri(
        ctx: Context,
        uri: Uri,
        qrOnly: Boolean
    ): ParsedCodeResult? {
        val bmp = loadBitmap(ctx, uri, 2400)
        val options = if (qrOnly) {
            BarcodeScannerOptions.Builder()
                .setBarcodeFormats(
                    Barcode.FORMAT_QR_CODE,
                    Barcode.FORMAT_AZTEC,
                    Barcode.FORMAT_DATA_MATRIX
                )
                .build()
        } else {
            BarcodeScannerOptions.Builder()
                .setBarcodeFormats(
                    Barcode.FORMAT_EAN_13,
                    Barcode.FORMAT_EAN_8,
                    Barcode.FORMAT_UPC_A,
                    Barcode.FORMAT_UPC_E,
                    Barcode.FORMAT_CODE_128,
                    Barcode.FORMAT_CODE_39,
                    Barcode.FORMAT_CODE_93,
                    Barcode.FORMAT_ITF,
                    Barcode.FORMAT_CODABAR
                )
                .build()
        }
        val scanner = BarcodeScanning.getClient(options)
        return try {
            val image = InputImage.fromBitmap(bmp, 0)
            suspendCancellableCoroutine { cont ->
                scanner.process(image)
                    .addOnSuccessListener { list ->
                        val hit = list.firstOrNull { !it.rawValue.isNullOrBlank() }
                        if (hit == null) {
                            cont.resume(null)
                        } else {
                            val raw = hit.rawValue.orEmpty().trim()
                            val fmt = mlKitFormatName(hit.format)
                            val isQr = hit.format == Barcode.FORMAT_QR_CODE ||
                                hit.format == Barcode.FORMAT_AZTEC ||
                                hit.format == Barcode.FORMAT_DATA_MATRIX
                            cont.resume(parseDecodedCode(raw, fmt, isQr))
                        }
                    }
                    .addOnFailureListener {
                        cont.resume(null)
                    }
            }
        } finally {
            try { scanner.close() } catch (_: Exception) {}
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    /** Exact Modulo-10 check digit math used by EAN-13, EAN-8, and UPC-A barcodes. */
    fun computeMod10CheckDigit(dataDigits: String): Int? {
        if (dataDigits.isEmpty() || !dataDigits.all { it.isDigit() }) return null
        var sum = 0
        val len = dataDigits.length
        for (i in 0 until len) {
            val d = dataDigits[len - 1 - i] - '0'
            val weight = if (i % 2 == 0) 3 else 1
            sum += d * weight
        }
        return (10 - (sum % 10)) % 10
    }

    fun verifyMod10Checksum(fullDigits: String): Boolean {
        if (fullDigits.length < 2 || !fullDigits.all { it.isDigit() }) return false
        val body = fullDigits.dropLast(1)
        val expected = computeMod10CheckDigit(body) ?: return false
        return (fullDigits.last() - '0') == expected
    }

    fun gs1CountryFromBarcode(digits: String, formatName: String): String? {
        if (digits.isEmpty() || !digits.all { it.isDigit() }) return null
        val norm = when {
            formatName == "UPC-A" && digits.length == 12 -> "0$digits"
            formatName == "EAN-13" && digits.length == 13 -> digits
            else -> return null
        }
        val p3 = norm.take(3).toIntOrNull() ?: return null
        return when (p3) {
            in 0..19, in 30..39, in 60..139 -> "USA / Canada"
            in 300..379 -> "France"
            in 380..380 -> "Bulgaria"
            in 400..440 -> "Germany"
            in 450..459, in 490..499 -> "Japan"
            in 460..469 -> "Russia"
            in 471..471 -> "Taiwan"
            in 489..489 -> "Hong Kong"
            in 500..509 -> "United Kingdom"
            in 520..521 -> "Greece"
            in 540..549 -> "Belgium / Luxembourg"
            in 570..579 -> "Denmark"
            in 600..601 -> "South Africa"
            in 628..628 -> "Saudi Arabia"
            in 629..629 -> "UAE"
            in 640..649 -> "Finland"
            in 690..699 -> "China"
            in 700..709 -> "Norway"
            in 730..739 -> "Sweden"
            in 760..769 -> "Switzerland"
            in 789..790 -> "Brazil"
            in 800..839 -> "Italy"
            in 840..849 -> "Spain"
            in 868..869 -> "Turkey"
            in 870..879 -> "Netherlands"
            in 880..880 -> "South Korea"
            in 885..885 -> "Thailand"
            in 888..888 -> "Singapore"
            in 890..890 -> "India"
            in 893..893 -> "Vietnam"
            in 896..896 -> "Pakistan"
            in 899..899 -> "Indonesia"
            in 900..919 -> "Austria"
            in 930..939 -> "Australia"
            in 940..949 -> "New Zealand"
            in 955..955 -> "Malaysia"
            else -> null
        }
    }

    /** Parse real scanned payload into honest structured fields — zero invented data. */
    fun parseDecodedCode(raw: String, formatName: String, isQr: Boolean): ParsedCodeResult {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase()

        if (!isQr) {
            val isMod10Format = formatName == "EAN-13" || formatName == "EAN-8" || formatName == "UPC-A"
            val validCheck = if (isMod10Format) verifyMod10Checksum(trimmed) else null
            val country = gs1CountryFromBarcode(trimmed, formatName)
            val fields = buildList {
                add("Format" to formatName)
                add("Value" to trimmed)
                if (validCheck != null) add("Checksum" to if (validCheck) "Valid ✓" else "Invalid ✗")
                if (country != null) add("GS1 Country" to country)
            }
            val searchUrl = "https://www.google.com/search?q=${Uri.encode(trimmed)}"
            return ParsedCodeResult(
                rawValue = trimmed,
                formatName = formatName,
                isQr = false,
                kind = QrCodeKind.BARCODE,
                fields = fields,
                checksumValid = validCheck,
                countryOrigin = country,
                actionUri = searchUrl,
                actionLabelEn = "Search on Google",
                actionLabelHi = "Google पर खोजें"
            )
        }

        // 1) UPI Payment QR
        if (lower.startsWith("upi://")) {
            val query = trimmed.substringAfter("?", "")
            val params = LinkedHashMap<String, String>()
            query.split("&").forEach { part ->
                val idx = part.indexOf('=')
                if (idx > 0) {
                    val k = part.substring(0, idx).lowercase()
                    val v = try { Uri.decode(part.substring(idx + 1)) } catch (_: Exception) { part.substring(idx + 1) }
                    if (v.isNotBlank()) params[k] = v
                }
            }
            val fields = buildList {
                params["pn"]?.let { add("Payee Name" to it) }
                params["pa"]?.let { add("UPI ID" to it) }
                params["am"]?.let { add("Amount" to "${params["cu"] ?: "INR"} $it") }
                params["tn"]?.let { add("Note" to it) }
                params["mc"]?.let { add("Merchant Code" to it) }
                params["tr"]?.let { add("Ref ID" to it) }
            }.ifEmpty { listOf("Raw UPI" to trimmed) }
            return ParsedCodeResult(
                rawValue = trimmed,
                formatName = formatName,
                isQr = true,
                kind = QrCodeKind.UPI,
                fields = fields,
                actionUri = trimmed,
                actionLabelEn = "Open in UPI App",
                actionLabelHi = "UPI ऐप में खोलें"
            )
        }

        // 2) Wi-Fi QR
        if (trimmed.startsWith("WIFI:", ignoreCase = true)) {
            val body = trimmed.substringAfter(":")
            val fields = mutableListOf<Pair<String, String>>()
            val map = parseWifiFields(body)
            map["S"]?.takeIf { it.isNotEmpty() }?.let { fields.add("Network (SSID)" to it) }
            map["T"]?.takeIf { it.isNotEmpty() }?.let { fields.add("Security" to it) }
            map["P"]?.takeIf { it.isNotEmpty() }?.let { fields.add("Password" to it) }
            if (map["H"].equals("true", ignoreCase = true)) fields.add("Hidden" to "Yes")
            if (fields.isEmpty()) fields.add("Raw Wi-Fi" to trimmed)
            return ParsedCodeResult(
                rawValue = trimmed,
                formatName = formatName,
                isQr = true,
                kind = QrCodeKind.WIFI,
                fields = fields
            )
        }

        // 3) vCard Contact
        if (trimmed.startsWith("BEGIN:VCARD", ignoreCase = true)) {
            val fields = mutableListOf<Pair<String, String>>()
            trimmed.lines().forEach { line ->
                val l = line.trim()
                when {
                    l.startsWith("FN:", ignoreCase = true) -> fields.add("Name" to l.substringAfter(":").trim())
                    l.startsWith("ORG:", ignoreCase = true) -> fields.add("Organization" to l.substringAfter(":").trim())
                    l.startsWith("TEL", ignoreCase = true) && l.contains(":") -> fields.add("Phone" to l.substringAfter(":").trim())
                    l.startsWith("EMAIL", ignoreCase = true) && l.contains(":") -> fields.add("Email" to l.substringAfter(":").trim())
                    l.startsWith("ADR", ignoreCase = true) && l.contains(":") -> {
                        val adr = l.substringAfter(":").split(";").filter { it.isNotBlank() }.joinToString(", ")
                        if (adr.isNotBlank()) fields.add("Address" to adr)
                    }
                }
            }
            if (fields.isEmpty()) fields.add("Contact" to trimmed)
            return ParsedCodeResult(
                rawValue = trimmed,
                formatName = formatName,
                isQr = true,
                kind = QrCodeKind.VCARD,
                fields = fields
            )
        }

        // 4) Website URL
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return ParsedCodeResult(
                rawValue = trimmed,
                formatName = formatName,
                isQr = true,
                kind = QrCodeKind.URL,
                fields = listOf("URL" to trimmed),
                actionUri = trimmed,
                actionLabelEn = "Open Link",
                actionLabelHi = "लिंक खोलें"
            )
        }

        // 5) Phone
        if (lower.startsWith("tel:")) {
            val num = trimmed.substringAfter(":").trim()
            return ParsedCodeResult(
                rawValue = trimmed,
                formatName = formatName,
                isQr = true,
                kind = QrCodeKind.PHONE,
                fields = listOf("Phone" to num),
                actionUri = trimmed,
                actionLabelEn = "Call Number",
                actionLabelHi = "कॉल करें"
            )
        }

        // 6) Email
        if (lower.startsWith("mailto:") || lower.startsWith("matmsg:")) {
            val addr = if (lower.startsWith("mailto:")) trimmed.substringAfter(":").substringBefore("?")
            else trimmed.substringAfter("TO:", "").substringBefore(";")
            val fields = buildList {
                if (addr.isNotBlank()) add("To" to addr)
                add("Raw" to trimmed)
            }
            val uriStr = if (lower.startsWith("mailto:")) trimmed else if (addr.isNotBlank()) "mailto:$addr" else null
            return ParsedCodeResult(
                rawValue = trimmed,
                formatName = formatName,
                isQr = true,
                kind = QrCodeKind.EMAIL,
                fields = fields,
                actionUri = uriStr,
                actionLabelEn = "Send Email",
                actionLabelHi = "ईमेल भेजें"
            )
        }

        // 7) SMS
        if (lower.startsWith("smsto:") || lower.startsWith("sms:")) {
            val after = trimmed.substringAfter(":")
            val num = after.substringBefore(":")
            val msg = if (after.contains(":")) after.substringAfter(":") else ""
            val fields = buildList {
                if (num.isNotBlank()) add("Number" to num)
                if (msg.isNotBlank()) add("Message" to msg)
            }.ifEmpty { listOf("SMS" to trimmed) }
            return ParsedCodeResult(
                rawValue = trimmed,
                formatName = formatName,
                isQr = true,
                kind = QrCodeKind.SMS,
                fields = fields,
                actionUri = if (num.isNotBlank()) "smsto:$num" else null,
                actionLabelEn = "Open SMS",
                actionLabelHi = "SMS खोलें"
            )
        }

        // 8) Geo location
        if (lower.startsWith("geo:")) {
            val coords = trimmed.substringAfter(":").substringBefore("?")
            return ParsedCodeResult(
                rawValue = trimmed,
                formatName = formatName,
                isQr = true,
                kind = QrCodeKind.GEO,
                fields = listOf("Coordinates" to coords),
                actionUri = trimmed,
                actionLabelEn = "Open in Maps",
                actionLabelHi = "मैप में खोलें"
            )
        }

        // 9) Plain Text (exact decoded string, untouched)
        return ParsedCodeResult(
            rawValue = trimmed,
            formatName = formatName,
            isQr = true,
            kind = QrCodeKind.TEXT,
            fields = listOf("Text" to trimmed)
        )
    }

    private fun parseWifiFields(body: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var i = 0
        val n = body.length
        while (i < n) {
            val colon = body.indexOf(':', i)
            if (colon <= i) break
            val key = body.substring(i, colon).uppercase()
            val sb = StringBuilder()
            i = colon + 1
            while (i < n) {
                val ch = body[i]
                if (ch == '\\' && i + 1 < n) {
                    sb.append(body[i + 1])
                    i += 2
                } else if (ch == ';') {
                    i++
                    break
                } else {
                    sb.append(ch)
                    i++
                }
            }
            if (key.isNotEmpty()) result[key] = sb.toString()
        }
        return result
    }

    /** Relative luminance contrast ratio (WCAG 1.0–21.0) to warn on unreadable QR/barcode colors. */
    fun contrastRatio(fgArgb: Int, bgArgb: Int): Float {
        fun relLum(argb: Int): Double {
            fun chan(v: Int): Double {
                val s = v / 255.0
                return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * chan(Color.red(argb)) + 0.7152 * chan(Color.green(argb)) + 0.0722 * chan(Color.blue(argb))
        }
        val l1 = relLum(fgArgb)
        val l2 = relLum(bgArgb)
        val hi = max(l1, l2)
        val lo = min(l1, l2)
        return ((hi + 0.05) / (lo + 0.05)).toFloat()
    }

    /** Pixel-sharp QR bitmap generator with proper Quiet Zone (4 modules) — zero blur. */
    fun generateQrBitmap(
        content: String,
        sizePx: Int = 1024,
        fgColor: Int = Color.BLACK,
        bgColor: Int = Color.WHITE,
        ecLevel: QrEcLevel = QrEcLevel.M
    ): Bitmap {
        val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
            put(EncodeHintType.CHARACTER_SET, "UTF-8")
            put(EncodeHintType.ERROR_CORRECTION, ecLevel.zxing)
            put(EncodeHintType.MARGIN, 4)
        }
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
        val mw = matrix.width
        val mh = matrix.height
        val scale = max(1, sizePx / max(mw, mh))
        val imgW = mw * scale
        val imgH = mh * scale
        val pixels = IntArray(imgW * imgH) { bgColor }
        for (my in 0 until mh) {
            for (mx in 0 until mw) {
                if (matrix.get(mx, my)) {
                    val baseY = my * scale
                    val baseX = mx * scale
                    for (dy in 0 until scale) {
                        val rowOff = (baseY + dy) * imgW + baseX
                        for (dx in 0 until scale) {
                            pixels[rowOff + dx] = fgColor
                        }
                    }
                }
            }
        }
        return Bitmap.createBitmap(pixels, imgW, imgH, Bitmap.Config.ARGB_8888)
    }

    /** Normalizes input and appends real Modulo-10 check digit for EAN-13 / EAN-8 / UPC-A. */
    fun normalizeBarcodeInput(rawInput: String, format: MakeBarcodeFormat): Pair<String?, String?> {
        val clean = rawInput.trim()
        if (clean.isEmpty()) return null to "Enter value"
        return when (format) {
            MakeBarcodeFormat.EAN_13 -> {
                val digits = clean.filter { it.isDigit() }
                when (digits.length) {
                    12 -> {
                        val cd = computeMod10CheckDigit(digits) ?: return null to "Invalid digits"
                        (digits + cd) to null
                    }
                    13 -> {
                        if (verifyMod10Checksum(digits)) digits to null
                        else null to "Wrong 13th check digit (enter 12 digits)"
                    }
                    else -> null to "Enter 12 digits for EAN-13"
                }
            }
            MakeBarcodeFormat.EAN_8 -> {
                val digits = clean.filter { it.isDigit() }
                when (digits.length) {
                    7 -> {
                        val cd = computeMod10CheckDigit(digits) ?: return null to "Invalid digits"
                        (digits + cd) to null
                    }
                    8 -> {
                        if (verifyMod10Checksum(digits)) digits to null
                        else null to "Wrong 8th check digit (enter 7 digits)"
                    }
                    else -> null to "Enter 7 digits for EAN-8"
                }
            }
            MakeBarcodeFormat.UPC_A -> {
                val digits = clean.filter { it.isDigit() }
                when (digits.length) {
                    11 -> {
                        val cd = computeMod10CheckDigit(digits) ?: return null to "Invalid digits"
                        (digits + cd) to null
                    }
                    12 -> {
                        if (verifyMod10Checksum(digits)) digits to null
                        else null to "Wrong 12th check digit (enter 11 digits)"
                    }
                    else -> null to "Enter 11 digits for UPC-A"
                }
            }
            MakeBarcodeFormat.CODE_39 -> {
                val up = clean.uppercase()
                val ok = up.all { it in 'A'..'Z' || it in '0'..'9' || it in "-. $/+%" }
                if (ok) up to null else null to "Use A-Z, 0-9 or - . \$ / + %"
            }
            MakeBarcodeFormat.ITF -> {
                val digits = clean.filter { it.isDigit() }
                if (digits.length >= 2 && digits.length % 2 == 0) digits to null
                else null to "Enter even number of digits (e.g. 123456)"
            }
            MakeBarcodeFormat.CODE_128 -> {
                if (clean.length <= 80) clean to null
                else null to "Max 80 characters"
            }
        }
    }

    /** Pixel-sharp 1D Barcode bitmap with Quiet Zone & optional human-readable digits below. */
    fun generateBarcodeBitmap(
        normalizedData: String,
        format: MakeBarcodeFormat,
        targetWidthPx: Int = 1200,
        barHeightPx: Int = 360,
        fgColor: Int = Color.BLACK,
        bgColor: Int = Color.WHITE,
        showText: Boolean = true
    ): Bitmap {
        val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
            put(EncodeHintType.MARGIN, 10)
        }
        val matrix = MultiFormatWriter().encode(normalizedData, format.zxing, targetWidthPx, 1, hints)
        val w = matrix.width
        val padTop = 34
        val textSpace = if (showText) 78 else 26
        val h = padTop + barHeightPx + textSpace
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(bgColor)
        val barPaint = Paint().apply {
            color = fgColor
            isAntiAlias = false
        }
        var runStart = -1
        for (x in 0 until w) {
            val isBlack = matrix.get(x, 0)
            if (isBlack && runStart == -1) {
                runStart = x
            } else if (!isBlack && runStart != -1) {
                cv.drawRect(runStart.toFloat(), padTop.toFloat(), x.toFloat(), (padTop + barHeightPx).toFloat(), barPaint)
                runStart = -1
            }
        }
        if (runStart != -1) {
            cv.drawRect(runStart.toFloat(), padTop.toFloat(), w.toFloat(), (padTop + barHeightPx).toFloat(), barPaint)
        }
        if (showText) {
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = fgColor
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textSize = (w * 0.044f).coerceIn(28f, 52f)
            }
            cv.drawText(normalizedData, w * 0.5f, (padTop + barHeightPx + 54).toFloat(), textPaint)
        }
        return bmp
    }

    fun saveBitmapToGallery(
        ctx: Context,
        bmp: Bitmap,
        displayName: String,
        asPng: Boolean = true
    ): Uri {
        val mime = if (asPng) "image/png" else "image/jpeg"
        val bytes = ByteArrayOutputStream().use { out ->
            if (asPng) bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            else bmp.compress(Bitmap.CompressFormat.JPEG, 100, out)
            out.toByteArray()
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Cannot save image")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Cannot open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    fun loadHistory(ctx: Context): List<ParsedCodeResult> {
        return try {
            val rawJson = ctx.getSharedPreferences(HISTORY_PREF, Context.MODE_PRIVATE)
                .getString(HISTORY_KEY, null) ?: return emptyList()
            val arr = JSONArray(rawJson)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val value = o.optString("raw", "")
                    if (value.isEmpty()) continue
                    val fmt = o.optString("fmt", "Code")
                    val isQr = o.optBoolean("isQr", true)
                    val ts = o.optLong("ts", System.currentTimeMillis())
                    add(parseDecodedCode(value, fmt, isQr).copy(timestampMs = ts))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveHistoryItem(ctx: Context, item: ParsedCodeResult): List<ParsedCodeResult> {
        val current = loadHistory(ctx).filterNot { it.rawValue == item.rawValue && it.formatName == item.formatName }
        val updated = (listOf(item) + current).take(MAX_HISTORY)
        persistHistory(ctx, updated)
        return updated
    }

    fun removeHistoryItem(ctx: Context, item: ParsedCodeResult): List<ParsedCodeResult> {
        val updated = loadHistory(ctx).filterNot { it.timestampMs == item.timestampMs && it.rawValue == item.rawValue }
        persistHistory(ctx, updated)
        return updated
    }

    fun clearHistory(ctx: Context) {
        ctx.getSharedPreferences(HISTORY_PREF, Context.MODE_PRIVATE).edit().remove(HISTORY_KEY).apply()
    }

    private fun persistHistory(ctx: Context, items: List<ParsedCodeResult>) {
        val arr = JSONArray()
        items.forEach { it ->
            arr.put(
                JSONObject().apply {
                    put("raw", it.rawValue)
                    put("fmt", it.formatName)
                    put("isQr", it.isQr)
                    put("ts", it.timestampMs)
                }
            )
        }
        ctx.getSharedPreferences(HISTORY_PREF, Context.MODE_PRIVATE)
            .edit()
            .putString(HISTORY_KEY, arr.toString())
            .apply()
    }
}
