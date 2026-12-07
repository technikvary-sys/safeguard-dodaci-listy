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
                    val dlNumber = note.optString("number", "DL").ifBlank { "DL" }
                    val safeFileName = dlNumber.replace(Regex("[^a-zA-Z0-9._-]"), "_") + ".pdf"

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
                            putExtra(Intent.EXTRA_SUBJECT, dlNumber)
                            putExtra(Intent.EXTRA_TEXT, dlNumber)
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
                    val dlNumber = note.optString("number", "DL").ifBlank { "DL" }
                    val safeFileName = dlNumber.replace(Regex("[^a-zA-Z0-9._-]"), "_") + ".xlsx"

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
                            putExtra(Intent.EXTRA_SUBJECT, dlNumber)
                            putExtra(Intent.EXTRA_TEXT, dlNumber)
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

    private fun generateDeliveryNoteXlsx(note: JSONObject, settings: JSONObject, outFile: File) {
        val dlNumber = note.optString("number", "")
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
        val custIco = cust.optString("ico", "")
        val custDic = cust.optString("dic", "")

        val custBlock = buildString {
            append(custName)
            if (custAddr.isNotBlank()) append("\n$custAddr")
            append(if (custIco.isNotBlank()) "\nIČ: $custIco" else "\nIČ:")
            if (custDic.isNotBlank()) append("\nDIČ: $custDic")
        }

        val items = note.optJSONArray("items") ?: JSONArray()
        val totalRows = max(12, items.length())

        val merges = mutableListOf<String>()
        val rowsXml = StringBuilder()

        fun strCell(ref: String, style: Int, value: String): String {
            return """<c r="$ref" s="$style" t="inlineStr"><is><t xml:space="preserve">${xmlEsc(value)}</t></is></c>"""
        }

        fun emptyCell(ref: String, style: Int): String = """<c r="$ref" s="$style"/>"""

        fun numCell(ref: String, style: Int, value: String): String = """<c r="$ref" s="$style"><v>$value</v></c>"""

        fun formulaCell(ref: String, style: Int, formula: String): String = """<c r="$ref" s="$style"><f>$formula</f></c>"""

        // Row 1: Nadpis + cislo DL
        merges.add("A1:E1")
        rowsXml.append("""<row r="1" ht="26" customHeight="1">""")
        rowsXml.append(strCell("A1", 1, "DODACÍ LIST"))
        rowsXml.append(emptyCell("B1", 1))
        rowsXml.append(emptyCell("C1", 1))
        rowsXml.append(emptyCell("D1", 1))
        rowsXml.append(emptyCell("E1", 1))
        rowsXml.append(strCell("F1", 9, "číslo:"))
        rowsXml.append(strCell("G1", 9, dlNumber))
        rowsXml.append("</row>")

        // Row 2: Mezera
        rowsXml.append("""<row r="2" ht="8" customHeight="1"/>""")

        // Row 3: Hlavicky Dodavatel / Odberatel
        merges.add("A3:C3")
        merges.add("D3:G3")
        rowsXml.append("""<row r="3" ht="20" customHeight="1">""")
        rowsXml.append(strCell("A3", 8, "DODAVATEL:"))
        rowsXml.append(emptyCell("B3", 8))
        rowsXml.append(emptyCell("C3", 8))
        rowsXml.append(strCell("D3", 8, "ODBĚRATEL:"))
        rowsXml.append(emptyCell("E3", 8))
        rowsXml.append(emptyCell("F3", 8))
        rowsXml.append(emptyCell("G3", 8))
        rowsXml.append("</row>")

        // Row 4: Udaje Dodavatel / Odberatel
        merges.add("A4:C4")
        merges.add("D4:G4")
        rowsXml.append("""<row r="4" ht="74" customHeight="1">""")
        rowsXml.append(strCell("A4", 10, supBlock))
        rowsXml.append(emptyCell("B4", 10))
        rowsXml.append(emptyCell("C4", 10))
        rowsXml.append(strCell("D4", 10, custBlock))
        rowsXml.append(emptyCell("E4", 10))
        rowsXml.append(emptyCell("F4", 10))
        rowsXml.append(emptyCell("G4", 10))
        rowsXml.append("</row>")

        // Row 5: Datum vystaveni + PCO
        merges.add("A5:C5")
        merges.add("D5:G5")
        rowsXml.append("""<row r="5" ht="20" customHeight="1">""")
        rowsXml.append(strCell("A5", 4, "Datum vystavení: $dateStr"))
        rowsXml.append(emptyCell("B5", 4))
        rowsXml.append(emptyCell("C5", 4))
        rowsXml.append(strCell("D5", 4, "Číslo PCO: $pcoStr"))
        rowsXml.append(emptyCell("E5", 4))
        rowsXml.append(emptyCell("F5", 4))
        rowsXml.append(emptyCell("G5", 4))
        rowsXml.append("</row>")

        // Row 6: Mezera
        rowsXml.append("""<row r="6" ht="8" customHeight="1"/>""")

        // Row 7: Hlavicka tabulky polozek (shodna s PDF)
        rowsXml.append("""<row r="7" ht="28" customHeight="1">""")
        rowsXml.append(strCell("A7", 3, "Pol."))
        rowsXml.append(strCell("B7", 3, "Druh dodávky"))
        rowsXml.append(strCell("C7", 3, "Počet"))
        rowsXml.append(strCell("D7", 3, "Jedn."))
        rowsXml.append(strCell("E7", 3, "% DPH"))
        rowsXml.append(strCell("F7", 3, "Cena za j.\nbez DPH"))
        rowsXml.append(strCell("G7", 3, "Cena celkem\ns DPH"))
        rowsXml.append("</row>")

        // Rows 8..: Polozky
        val firstItemRow = 8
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

                rowsXml.append(numCell("A$r", 5, "${i + 1}"))
                rowsXml.append(strCell("B$r", 4, name))
                rowsXml.append(numCell("C$r", 5, qtyXml))
                rowsXml.append(strCell("D$r", 5, unit))
                rowsXml.append(emptyCell("E$r", 5))
                if (price != null) {
                    rowsXml.append(numCell("F$r", 6, String.format(Locale.US, "%.2f", price)))
                } else {
                    rowsXml.append(emptyCell("F$r", 6))
                }
            } else {
                rowsXml.append(emptyCell("A$r", 5))
                rowsXml.append(emptyCell("B$r", 4))
                rowsXml.append(emptyCell("C$r", 5))
                rowsXml.append(emptyCell("D$r", 5))
                rowsXml.append(emptyCell("E$r", 5))
                rowsXml.append(emptyCell("F$r", 6))
            }
            rowsXml.append(
                formulaCell(
                    "G$r",
                    6,
                    "IF(OR(C$r=&quot;&quot;,F$r=&quot;&quot;),&quot;&quot;,ROUND(C$r*F$r*(1+IF(E$r=&quot;&quot;,0,IF(E$r&lt;1,E$r,E$r/100))),2))"
                )
            )
            rowsXml.append("</row>")
        }

        val lastItemRow = firstItemRow + totalRows - 1

        // Spodni cast navazujici primo pod tabulkou (shodna s PDF)
        val b0 = lastItemRow + 1
        val b1 = b0 + 1
        val b2 = b0 + 2
        val b3 = b0 + 3
        val b4 = b0 + 4
        val b5 = b0 + 5
        val b6 = b0 + 6

        merges.add("C$b0:D$b0")
        merges.add("E$b0:E$b1")
        merges.add("F$b0:G$b1")
        merges.add("C$b1:D$b1")
        merges.add("C$b2:D$b2")
        merges.add("C$b3:D$b3")
        merges.add("E$b2:F$b6")
        merges.add("G$b2:G$b6")
        merges.add("A$b4:D$b4")
        merges.add("A$b5:B$b5")
        merges.add("C$b5:D$b5")
        merges.add("A$b6:B$b6")
        merges.add("C$b6:D$b6")

        // b0: DPH hlavicka + K uhrade (horni polovina)
        rowsXml.append("""<row r="$b0" ht="18" customHeight="1">""")
        rowsXml.append(strCell("A$b0", 3, "DPH %"))
        rowsXml.append(strCell("B$b0", 3, "Celkem Kč bez DPH"))
        rowsXml.append(strCell("C$b0", 3, "DPH Kč"))
        rowsXml.append(emptyCell("D$b0", 3))
        rowsXml.append(strCell("E$b0", 9, "K úhradě"))
        rowsXml.append(formulaCell("F$b0", 7, "SUM(G$firstItemRow:G$lastItemRow)"))
        rowsXml.append(emptyCell("G$b0", 7))
        rowsXml.append("</row>")

        // b1: DPH radek 1 + K uhrade (dolni polovina)
        rowsXml.append("""<row r="$b1" ht="18" customHeight="1">""")
        rowsXml.append(emptyCell("A$b1", 5))
        rowsXml.append(emptyCell("B$b1", 6))
        rowsXml.append(formulaCell("C$b1", 6, "IF(OR(A$b1=&quot;&quot;,B$b1=&quot;&quot;),&quot;&quot;,ROUND(B$b1*IF(A$b1&lt;1,A$b1,A$b1/100),2))"))
        rowsXml.append(emptyCell("D$b1", 6))
        rowsXml.append(emptyCell("E$b1", 9))
        rowsXml.append(emptyCell("F$b1", 7))
        rowsXml.append(emptyCell("G$b1", 7))
        rowsXml.append("</row>")

        // b2: DPH radek 2 + Zacatek podpisu
        rowsXml.append("""<row r="$b2" ht="18" customHeight="1">""")
        rowsXml.append(emptyCell("A$b2", 5))
        rowsXml.append(emptyCell("B$b2", 6))
        rowsXml.append(formulaCell("C$b2", 6, "IF(OR(A$b2=&quot;&quot;,B$b2=&quot;&quot;),&quot;&quot;,ROUND(B$b2*IF(A$b2&lt;1,A$b2,A$b2/100),2))"))
        rowsXml.append(emptyCell("D$b2", 6))
        rowsXml.append(strCell("E$b2", 10, "Podpis dodavatele:"))
        rowsXml.append(emptyCell("F$b2", 10))
        rowsXml.append(strCell("G$b2", 10, "Podpis odběratele:"))
        rowsXml.append("</row>")

        // b3: DPH radek 3
        rowsXml.append("""<row r="$b3" ht="18" customHeight="1">""")
        rowsXml.append(emptyCell("A$b3", 5))
        rowsXml.append(emptyCell("B$b3", 6))
        rowsXml.append(formulaCell("C$b3", 6, "IF(OR(A$b3=&quot;&quot;,B$b3=&quot;&quot;),&quot;&quot;,ROUND(B$b3*IF(A$b3&lt;1,A$b3,A$b3/100),2))"))
        rowsXml.append(emptyCell("D$b3", 6))
        rowsXml.append(emptyCell("E$b3", 10))
        rowsXml.append(emptyCell("F$b3", 10))
        rowsXml.append(emptyCell("G$b3", 10))
        rowsXml.append("</row>")

        // b4: Poznamka
        val rawNote = note.optString("note", "").trim()
        rowsXml.append("""<row r="$b4" ht="28" customHeight="1">""")
        rowsXml.append(strCell("A$b4", 10, "Poznámka: $rawNote"))
        rowsXml.append(emptyCell("B$b4", 10))
        rowsXml.append(emptyCell("C$b4", 10))
        rowsXml.append(emptyCell("D$b4", 10))
        rowsXml.append(emptyCell("E$b4", 10))
        rowsXml.append(emptyCell("F$b4", 10))
        rowsXml.append(emptyCell("G$b4", 10))
        rowsXml.append("</row>")

        // b5 & b6: SPZ, Prevzal, Expedoval, Datum predani
        val spz = note.optString("spz", "")
        val prevzal = note.optString("prevzal", "")
        val expedoval = note.optString("expedoval", "")
        val handDate = formatDateCz(note.optString("handoverDate", ""))

        rowsXml.append("""<row r="$b5" ht="22" customHeight="1">""")
        rowsXml.append(strCell("A$b5", 4, "SPZ: $spz"))
        rowsXml.append(emptyCell("B$b5", 4))
        rowsXml.append(strCell("C$b5", 4, "Převzal: $prevzal"))
        rowsXml.append(emptyCell("D$b5", 4))
        rowsXml.append(emptyCell("E$b5", 10))
        rowsXml.append(emptyCell("F$b5", 10))
        rowsXml.append(emptyCell("G$b5", 10))
        rowsXml.append("</row>")

        rowsXml.append("""<row r="$b6" ht="22" customHeight="1">""")
        rowsXml.append(strCell("A$b6", 4, "Expedoval: $expedoval"))
        rowsXml.append(emptyCell("B$b6", 4))
        rowsXml.append(strCell("C$b6", 4, "Datum předání: $handDate"))
        rowsXml.append(emptyCell("D$b6", 4))
        rowsXml.append(emptyCell("E$b6", 10))
        rowsXml.append(emptyCell("F$b6", 10))
        rowsXml.append(emptyCell("G$b6", 10))
        rowsXml.append("</row>")

        val mergesXml = merges.joinToString("") { """<mergeCell ref="$it"/>""" }

        val sheetXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <sheetViews><sheetView workbookViewId="0"/></sheetViews>
  <sheetFormatPr defaultRowHeight="18"/>
  <cols>
    <col min="1" max="1" width="7" customWidth="1"/>
    <col min="2" max="2" width="36" customWidth="1"/>
    <col min="3" max="3" width="10" customWidth="1"/>
    <col min="4" max="4" width="12" customWidth="1"/>
    <col min="5" max="5" width="10" customWidth="1"/>
    <col min="6" max="6" width="16" customWidth="1"/>
    <col min="7" max="7" width="17" customWidth="1"/>
  </cols>
  <sheetData>$rowsXml</sheetData>
  <mergeCells count="${merges.size}">$mergesXml</mergeCells>
  <pageSetup paperSize="9" orientation="portrait"/>
