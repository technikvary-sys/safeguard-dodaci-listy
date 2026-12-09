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
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.webkit.WebViewAssetLoader
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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

    private val pickBackupFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(uri, takeFlags)
            val doc = DocumentFile.fromTreeUri(this, uri)
            val label = doc?.name ?: uri.lastPathSegment ?: "Vybraná složka"
            BackupHelper.saveFolder(this, uri.toString(), label)
            BackupHelper.scheduleFromPrefs(this)
            BackupHelper.triggerAsyncBackup(applicationContext) { ok ->
                runOnUiThread {
                    notifyAutoBackupUpdated()
                    if (ok) {
                        Toast.makeText(this, "Složka nastavena a první záloha uložena.", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Složka nastavena, ale zápis se nezdařil.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Nepodařilo se nastavit složku: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        BackupHelper.scheduleFromPrefs(this)

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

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
                        val accept = fileChooserParams?.acceptTypes?.joinToString(",") ?: ""
                        val intent = if (accept.contains("image")) {
                            fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "image/*"
                            }
                        } else {
                            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "*/*"
                            }
                        }
                        fileChooserLauncher.launch(intent)
                        true
                    } catch (_: Exception) {
                        this@MainActivity.filePathCallback = null
                        false
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ): WebResourceResponse? {
                    return assetLoader.shouldInterceptRequest(request.url)
                }
            }
            addJavascriptInterface(AndroidBridge(), "AndroidApp")
        }

        setContentView(webView)
        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html")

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

    private fun notifyAutoBackupUpdated() {
        val statusJson = BackupHelper.getStatusJson(this)
        webView.evaluateJavascript(
            "window.onAutoBackupUpdated && window.onAutoBackupUpdated(${JSONObject.quote(statusJson)})",
            null
        )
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
                if (BackupHelper.isEnabled(applicationContext) && BackupHelper.hasFolder(applicationContext)) {
                    BackupHelper.triggerAsyncBackup(applicationContext) {
                        runOnUiThread { notifyAutoBackupUpdated() }
                    }
                }
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun chooseAutoBackupFolder() {
            runOnUiThread {
                pickBackupFolderLauncher.launch(null)
            }
        }

        @JavascriptInterface
        fun getAutoBackupStatus(): String {
            return BackupHelper.getStatusJson(applicationContext)
        }

        @JavascriptInterface
        fun setAutoBackupSettings(enabled: Boolean, hour: Int, minute: Int) {
            BackupHelper.saveScheduleSettings(applicationContext, enabled, hour, minute)
            BackupHelper.scheduleFromPrefs(applicationContext)
            runOnUiThread { notifyAutoBackupUpdated() }
        }

        @JavascriptInterface
        fun runAutoBackupNow() {
            if (!BackupHelper.hasFolder(applicationContext)) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Nejprve vyberte složku pro zálohy.", Toast.LENGTH_SHORT).show()
                }
                return
            }
            BackupHelper.triggerAsyncBackup(applicationContext) { ok ->
                runOnUiThread {
                    notifyAutoBackupUpdated()
                    Toast.makeText(
                        this@MainActivity,
                        if (ok) "Záloha byla uložena do vybrané složky." else "Zápis zálohy do složky se nezdařil.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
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
                    val safeBase = buildSafeBaseName(note)
                    val safeFileName = "$safeBase.pdf"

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
                            putExtra(Intent.EXTRA_SUBJECT, safeBase)
                            putExtra(Intent.EXTRA_TEXT, safeBase)
                            clipData = ClipData.newRawUri(safeFileName, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        val chooser = Intent.createChooser(shareIntent, "Sdílet PDF ($safeFileName)")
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
        fun shareExcel(payloadJson: String) {
            Thread {
                try {
                    val payload = JSONObject(payloadJson)
                    val note = payload.optJSONObject("note") ?: JSONObject()
                    val settings = payload.optJSONObject("settings") ?: JSONObject()
                    val safeBase = buildSafeBaseName(note)
                    val safeFileName = "$safeBase.xlsx"

                    val excelDir = File(cacheDir, "excels").apply { mkdirs() }
                    excelDir.listFiles()?.forEach { if (it.isFile) it.delete() }
                    val excelFile = File(excelDir, safeFileName)

                    generateDeliveryNoteXlsx(note, settings, excelFile)

                    val uri = FileProvider.getUriForFile(
                        this@MainActivity,
                        "${packageName}.fileprovider",
                        excelFile
                    )

                    runOnUiThread {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, safeBase)
                            putExtra(Intent.EXTRA_TEXT, safeBase)
                            clipData = ClipData.newRawUri(safeFileName, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        val chooser = Intent.createChooser(shareIntent, "Sdílet Excel ($safeFileName)")
                        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        startActivity(chooser)
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(
                            this@MainActivity,
                            "Nepodařilo se vytvořit Excel: ${e.message ?: "chyba"}",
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

    private fun buildSafeBaseName(note: JSONObject): String {
        val pco = note.optString("pco", "").ifBlank { note.optString("orderNum", "") }.trim()
        val custName = note.optJSONObject("customer")?.optString("name", "")?.trim() ?: ""
        val dateStr = note.optString("date", "").trim()
        val raw = when {
            pco.isNotEmpty() && custName.isNotEmpty() -> "DL_PCO_${pco}_${custName.take(22)}"
            pco.isNotEmpty() -> "DL_PCO_$pco"
            custName.isNotEmpty() -> "DL_${custName.take(25)}"
            dateStr.isNotEmpty() -> "DL_$dateStr"
            else -> "Dodaci_list"
        }
        val ascii = Normalizer.normalize(raw, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
        return ascii
            .replace(Regex("[/\\\\]"), "-")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '.', '-')
            .ifBlank { "Dodaci_list" }
    }

    private fun generateDeliveryNoteXlsx(note: JSONObject, settings: JSONObject, outFile: File) {
        val dateStr = formatDateCz(note.optString("date", ""))
        val pcoStr = note.optString("pco", "").ifBlank { note.optString("orderNum", "") }

        val supName = settings.optString("companyName", "")
        val supAddr = settings.optString("companyAddress", "")
        val supContact = settings.optString("companyContact", "")
        val supIco = settings.optString("companyIco", "")
        val supDic = if (settings.optBoolean("showDic", false)) settings.optString("companyDic", "") else ""

        val supBlock = buildString {
            append(supName)
            if (supAddr.isNotBlank()) append("\n$supAddr")
            if (supContact.isNotBlank()) append("\n$supContact")
            append("\nIČ: $supIco")
            if (supDic.isNotBlank()) append("\nDIČ: $supDic")
        }

        val cust = note.optJSONObject("customer") ?: JSONObject()
        val custName = cust.optString("name", "").ifBlank { "—" }
        val custAddr = cust.optString("address", "")
        val custEmail = cust.optString("email", "")
        val custIco = cust.optString("ico", "")
        val custDic = cust.optString("dic", "")

        val custBlock = buildString {
            append(custName)
            if (custAddr.isNotBlank()) append("\n$custAddr")
            if (custEmail.isNotBlank()) append("\n$custEmail")
            append(if (custIco.isNotBlank()) "\nIČ: $custIco" else "\nIČ:")
            if (custDic.isNotBlank()) append("\nDIČ: $custDic")
        }

        val items = note.optJSONArray("items") ?: JSONArray()
        val totalRows = max(12, items.length())

        val sharedStrings = mutableListOf<String>()
        val sharedMap = mutableMapOf<String, Int>()
        var strTotalCount = 0

        val merges = mutableListOf<String>()
        val rowsXml = StringBuilder()

        fun strCell(ref: String, style: Int, value: String): String {
            strTotalCount++
            val idx = sharedMap.getOrPut(value) {
                sharedStrings.add(value)
                sharedStrings.size - 1
            }
            return """<c r="$ref" s="$style" t="s"><v>$idx</v></c>"""
        }

        fun emptyCell(ref: String, style: Int): String = """<c r="$ref" s="$style"/>"""

        fun numCell(ref: String, style: Int, value: String): String = """<c r="$ref" s="$style"><v>$value</v></c>"""

        fun formulaValCell(ref: String, style: Int, formula: String, cachedVal: String): String {
            return """<c r="$ref" s="$style"><f>$formula</f><v>$cachedVal</v></c>"""
        }

        merges.add("A1:F1")
        rowsXml.append("""<row r="1" ht="26" customHeight="1">""")
        rowsXml.append(strCell("A1", 1, "DODACÍ LIST"))
        rowsXml.append(emptyCell("B1", 1))
        rowsXml.append(emptyCell("C1", 1))
        rowsXml.append(emptyCell("D1", 1))
        rowsXml.append(emptyCell("E1", 1))
        rowsXml.append(emptyCell("F1", 1))
        rowsXml.append("</row>")

        rowsXml.append("""<row r="2" ht="8" customHeight="1"/>""")

        merges.add("A3:B3")
        merges.add("C3:F3")
        rowsXml.append("""<row r="3" ht="20" customHeight="1">""")
        rowsXml.append(strCell("A3", 8, "DODAVATEL:"))
        rowsXml.append(emptyCell("B3", 8))
        rowsXml.append(strCell("C3", 8, "ODBĚRATEL:"))
        rowsXml.append(emptyCell("D3", 8))
        rowsXml.append(emptyCell("E3", 8))
        rowsXml.append(emptyCell("F3", 8))
        rowsXml.append("</row>")

        merges.add("A4:B4")
        merges.add("C4:F4")
        rowsXml.append("""<row r="4" ht="78" customHeight="1">""")
        rowsXml.append(strCell("A4", 10, supBlock))
        rowsXml.append(emptyCell("B4", 10))
        rowsXml.append(strCell("C4", 10, custBlock))
        rowsXml.append(emptyCell("D4", 10))
        rowsXml.append(emptyCell("E4", 10))
        rowsXml.append(emptyCell("F4", 10))
        rowsXml.append("</row>")

        merges.add("A5:B5")
        merges.add("C5:F5")
        rowsXml.append("""<row r="5" ht="20" customHeight="1">""")
        rowsXml.append(strCell("A5", 12, "Datum vystavení: $dateStr"))
        rowsXml.append(emptyCell("B5", 12))
        rowsXml.append(strCell("C5", 12, "Číslo PCO: $pcoStr"))
        rowsXml.append(emptyCell("D5", 12))
        rowsXml.append(emptyCell("E5", 12))
        rowsXml.append(emptyCell("F5", 12))
        rowsXml.append("</row>")

        rowsXml.append("""<row r="6" ht="8" customHeight="1"/>""")

        rowsXml.append("""<row r="7" ht="28" customHeight="1">""")
        rowsXml.append(strCell("A7", 3, "Pol."))
        rowsXml.append(strCell("B7", 3, "Druh dodávky"))
        rowsXml.append(strCell("C7", 3, "Počet"))
        rowsXml.append(strCell("D7", 3, "Jedn."))
        rowsXml.append(strCell("E7", 3, "Cena za j.\nbez DPH (Kč)"))
        rowsXml.append(strCell("F7", 3, "Cena celkem\nbez DPH (Kč)"))
        rowsXml.append("</row>")

        val firstItemRow = 8
        var sumTotal = 0.0
        for (i in 0 until totalRows) {
            val r = firstItemRow + i
            val it = if (i < items.length()) items.optJSONObject(i) else null
            rowsXml.append("""<row r="$r" ht="20" customHeight="1">""")
            if (it != null) {
                val name = it.optString("name", "")
                val qty = it.optDouble("qty", 0.0)
                val unit = it.optString("unit", "")
                val price = parseOptionalDouble(it, "price")
                val qtyXml = if (qty % 1.0 == 0.0) qty.toLong().toString() else String.format(Locale.US, "%.2f", qty)
                val lineRes = if (price != null) {
                    val lt = ((qty * price) * 100.0).roundToInt() / 100.0
                    sumTotal = ((sumTotal + lt) * 100.0).roundToInt() / 100.0
                    lt
                } else 0.0

                rowsXml.append(numCell("A$r", 5, "${i + 1}"))
                rowsXml.append(strCell("B$r", 4, name))
                rowsXml.append(numCell("C$r", 5, qtyXml))
                rowsXml.append(strCell("D$r", 5, unit))
                if (price != null) {
                    rowsXml.append(numCell("E$r", 6, String.format(Locale.US, "%.2f", price)))
                } else {
                    rowsXml.append(emptyCell("E$r", 6))
                }
                rowsXml.append(formulaValCell("F$r", 6, "ROUND(C$r*E$r,2)", String.format(Locale.US, "%.2f", lineRes)))
            } else {
                rowsXml.append(emptyCell("A$r", 5))
                rowsXml.append(emptyCell("B$r", 4))
                rowsXml.append(emptyCell("C$r", 5))
                rowsXml.append(emptyCell("D$r", 5))
                rowsXml.append(emptyCell("E$r", 6))
                rowsXml.append(emptyCell("F$r", 6))
            }
            rowsXml.append("</row>")
        }

        val lastItemRow = firstItemRow + totalRows - 1
        val totalRow = lastItemRow + 1
        merges.add("A$totalRow:E$totalRow")
        rowsXml.append("""<row r="$totalRow" ht="24" customHeight="1">""")
        rowsXml.append(strCell("A$totalRow", 11, "CELKEM BEZ DPH (Kč)"))
        rowsXml.append(emptyCell("B$totalRow", 11))
        rowsXml.append(emptyCell("C$totalRow", 11))
        rowsXml.append(emptyCell("D$totalRow", 11))
        rowsXml.append(emptyCell("E$totalRow", 11))
        rowsXml.append(formulaValCell("F$totalRow", 7, "SUM(F$firstItemRow:F$lastItemRow)", String.format(Locale.US, "%.2f", sumTotal)))
        rowsXml.append("</row>")

        val noteRow = totalRow + 1
        val rawNote = note.optString("note", "").trim()
        merges.add("A$noteRow:F$noteRow")
        rowsXml.append("""<row r="$noteRow" ht="28" customHeight="1">""")
        rowsXml.append(strCell("A$noteRow", 10, "Poznámka: $rawNote"))
        rowsXml.append(emptyCell("B$noteRow", 10))
        rowsXml.append(emptyCell("C$noteRow", 10))
        rowsXml.append(emptyCell("D$noteRow", 10))
        rowsXml.append(emptyCell("E$noteRow", 10))
        rowsXml.append(emptyCell("F$noteRow", 10))
        rowsXml.append("</row>")

        val handRow1 = noteRow + 1
        val handRow2 = noteRow + 2
        val spz = note.optString("spz", "")
        val prevzal = note.optString("prevzal", "")
        val expedoval = note.optString("expedoval", "")
        val handDate = formatDateCz(note.optString("handoverDate", ""))

        merges.add("A$handRow1:B$handRow1")
        merges.add("C$handRow1:F$handRow1")
        rowsXml.append("""<row r="$handRow1" ht="22" customHeight="1">""")
        rowsXml.append(strCell("A$handRow1", 4, "SPZ vozidla: $spz"))
        rowsXml.append(emptyCell("B$handRow1", 4))
        rowsXml.append(strCell("C$handRow1", 4, "Převzal: $prevzal"))
        rowsXml.append(emptyCell("D$handRow1", 4))
        rowsXml.append(emptyCell("E$handRow1", 4))
        rowsXml.append(emptyCell("F$handRow1", 4))
        rowsXml.append("</row>")

        merges.add("A$handRow2:B$handRow2")
        merges.add("C$handRow2:F$handRow2")
        rowsXml.append("""<row r="$handRow2" ht="22" customHeight="1">""")
        rowsXml.append(strCell("A$handRow2", 4, "Expedoval: $expedoval"))
        rowsXml.append(emptyCell("B$handRow2", 4))
        rowsXml.append(strCell("C$handRow2", 4, "Datum předání: $handDate"))
        rowsXml.append(emptyCell("D$handRow2", 4))
        rowsXml.append(emptyCell("E$handRow2", 4))
        rowsXml.append(emptyCell("F$handRow2", 4))
        rowsXml.append("</row>")

        val sigRow = handRow2 + 1
        merges.add("A$sigRow:B$sigRow")
        merges.add("C$sigRow:F$sigRow")
        rowsXml.append("""<row r="$sigRow" ht="52" customHeight="1">""")
        rowsXml.append(strCell("A$sigRow", 10, "Podpis dodavatele:"))
        rowsXml.append(emptyCell("B$sigRow", 10))
        rowsXml.append(strCell("C$sigRow", 10, "Podpis odběratele:"))
        rowsXml.append(emptyCell("D$sigRow", 10))
        rowsXml.append(emptyCell("E$sigRow", 10))
        rowsXml.append(emptyCell("F$sigRow", 10))
        rowsXml.append("</row>")

        val mergesXml = merges.joinToString("") { """<mergeCell ref="$it"/>""" }
        val siItems = sharedStrings.joinToString("") { s -> """<si><t xml:space="preserve">${xmlEsc(s)}</t></si>""" }
        val createdIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())

        val sheetXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <sheetPr><pageSetUpPr/></sheetPr>
  <dimension ref="A1:F$sigRow"/>
  <sheetViews><sheetView tabSelected="1" workbookViewId="0"/></sheetViews>
  <sheetFormatPr defaultRowHeight="18"/>
  <cols>
    <col min="1" max="1" width="6" customWidth="1"/>
    <col min="2" max="2" width="40" customWidth="1"/>
    <col min="3" max="3" width="9" customWidth="1"/>
    <col min="4" max="4" width="8" customWidth="1"/>
    <col min="5" max="5" width="16" customWidth="1"/>
    <col min="6" max="6" width="17" customWidth="1"/>
  </cols>
  <sheetData>$rowsXml</sheetData>
  <mergeCells count="${merges.size}">$mergesXml</mergeCells>
  <pageMargins left="0.35" right="0.35" top="0.4" bottom="0.4" header="0.2" footer="0.2"/>
  <pageSetup paperSize="9" scale="68" orientation="landscape"/>
</worksheet>"""

        val sharedStringsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="$strTotalCount" uniqueCount="${sharedStrings.size}">$siItems</sst>"""

        val contentTypesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-officedocument.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
  <Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>
  <Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>
  <Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>
</Types>"""

        val rootRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>
</Relationships>"""

        val corePropsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:dcterms="http://purl.org/dc/terms/" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <dc:creator>SAFEGUARD SERVICE</dc:creator>
  <dcterms:created xsi:type="dcterms:W3CDTF">$createdIso</dcterms:created>
  <dcterms:modified xsi:type="dcterms:W3CDTF">$createdIso</dcterms:modified>
</cp:coreProperties>"""

        val appPropsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">
  <Application>SAFEGUARD Dodaci listy</Application>
</Properties>"""

        val workbookXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <bookViews><workbookView/></bookViews>
  <sheets>
    <sheet name="Dodací list" sheetId="1" r:id="rId1"/>
  </sheets>
  <calcPr calcId="124519" fullCalcOnLoad="1"/>
</workbook>"""

        val workbookRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
</Relationships>"""

        val stylesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <fonts count="3">
    <font><sz val="10"/><family val="2"/><name val="Arial"/></font>
    <font><b/><sz val="10"/><family val="2"/><name val="Arial"/></font>
    <font><b/><sz val="15"/><family val="2"/><name val="Arial"/></font>
  </fonts>
  <fills count="3">
    <fill><patternFill patternType="none"/></fill>
    <fill><patternFill patternType="gray125"/></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFE6E6E6"/><bgColor indexed="64"/></patternFill></fill>
  </fills>
  <borders count="2">
    <border><left/><right/><top/><bottom/><diagonal/></border>
    <border>
      <left style="thin"><color rgb="FF000000"/></left>
      <right style="thin"><color rgb="FF000000"/></right>
      <top style="thin"><color rgb="FF000000"/></top>
      <bottom style="thin"><color rgb="FF000000"/></bottom>
      <diagonal/>
    </border>
  </borders>
  <cellStyleXfs count="1">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
  </cellStyleXfs>
  <cellXfs count="13">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
    <xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1" applyAlignment="1"><alignment vertical="center"/></xf>
    <xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
    <xf numFmtId="4" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="4" fontId="1" fillId="2" borderId="1" xfId="0" applyNumberFormat="1" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="top" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="1" fillId="0" borderId="1" xfId="0" applyFont="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
  </cellXfs>
  <cellStyles count="1">
    <cellStyle name="Normal" xfId="0" builtinId="0"/>
  </cellStyles>
  <dxfs count="0"/>
  <tableStyles count="0" defaultTableStyle="TableStyleMedium2" defaultPivotStyle="PivotStyleLight16"/>
</styleSheet>"""

        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            fun addEntry(path: String, content: String) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            addEntry("[Content_Types].xml", contentTypesXml)
            addEntry("_rels/.rels", rootRelsXml)
            addEntry("docProps/core.xml", corePropsXml)
            addEntry("docProps/app.xml", appPropsXml)
            addEntry("xl/workbook.xml", workbookXml)
            addEntry("xl/_rels/workbook.xml.rels", workbookRelsXml)
            addEntry("xl/styles.xml", stylesXml)
            addEntry("xl/sharedStrings.xml", sharedStringsXml)
            addEntry("xl/worksheets/sheet1.xml", sheetXml)
        }
    }

    private fun xmlEsc(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> {
                    val code = ch.code
                    if (code == 0x9 || code == 0xA || code == 0xD || code >= 0x20) {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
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
            val fillStripe = Paint().apply { color = Color.rgb(247, 247, 247); style = Paint.Style.FILL }
            val fillWhite = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }

            val tpRegular = { sz: Float -> TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sz; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL) } }
            val tpBold = { sz: Float -> TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sz; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) } }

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

            canvas.drawText("DODACÍ LIST", titleX, y + 19f, tpBold(if (hasLogo) 18f else 19.5f))
            y += 30f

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
            val custEmail = cust.optString("email", "")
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
            val custEmailLay = if (custEmail.isNotBlank()) makeLayout(custEmail, tpRegular(8f), partyTextW) else null
            val custIdText = buildString {
                append(if (custIco.isNotBlank()) "IČ: $custIco" else "IČ:")
                if (custDic.isNotBlank()) append("\nDIČ: $custDic")
            }
            val custIdLay = makeLayout(custIdText, tpRegular(9f), partyTextW)

            val leftContentH = 14f + supNameLay.height + supAddrLay.height + (supContactLay?.height ?: 0) + 12f + supIdLay.height
            val rightContentH = 14f + custNameLay.height + custAddrLay.height + (custEmailLay?.height ?: 0) + 12f + custIdLay.height
            val partiesH = max(88f, max(leftContentH, rightContentH) + pad * 2)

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
            drawLayout(canvas, custAddrLay, left + halfW + pad, py); py += custAddrLay.height + 2f
            if (custEmailLay != null) drawLayout(canvas, custEmailLay, left + halfW + pad, py)
            drawLayout(canvas, custIdLay, left + halfW + pad, y + partiesH - pad - custIdLay.height)

            y += partiesH + 6f

            val dateStr = formatDateCz(note.optString("date", ""))
            val pcoStr = note.optString("pco", "").ifBlank { note.optString("orderNum", "") }
            drawLabelValue(canvas, "Datum vystavení: ", dateStr, left + 2f, y + 9f, tpRegular(9.5f), tpBold(9.5f))
            drawLabelValue(canvas, "Číslo PCO: ", pcoStr, left + halfW + 2f, y + 9f, tpRegular(9.5f), tpBold(9.5f))
            y += 15f

            val colRatios = floatArrayOf(0.06f, 0.43f, 0.10f, 0.08f, 0.16f, 0.17f)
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
                val titles = arrayOf("Pol.", "Druh dodávky", "Počet", "Jedn.", "Cena za j.\nbez DPH", "Cena celkem\nbez DPH")
                val hdrPaint = tpBold(8.4f)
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

            val cellTextPaint = tpRegular(8.8f)
            val cellCenterPaint = tpRegular(8.8f).apply { textAlign = Paint.Align.CENTER }
            val cellRightPaint = tpRegular(8.8f).apply { textAlign = Paint.Align.RIGHT }

            for (i in 0 until totalRows) {
                val it = if (i < items.length()) items.optJSONObject(i) else null
                val name = it?.optString("name", "") ?: ""
                val nameLay = if (name.isNotBlank()) makeLayout(name, cellTextPaint, max(20, (colWidths[1] - 8f).toInt())) else null
                val rowH = max(18.5f, (nameLay?.height ?: 0) + 6f)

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
                    val lineTotal = if (price != null) {
                        val lt = ((qty * price) * 100.0).roundToInt() / 100.0
                        baseTotal = ((baseTotal + lt) * 100.0).roundToInt() / 100.0
                        anyPriced = true
                        lt
                    } else null

                    val textBaseY = y + rowH / 2f + 3f
                    canvas.drawText("${i + 1}", (colStarts[0] + colStarts[1]) / 2f, textBaseY, cellCenterPaint)
                    if (nameLay != null) {
                        drawLayout(canvas, nameLay, colStarts[1] + 4f, y + (rowH - nameLay.height) / 2f)
                    }
                    canvas.drawText(fmtNum(qty), (colStarts[2] + colStarts[3]) / 2f, textBaseY, cellCenterPaint)
                    canvas.drawText(unit, (colStarts[3] + colStarts[4]) / 2f, textBaseY, cellCenterPaint)
                    if (price != null && lineTotal != null) {
                        canvas.drawText(fmtKc(price), colStarts[5] - 4f, textBaseY, cellRightPaint)
                        canvas.drawText(fmtKc(lineTotal), colStarts[6] - 4f, textBaseY, cellRightPaint)
                    }
                }
                y += rowH
            }

            val totalRowH = 22f
            val leftColW = contentW * 0.56f
            val splitX = left + leftColW
            val rightColW = contentW - leftColW

            val rawNote = note.optString("note", "").trim()
            val noteLay = makeLayout("Poznámka: $rawNote", tpRegular(8.8f), (leftColW - 12f).toInt())
            val noteBoxH = max(28f, noteLay.height + 10f)
            val handoverH = 38f
            val bottomH = max(noteBoxH + handoverH, 82f)

            if (y + totalRowH + bottomH > bottomLimit) {
                pdf.finishPage(page)
                pageNum++
                page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                canvas = page.canvas
                y = 28f
            }

            canvas.drawRect(left, y, right, y + totalRowH, fillGrayHeader)
            canvas.drawLine(left, y, right, y, strokeThick)
            canvas.drawLine(left, y + totalRowH, right, y + totalRowH, strokeThick)
            canvas.drawLine(left, y, left, y + totalRowH, strokeThick)
            canvas.drawLine(right, y, right, y + totalRowH, strokeThick)
            canvas.drawLine(colStarts[5], y, colStarts[5], y + totalRowH, strokeThin)

            val totalLblP = tpBold(9.5f).apply { textAlign = Paint.Align.RIGHT }
            canvas.drawText("CELKEM BEZ DPH", colStarts[5] - 8f, y + 14.5f, totalLblP)
            if (anyPriced) {
                val totalValP = tpBold(9.5f).apply { textAlign = Paint.Align.RIGHT }
                canvas.drawText(fmtKc(baseTotal), right - 4f, y + 14.5f, totalValP)
            }
            y += totalRowH

            canvas.drawRect(left, y, right, y + bottomH, fillWhite)
            canvas.drawLine(left, y + bottomH, right, y + bottomH, strokeThick)
            canvas.drawLine(left, y, left, y + bottomH, strokeThick)
            canvas.drawLine(right, y, right, y + bottomH, strokeThick)
            canvas.drawLine(splitX, y, splitX, y + bottomH, strokeThick)

            drawLayout(canvas, noteLay, left + 6f, y + 5f)
            val handY = y + bottomH - handoverH
            canvas.drawLine(left, handY, splitX, handY, strokeThin)

            val handHalf = leftColW / 2f
            val spz = note.optString("spz", "")
            val prevzal = note.optString("prevzal", "")
            val expedoval = note.optString("expedoval", "")
            val handDate = formatDateCz(note.optString("handoverDate", ""))

            drawLabelValue(canvas, "SPZ: ", spz, left + 6f, handY + 13f, tpRegular(8.8f), tpBold(8.8f))
            drawLabelValue(canvas, "Převzal: ", prevzal, left + handHalf + 4f, handY + 13f, tpRegular(8.8f), tpBold(8.8f))
            drawLabelValue(canvas, "Expedoval: ", expedoval, left + 6f, handY + 29f, tpRegular(8.8f), tpBold(8.8f))
            drawLabelValue(canvas, "Datum předání: ", handDate, left + handHalf + 4f, handY + 29f, tpRegular(8.8f), tpBold(8.8f))

            val sigHalf = rightColW / 2f
            val sigMidX = splitX + sigHalf
            canvas.drawLine(sigMidX, y, sigMidX, y + bottomH, strokeThin)

            canvas.drawText("Podpis dodavatele:", splitX + 6f, y + 12f, tpRegular(8f))
            canvas.drawText("Podpis odběratele:", sigMidX + 6f, y + 12f, tpRegular(8f))

            val includeSup = note.optBoolean("includeSupplierSig", true)
            val supBmp = if (includeSup) decodeDataUrlBitmap(settings.optString("supplierSignature", "")) else null
            val custBmp = decodeDataUrlBitmap(note.optString("signature", ""))

            if (supBmp != null) {
                drawBitmapFit(canvas, supBmp, RectF(splitX + 6f, y + 16f, sigMidX - 6f, y + bottomH - 6f), blackPaint)
                supBmp.recycle()
            }
            if (custBmp != null) {
                drawBitmapFit(canvas, custBmp, RectF(sigMidX + 6f, y + 16f, right - 6f, y + bottomH - 6f), blackPaint)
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

class AutoBackupWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        if (!BackupHelper.isEnabled(applicationContext) || !BackupHelper.hasFolder(applicationContext)) {
            return Result.success()
        }
        val ok = BackupHelper.performBackup(applicationContext)
        return if (ok) Result.success() else Result.retry()
    }
}

object BackupHelper {
    private const val PREFS_NAME = "safeguard_backup_prefs"
    private const val KEY_URI = "backup_tree_uri"
    private const val KEY_LABEL = "backup_folder_label"
    private const val KEY_ENABLED = "backup_enabled"
    private const val KEY_HOUR = "backup_hour"
    private const val KEY_MINUTE = "backup_minute"
    private const val KEY_LAST_TIME = "last_backup_time"
    private const val KEY_LAST_STATUS = "last_backup_status"
    private const val WORK_NAME = "safeguard_nightly_backup"
    private const val DATA_FILE = "safeguard_dl_data.json"

    private val LOCK = Any()
    private val executor = Executors.newSingleThreadExecutor()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveFolder(ctx: Context, uri: String, label: String) {
        prefs(ctx).edit()
            .putString(KEY_URI, uri)
            .putString(KEY_LABEL, label)
            .putBoolean(KEY_ENABLED, true)
            .apply()
    }

    fun saveScheduleSettings(ctx: Context, enabled: Boolean, hour: Int, minute: Int) {
        prefs(ctx).edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putInt(KEY_HOUR, hour.coerceIn(0, 23))
            .putInt(KEY_MINUTE, minute.coerceIn(0, 59))
            .apply()
    }

    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, true)

    fun hasFolder(ctx: Context): Boolean = !prefs(ctx).getString(KEY_URI, null).isNullOrBlank()

    fun scheduleFromPrefs(ctx: Context) {
        val p = prefs(ctx)
        val enabled = p.getBoolean(KEY_ENABLED, true)
        val uri = p.getString(KEY_URI, null)
        val wm = WorkManager.getInstance(ctx)

        if (!enabled || uri.isNullOrBlank()) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }

        val hour = p.getInt(KEY_HOUR, 2)
        val minute = p.getInt(KEY_MINUTE, 0)

        val now = Calendar.getInstance()
        val target = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (!after(now)) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        val initialDelayMs = max(60_000L, target.timeInMillis - now.timeInMillis)

        val req = PeriodicWorkRequestBuilder<AutoBackupWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
            .build()

        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    fun triggerAsyncBackup(ctx: Context, onDone: ((Boolean) -> Unit)? = null) {
        val appCtx = ctx.applicationContext
        executor.execute {
            val ok = performBackup(appCtx)
            onDone?.invoke(ok)
        }
    }

    fun performBackup(ctx: Context): Boolean {
        synchronized(LOCK) {
            val p = prefs(ctx)
            val uriStr = p.getString(KEY_URI, null)
            if (uriStr.isNullOrBlank()) {
                p.edit().putString(KEY_LAST_STATUS, "Složka není vybrána").apply()
                return false
            }

            val dataFile = File(ctx.filesDir, DATA_FILE)
            if (!dataFile.exists()) {
                p.edit().putString(KEY_LAST_STATUS, "Zatím nejsou uložena žádná data").apply()
                return false
            }

            return try {
                val jsonBytes = dataFile.readBytes()
                val root = DocumentFile.fromTreeUri(ctx, Uri.parse(uriStr))
                if (root == null || !root.exists() || !root.canWrite()) {
                    p.edit().putString(KEY_LAST_STATUS, "Chyba: Do složky nelze zapisovat").apply()
                    return false
                }

                val dayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                val fileName = "zaloha_$dayStr.json"

                root.findFile(fileName)?.delete()
                val targetFile = root.createFile("application/json", fileName)
                if (targetFile == null) {
                    p.edit().putString(KEY_LAST_STATUS, "Chyba: Nepodařilo se vytvořit soubor").apply()
                    return false
                }

                ctx.contentResolver.openOutputStream(targetFile.uri)?.use { out ->
                    out.write(jsonBytes)
                } ?: run {
                    p.edit().putString(KEY_LAST_STATUS, "Chyba: Nelze otevřít výstupní proud").apply()
                    return false
                }

                cleanupOldBackups(root)

                p.edit()
                    .putLong(KEY_LAST_TIME, System.currentTimeMillis())
                    .putString(KEY_LAST_STATUS, "OK ($fileName)")
                    .apply()
                true
            } catch (e: Exception) {
                p.edit().putString(KEY_LAST_STATUS, "Chyba: ${e.message ?: "zápis selhal"}").apply()
                false
            }
        }
    }

    private fun cleanupOldBackups(root: DocumentFile) {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cutoff = System.currentTimeMillis() - 14L * 24L * 60L * 60L * 1000L
        val regex = Regex("^zaloha_(\\d{4}-\\d{2}-\\d{2})\\.json$")
        root.listFiles().forEach { f ->
            val name = f.name ?: return@forEach
            val match = regex.matchEntire(name) ?: return@forEach
            val dateStr = match.groupValues[1]
            val parsed = try { sdf.parse(dateStr)?.time } catch (_: Exception) { null }
            if (parsed != null && parsed < cutoff) {
                f.delete()
            }
        }
    }

    fun getStatusJson(ctx: Context): String {
        val p = prefs(ctx)
        val uri = p.getString(KEY_URI, "") ?: ""
        val label = p.getString(KEY_LABEL, "") ?: ""
        val enabled = p.getBoolean(KEY_ENABLED, true)
        val hour = p.getInt(KEY_HOUR, 2)
        val minute = p.getInt(KEY_MINUTE, 0)
        val lastTime = p.getLong(KEY_LAST_TIME, 0L)
        val lastStatus = p.getString(KEY_LAST_STATUS, "Zatím neproběhla") ?: "Zatím neproběhla"
        val lastTimeText = if (lastTime > 0L) {
            SimpleDateFormat("d.M.yyyy HH:mm", Locale("cs", "CZ")).format(Date(lastTime))
        } else {
            ""
        }
        return JSONObject().apply {
            put("hasFolder", uri.isNotBlank())
            put("folderName", label)
            put("enabled", enabled)
            put("hour", hour)
            put("minute", minute)
            put("lastTimeText", lastTimeText)
            put("lastStatus", lastStatus)
        }.toString()
    }
}
