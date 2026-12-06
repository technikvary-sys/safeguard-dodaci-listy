package cz.safeguard.dodacilist

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val dataFileName = "safeguard_dl_data.json"

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingBackupJson: String? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val data = result.data
            val uris = when {
                data?.clipData != null -> Array(data.clipData!!.itemCount) { i ->
                    data.clipData!!.getItemAt(i).uri
                }
                data?.data != null -> arrayOf(data.data!!)
                else -> null
            }
            callback.onReceiveValue(uris)
        } else {
            callback.onReceiveValue(null)
        }
    }

    private val saveBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val json = pendingBackupJson
        pendingBackupJson = null
        if (uri == null || json == null) return@registerForActivityResult
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, "Záloha byla uložena do souboru.", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Nepodařilo se uložit zálohu: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private val openBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                it.readText()
            } ?: ""
            webView.evaluateJavascript(
                "window.onBackupFileLoaded && window.onBackupFileLoaded(${JSONObject.quote(text)})",
                null
            )
        } catch (e: Exception) {
            Toast.makeText(this, "Nepodařilo se načíst soubor: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback
                    return try {
                        val intent = fileChooserParams?.createIntent()
                            ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "image/*"
                            }
                        fileChooserLauncher.launch(intent)
                        true
                    } catch (_: Exception) {
                        this@MainActivity.filePathCallback = null
                        false
                    }
                }
            }
            webViewClient = WebViewClient()
            addJavascriptInterface(AndroidBridge(), "AndroidApp")
        }

        setContentView(webView)
        webView.loadUrl("file:///android_asset/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("(function(){ return window.handleAndroidBack ? window.handleAndroidBack() : false; })()") { result ->
                    if (result != "true") {
                        finish()
                    }
                }
            }
        })
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun loadData(): String {
            return try {
                val file = File(filesDir, dataFileName)
                if (file.exists()) file.readText(Charsets.UTF_8) else ""
            } catch (_: Exception) {
                ""
            }
        }

        @JavascriptInterface
        fun saveData(json: String) {
            try {
                val file = File(filesDir, dataFileName)
                file.writeText(json, Charsets.UTF_8)
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun printDocument(jobName: String) {
            runOnUiThread {
                val printManager = getSystemService(Context.PRINT_SERVICE) as PrintManager
                val adapter = webView.createPrintDocumentAdapter(jobName)
                val attrs = PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .build()
                printManager.print(jobName, adapter, attrs)
            }
        }

        @JavascriptInterface
        fun shareText(title: String, text: String) {
            runOnUiThread {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, title)
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                startActivity(Intent.createChooser(intent, title))
            }
        }

        @JavascriptInterface
        fun saveBackupToFile(json: String) {
            runOnUiThread {
                val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                pendingBackupJson = json
                saveBackupLauncher.launch("zaloha_dodaci_listy_$stamp.json")
            }
        }

        @JavascriptInterface
        fun shareBackupFile(json: String) {
            Thread {
                try {
                    val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                    val fileName = "zaloha_dodaci_listy_$stamp.json"
                    val backupDir = File(cacheDir, "backups").apply { mkdirs() }
                    backupDir.listFiles()?.forEach { if (it.isFile) it.delete() }
                    val backupFile = File(backupDir, fileName)
                    backupFile.writeText(json, Charsets.UTF_8)

                    val uri = FileProvider.getUriForFile(
                        this@MainActivity,
                        "${packageName}.fileprovider",
                        backupFile
                    )

                    runOnUiThread {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/json"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, "Záloha Dodací listy SAFEGUARD ($stamp)")
                            clipData = ClipData.newRawUri(fileName, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        val chooser = Intent.createChooser(intent, "Sdílet zálohu (.json)")
                        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        startActivity(chooser)
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Chyba při sdílení zálohy: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }

        @JavascriptInterface
        fun importBackupFromFile() {
            runOnUiThread {
                openBackupLauncher.launch(arrayOf("*/*"))
            }
        }

        @JavascriptInterface
        fun sharePdf(payloadJson: String) {
            Thread {
                try {
                    val payload = JSONObject(payloadJson)
                    val note = payload.optJSONObject("note") ?: JSONObject()
                    val settings = payload.optJSONObject("settings") ?: JSONObject()
                    val dlNumber = note.optString("number", "export").ifBlank { "export" }
                    val safeFileName = "Dodaci_list_" + dlNumber.replace(Regex("[^a-zA-Z0-9._-]"), "_") + ".pdf"

                    val pdfDir = File(cacheDir, "pdfs").apply { mkdirs() }
                    pdfDir.listFiles()?.forEach { if (it.isFile) it.delete() }
                    val pdfFile = File(pdfDir, safeFileName)

                    generateDeliveryNotePdf(note, settings, pdfFile)

                    val uri = FileProvider.getUriForFile(
                        this@MainActivity,
                        "${packageName}.fileprovider",
                        pdfFile
                    )

                    runOnUiThread {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/pdf"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, "Dodací list $dlNumber")
                            putExtra(Intent.EXTRA_TEXT, "Dodací list $dlNumber")
                            clipData = ClipData.newRawUri(safeFileName, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        val chooser = Intent.createChooser(shareIntent, "Sdílet dodací list (PDF)")
                        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        startActivity(chooser)
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(
                            this@MainActivity,
                            "Nepodařilo se vytvořit PDF: ${e.message ?: "chyba"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }.start()
        }

        @JavascriptInterface
        fun lookupAres(icoInput: String) {
            val cleaned = icoInput.replace("\\s".toRegex(), "").padStart(8, '0')
            if (!Regex("^\\d{8}$").matches(cleaned)) {
                sendAresResult(JSONObject().apply {
                    put("ok", false)
                    put("error", "IČO musí mít 8 číslic.")
                }.toString())
                return
            }

            Thread {
                try {
                    val url = URL("https://ares.gov.cz/ekonomicke-subjekty-v-be/rest/ekonomicke-subjekty/$cleaned")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 8000
                        readTimeout = 8000
                        setRequestProperty("Accept", "application/json")
                    }

                    val code = conn.responseCode
                    if (code == 200) {
                        val body = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
                        val json = JSONObject(body)
                        val name = json.optString("obchodniJmeno", "")
                        val dic = json.optString("dic", "")
                        val sidlo = json.optJSONObject("sidlo")
                        val address = sidlo?.optString("textovaAdresa", "") ?: ""

                        sendAresResult(JSONObject().apply {
                            put("ok", true)
                            put("ico", cleaned)
                            put("name", name)
                            put("dic", dic)
                            put("address", address)
                        }.toString())
                    } else {
                        sendAresResult(JSONObject().apply {
                            put("ok", false)
                            put("error", "Subjekt nenalezen v ARES (kód $code).")
                        }.toString())
                    }
                } catch (e: Exception) {
                    sendAresResult(JSONObject().apply {
                        put("ok", false)
                        put("error", "Nepodařilo se připojit k ARES. Zkontrolujte internet.")
                    }.toString())
                }
            }.start()
        }

        private fun sendAresResult(jsonString: String) {
            runOnUiThread {
                webView.evaluateJavascript("window.onAresResult && window.onAresResult(${JSONObject.quote(jsonString)})", null)
            }
        }
    }

    private fun generateDeliveryNotePdf(note: JSONObject, settings: JSONObject, outFile: File) {
        val pageW = 595
        val pageH = 842
        val left = 28f
        val right = pageW - 28f
        val contentW = right - left
        val bottomLimit = pageH - 28f

        val pdf = PdfDocument()
        try {
            var pageNum = 1
            var page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
            var canvas = page.canvas
            var y = 28f

            val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.FILL }
            val strokeThick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 1.5f }
            val strokeThin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(68, 68, 68); style = Paint.Style.STROKE; strokeWidth = 0.6f }
            val fillGrayHeader = Paint().apply { color = Color.rgb(230, 230, 230); style = Paint.Style.FILL }
            val fillGrayNum = Paint().apply { color = Color.rgb(239, 239, 239); style = Paint.Style.FILL }
            val fillStripe = Paint().apply { color = Color.rgb(247, 247, 247); style = Paint.Style.FILL }
            val fillWhite = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }

            val tpRegular = { sz: Float -> TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sz; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL) } }
            val tpBold = { sz: Float -> TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sz; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) } }
            val tpItalic = { sz: Float -> TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sz; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC) } }

            // 1. Horni hlavicka + volitelne logo
            val logoBmp = decodeDataUrlBitmap(settings.optString("companyLogo", ""))
            val hasLogo = logoBmp != null && logoBmp.width > 0 && logoBmp.height > 0
            var titleX = left
            if (hasLogo && logoBmp != null) {
                val maxLogoW = 95f
                val maxLogoH = 26f
                val sc = min(maxLogoW / logoBmp.width.toFloat(), maxLogoH / logoBmp.height.toFloat())
                val lw = logoBmp.width * sc
                val lh = logoBmp.height * sc
                val ly = y + (26f - lh) / 2f
                canvas.drawBitmap(logoBmp, null, RectF(left, ly, left + lw, ly + lh), blackPaint)
                logoBmp.recycle()
                titleX = left + lw + 10f
            }

            val dlNumber = note.optString("number", "")
            canvas.drawText("DODACÍ LIST", titleX, y + 19f, tpBold(if (hasLogo) 17.5f else 19f))

            val numBoxW = 140f
            val numBoxH = 22f
            val numBoxX = right - numBoxW
            val numBoxY = y + 2f
            canvas.drawRect(numBoxX, numBoxY, right, numBoxY + numBoxH, fillGrayNum)
            canvas.drawRect(numBoxX, numBoxY, right, numBoxY + numBoxH, strokeThick)

            val pNumLabel = tpItalic(9.5f).apply { textAlign = Paint.Align.RIGHT }
            canvas.drawText("číslo:", numBoxX - 7f, numBoxY + 15f, pNumLabel)

            val pNumVal = tpBold(11f).apply { textAlign = Paint.Align.CENTER }
            canvas.drawText(dlNumber, numBoxX + numBoxW / 2f, numBoxY + 15.5f, pNumVal)
            y += 30f

            // 2. Dodavatel a Odberatel
            val halfW = contentW / 2f
            val pad = 8f
            val partyTextW = (halfW - pad * 2).toInt()

            val supName = settings.optString("companyName", "")
            val supAddr = settings.optString("companyAddress", "")
            val supContact = settings.optString("companyContact", "")
            val supIco = settings.optString("companyIco", "")
            val supDic = if (settings.optBoolean("showDic", false)) settings.optString("companyDic", "") else ""

            val cust = note.optJSONObject("customer") ?: JSONObject()
            val custName = cust.optString("name", "").ifBlank { "—" }
            val custAddr = cust.optString("address", "")
            val custIco = cust.optString("ico", "")
            val custDic = cust.optString("dic", "")

            val supNameLay = makeLayout(supName, tpBold(10.5f), partyTextW)
            val supAddrLay = makeLayout(supAddr, tpRegular(9f), partyTextW)
            val supContactLay = if (supContact.isNotBlank()) makeLayout(supContact, tpRegular(8f), partyTextW) else null
            val supIdText = buildString {
                append("IČ: $supIco")
                if (supDic.isNotBlank()) append("\nDIČ: $supDic")
            }
            val supIdLay = makeLayout(supIdText, tpRegular(9f), partyTextW)

            val custNameLay = makeLayout(custName, tpBold(10.5f), partyTextW)
            val custAddrLay = makeLayout(custAddr, tpRegular(9f), partyTextW)
            val custIdText = buildString {
                append(if (custIco.isNotBlank()) "IČ: $custIco" else "IČ:")
                if (custDic.isNotBlank()) append("\nDIČ: $custDic")
            }
            val custIdLay = makeLayout(custIdText, tpRegular(9f), partyTextW)

            val leftContentH = 14f + supNameLay.height + supAddrLay.height + (supContactLay?.height ?: 0) + 12f + supIdLay.height
            val rightContentH = 14f + custNameLay.height + custAddrLay.height + 12f + custIdLay.height
            val partiesH = max(86f, max(leftContentH, rightContentH) + pad * 2)

            val partiesRect = RectF(left, y, right, y + partiesH)
            canvas.drawRoundRect(partiesRect, 7f, 7f, fillWhite)
            canvas.drawRoundRect(partiesRect, 7f, 7f, strokeThick)
            canvas.drawLine(left + halfW, y, left + halfW, y + partiesH, strokeThick)

            var py = y + pad
            canvas.drawText("DODAVATEL:", left + pad, py + 8f, tpBold(8.5f))
            py += 12f
            drawLayout(canvas, supNameLay, left + pad, py); py += supNameLay.height + 2f
            drawLayout(canvas, supAddrLay, left + pad, py); py += supAddrLay.height + 2f
            if (supContactLay != null) drawLayout(canvas, supContactLay, left + pad, py)
            drawLayout(canvas, supIdLay, left + pad, y + partiesH - pad - supIdLay.height)

            py = y + pad
            canvas.drawText("ODBĚRATEL:", left + halfW + pad, py + 8f, tpBold(8.5f))
            py += 12f
            drawLayout(canvas, custNameLay, left + halfW + pad, py); py += custNameLay.height + 2f
            drawLayout(canvas, custAddrLay, left + halfW + pad, py)
            drawLayout(canvas, custIdLay, left + halfW + pad, y + partiesH - pad - custIdLay.height)

            y += partiesH + 6f

            // 3. Datum vystaveni a PCO
            val dateStr = formatDateCz(note.optString("date", ""))
            val pcoStr = note.optString("pco", "").ifBlank { note.optString("orderNum", "") }
            drawLabelValue(canvas, "Datum vystavení: ", dateStr, left + 2f, y + 9f, tpRegular(9.5f), tpBold(9.5f))
            drawLabelValue(canvas, "Číslo PCO: ", pcoStr, left + halfW + 2f, y + 9f, tpRegular(9.5f), tpBold(9.5f))
            y += 15f

            // 4. Tabulka polozek
            val colRatios = floatArrayOf(0.06f, 0.41f, 0.09f, 0.07f, 0.08f, 0.14f, 0.15f)
            val colWidths = colRatios.map { it * contentW }.toFloatArray()
            val colStarts = FloatArray(colWidths.size + 1).apply {
                this[0] = left
                for (i in colWidths.indices) this[i + 1] = this[i] + colWidths[i]
            }

            fun drawTableHeader(c: Canvas, startY: Float): Float {
                val hdrH = 26f
                c.drawRect(left, startY, right, startY + hdrH, fillGrayHeader)
                c.drawLine(left, startY, right, startY, strokeThick)
                c.drawLine(left, startY + hdrH, right, startY + hdrH, strokeThick)
                c.drawLine(left, startY, left, startY + hdrH, strokeThick)
                c.drawLine(right, startY, right, startY + hdrH, strokeThick)
                for (i in 1 until colWidths.size) {
                    c.drawLine(colStarts[i], startY, colStarts[i], startY + hdrH, strokeThin)
                }
                val titles = arrayOf("Pol.", "Druh dodávky", "Počet", "Jedn.", "% DPH", "Cena za j.\nbez DPH", "Cena celkem\ns DPH")
                val hdrPaint = tpBold(8.2f)
                for (i in titles.indices) {
                    val lay = makeLayout(titles[i], hdrPaint, max(10, (colWidths[i] - 4f).toInt()), Layout.Alignment.ALIGN_CENTER)
                    val ty = startY + (hdrH - lay.height) / 2f
                    drawLayout(c, lay, colStarts[i] + 2f, ty)
                }
                return startY + hdrH
            }

            y = drawTableHeader(canvas, y)

            val items = note.optJSONArray("items") ?: JSONArray()
            val totalRows = max(12, items.length())
            var baseTotal = 0.0
            var anyPriced = false

            val cellTextPaint = tpRegular(8.5f)
            val cellCenterPaint = tpRegular(8.5f).apply { textAlign = Paint.Align.CENTER }
            val cellRightPaint = tpRegular(8.5f).apply { textAlign = Paint.Align.RIGHT }

            for (i in 0 until totalRows) {
                val it = if (i < items.length()) items.optJSONObject(i) else null
                val name = it?.optString("name", "") ?: ""
                val nameLay = if (name.isNotBlank()) makeLayout(name, cellTextPaint, max(20, (colWidths[1] - 8f).toInt())) else null
                val rowH = max(17.5f, (nameLay?.height ?: 0) + 6f)

                if (y + rowH > bottomLimit - 10f) {
                    pdf.finishPage(page)
                    pageNum++
                    page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                    canvas = page.canvas
                    y = 28f
                    y = drawTableHeader(canvas, y)
                }

                if (i % 2 == 1) {
                    canvas.drawRect(left, y, right, y + rowH, fillStripe)
                } else {
                    canvas.drawRect(left, y, right, y + rowH, fillWhite)
                }

                canvas.drawLine(left, y + rowH, right, y + rowH, strokeThin)
                canvas.drawLine(left, y, left, y + rowH, strokeThick)
                canvas.drawLine(right, y, right, y + rowH, strokeThick)
                for (cIdx in 1 until colWidths.size) {
                    canvas.drawLine(colStarts[cIdx], y, colStarts[cIdx], y + rowH, strokeThin)
                }

                if (it != null) {
                    val qty = it.optDouble("qty", 0.0)
                    val unit = it.optString("unit", "")
                    val price = parseOptionalDouble(it, "price")
                    if (price != null) {
                        baseTotal += ((qty * price) * 100.0).roundToInt() / 100.0
                        anyPriced = true
                    }

                    val textBaseY = y + rowH / 2f + 3f
                    canvas.drawText("${i + 1}", (colStarts[0] + colStarts[1]) / 2f, textBaseY, cellCenterPaint)
                    if (nameLay != null) {
                        drawLayout(canvas, nameLay, colStarts[1] + 4f, y + (rowH - nameLay.height) / 2f)
                    }
                    canvas.drawText(fmtNum(qty), (colStarts[2] + colStarts[3]) / 2f, textBaseY, cellCenterPaint)
                    canvas.drawText(unit, (colStarts[3] + colStarts[4]) / 2f, textBaseY, cellCenterPaint)
                    if (price != null) {
                        canvas.drawText(fmtKc(price), colStarts[6] - 4f, textBaseY, cellRightPaint)
                    }
                }
                y += rowH
            }

            // 5. Spodni cast (DPH tabulka, poznamka, predani, K uhrade, podpisy)
            val leftColW = contentW * 0.59f
            val splitX = left + leftColW
            val rightColW = contentW - leftColW

            val rawNote = note.optString("note", "").trim()
            val noteText = when {
                rawNote.isNotEmpty() -> rawNote
                anyPriced -> "Dohodnutá cena bez DPH celkem: ${fmtKc(baseTotal)}"
                else -> ""
            }
            val noteLay = makeLayout("Poznámka: $noteText", tpRegular(8.5f), (leftColW - 12f).toInt())
            val noteBoxH = max(24f, noteLay.height + 10f)
            val vatH = 15f + 3 * 14f
            val handoverH = 34f
            val totalRowH = 28f
            val bottomH = max(vatH + noteBoxH + handoverH, totalRowH + 78f)

            if (y + bottomH > bottomLimit) {
                pdf.finishPage(page)
                pageNum++
                page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                canvas = page.canvas
                y = 28f
            }

            canvas.drawRect(left, y, right, y + bottomH, fillWhite)
            canvas.drawLine(left, y, right, y, strokeThick)
            canvas.drawLine(left, y + bottomH, right, y + bottomH, strokeThick)
            canvas.drawLine(left, y, left, y + bottomH, strokeThick)
            canvas.drawLine(right, y, right, y + bottomH, strokeThick)
            canvas.drawLine(splitX, y, splitX, y + bottomH, strokeThick)

            val vatCols = floatArrayOf(left, left + leftColW * 0.24f, left + leftColW * 0.66f, splitX)
            canvas.drawRect(left, y, splitX, y + 15f, fillGrayHeader)
            canvas.drawLine(left, y + 15f, splitX, y + 15f, strokeThin)
            for (r in 1..3) {
                val ry = y + 15f + r * 14f
                canvas.drawLine(left, ry, splitX, ry, if (r == 3) strokeThick else strokeThin)
            }
            canvas.drawLine(vatCols[1], y, vatCols[1], y + vatH, strokeThin)
            canvas.drawLine(vatCols[2], y, vatCols[2], y + vatH, strokeThin)
            val vatHdrP = tpBold(7.8f).apply { textAlign = Paint.Align.CENTER }
            canvas.drawText("DPH %", (vatCols[0] + vatCols[1]) / 2f, y + 10.5f, vatHdrP)
            canvas.drawText("Celkem Kč bez DPH", (vatCols[1] + vatCols[2]) / 2f, y + 10.5f, vatHdrP)
            canvas.drawText("DPH Kč", (vatCols[2] + vatCols[3]) / 2f, y + 10.5f, vatHdrP)

            val noteY = y + vatH
            drawLayout(canvas, noteLay, left + 6f, noteY + 5f)
            canvas.drawLine(left, noteY + noteBoxH, splitX, noteY + noteBoxH, strokeThin)

            val handY = noteY + noteBoxH
            val handHalf = leftColW / 2f
            val spz = note.optString("spz", "")
            val prevzal = note.optString("prevzal", "")
            val expedoval = note.optString("expedoval", "")
            val handDate = formatDateCz(note.optString("handoverDate", ""))

            drawLabelValue(canvas, "SPZ: ", spz, left + 6f, handY + 12f, tpRegular(8.5f), tpBold(8.5f))
            drawLabelValue(canvas, "Převzal: ", prevzal, left + handHalf + 4f, handY + 12f, tpRegular(8.5f), tpBold(8.5f))
            drawLabelValue(canvas, "Expedoval: ", expedoval, left + 6f, handY + 26f, tpRegular(8.5f), tpBold(8.5f))
            drawLabelValue(canvas, "Datum předání: ", handDate, left + handHalf + 4f, handY + 26f, tpRegular(8.5f), tpBold(8.5f))

            val totSplitX = splitX + rightColW * 0.46f
            canvas.drawRect(splitX, y, totSplitX, y + totalRowH, fillGrayHeader)
            canvas.drawLine(totSplitX, y, totSplitX, y + totalRowH, strokeThin)
            canvas.drawLine(splitX, y + totalRowH, right, y + totalRowH, strokeThick)
            canvas.drawText("K úhradě", splitX + 6f, y + 17.5f, tpBold(9.5f))

            val sigY = y + totalRowH
            val sigHalf = rightColW / 2f
            val sigMidX = splitX + sigHalf
            canvas.drawLine(sigMidX, sigY, sigMidX, y + bottomH, strokeThin)

            canvas.drawText("Podpis dodavatele:", splitX + 5f, sigY + 11f, tpRegular(7.8f))
            canvas.drawText("Podpis odběratele:", sigMidX + 5f, sigY + 11f, tpRegular(7.8f))

            val includeSup = note.optBoolean("includeSupplierSig", true)
            val supBmp = if (includeSup) decodeDataUrlBitmap(settings.optString("supplierSignature", "")) else null
            val custBmp = decodeDataUrlBitmap(note.optString("signature", ""))

            if (supBmp != null) {
                drawBitmapFit(canvas, supBmp, RectF(splitX + 5f, sigY + 14f, sigMidX - 5f, y + bottomH - 5f), blackPaint)
                supBmp.recycle()
            }
            if (custBmp != null) {
                drawBitmapFit(canvas, custBmp, RectF(sigMidX + 5f, sigY + 14f, right - 5f, y + bottomH - 5f), blackPaint)
                custBmp.recycle()
            }

            pdf.finishPage(page)
            FileOutputStream(outFile).use { fos -> pdf.writeTo(fos) }
        } finally {
            pdf.close()
        }
    }

    private fun makeLayout(
        text: String,
        paint: TextPaint,
        width: Int,
        align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL
    ): StaticLayout {
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, max(1, width))
            .setAlignment(align)
            .setIncludePad(false)
            .build()
    }

    private fun drawLayout(canvas: Canvas, layout: StaticLayout, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawLabelValue(
        canvas: Canvas,
        label: String,
        value: String,
        x: Float,
        y: Float,
        labelPaint: TextPaint,
        valPaint: TextPaint
    ) {
        canvas.drawText(label, x, y, labelPaint)
        val lw = labelPaint.measureText(label)
        canvas.drawText(value, x + lw, y, valPaint)
    }

    private fun decodeDataUrlBitmap(dataUrl: String?): Bitmap? {
        if (dataUrl.isNullOrBlank()) return null
        return try {
            val base64Part = dataUrl.substringAfter("base64,", dataUrl)
            val bytes = Base64.decode(base64Part, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    private fun drawBitmapFit(canvas: Canvas, bmp: Bitmap, box: RectF, paint: Paint) {
        if (bmp.width <= 0 || bmp.height <= 0 || box.width() <= 0 || box.height() <= 0) return
        val scale = min(box.width() / bmp.width.toFloat(), box.height() / bmp.height.toFloat())
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val dx = box.left + (box.width() - dw) / 2f
        val dy = box.top + (box.height() - dh) / 2f
        canvas.drawBitmap(bmp, null, RectF(dx, dy, dx + dw, dy + dh), paint)
    }

    private fun parseOptionalDouble(obj: JSONObject, key: String): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key) ?: return null
        if (raw is Number) return raw.toDouble()
        val s = raw.toString().trim().replace(",", ".")
        if (s.isEmpty()) return null
        return s.toDoubleOrNull()
    }

    private fun formatDateCz(iso: String): String {
        if (iso.isBlank()) return ""
        val p = iso.split("-")
        return if (p.size == 3) "${p[2].toIntOrNull() ?: p[2]}.${p[1].toIntOrNull() ?: p[1]}.${p[0]}" else iso
    }

    private fun fmtNum(n: Double): String {
        return if (n % 1.0 == 0.0) {
            n.toLong().toString()
        } else {
            NumberFormat.getNumberInstance(Locale("cs", "CZ")).apply {
                maximumFractionDigits = 2
            }.format(n)
        }
    }

    private fun fmtKc(n: Double): String {
        val nf = NumberFormat.getNumberInstance(Locale("cs", "CZ")).apply {
            minimumFractionDigits = 2
            maximumFractionDigits = 2
        }
        return "${nf.format(n)} Kč"
    }
}