</worksheet>"""

        val contentTypesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
</Types>"""

        val rootRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

        val workbookXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
    <sheet name="Dodací list" sheetId="1" r:id="rId1"/>
  </sheets>
</workbook>"""

        val workbookRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""

        val stylesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <numFmts count="1">
    <numFmt numFmtId="164" formatCode="#,##0.00&quot; Kč&quot;"/>
  </numFmts>
  <fonts count="3">
    <font><sz val="10"/><name val="Arial"/></font>
    <font><b/><sz val="10"/><name val="Arial"/></font>
    <font><b/><sz val="15"/><name val="Arial"/></font>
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
  <cellXfs count="11">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
    <xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1" applyAlignment="1"><alignment vertical="center"/></xf>
    <xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
    <xf numFmtId="164" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="164" fontId="1" fillId="2" borderId="1" xfId="0" applyNumberFormat="1" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center"/></xf>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="center"/></xf>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment horizontal="left" vertical="top" wrapText="1"/></xf>
  </cellXfs>
  <cellStyles count="1">
    <cellStyle name="Normal" xfId="0" builtinId="0"/>
  </cellStyles>
</styleSheet>"""

        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            fun addEntry(path: String, content: String) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            addEntry("[Content_Types].xml", contentTypesXml)
            addEntry("_rels/.rels", rootRelsXml)
            addEntry("xl/workbook.xml", workbookXml)
            addEntry("xl/_rels/workbook.xml.rels", workbookRelsXml)
            addEntry("xl/styles.xml", stylesXml)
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
            val fillGrayNum = Paint().apply { color = Color.rgb(239, 239, 239); style = Paint.Style.FILL }
            val fillStripe = Paint().apply { color = Color.rgb(247, 247, 247); style = Paint.Style.FILL }
            val fillWhite = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }

            val tpRegular = { sz: Float -> TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sz; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL) } }
            val tpBold = { sz: Float -> TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sz; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) } }
            val tpItalic = { sz: Float -> TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = sz; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC) } }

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

            val dateStr = formatDateCz(note.optString("date", ""))
            val pcoStr = note.optString("pco", "").ifBlank { note.optString("orderNum", "") }
            drawLabelValue(canvas, "Datum vystavení: ", dateStr, left + 2f, y + 9f, tpRegular(9.5f), tpBold(9.5f))
            drawLabelValue(canvas, "Číslo PCO: ", pcoStr, left + halfW + 2f, y + 9f, tpRegular(9.5f), tpBold(9.5f))
            y += 15f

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
