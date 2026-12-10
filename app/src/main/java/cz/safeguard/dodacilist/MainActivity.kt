package cz.safeguard.dodacilist

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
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
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max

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
                    val safeBase = ExportHelper.buildSafeBaseName(note)
                    val safeFileName = "$safeBase.pdf"

                    val pdfDir = File(cacheDir, "pdfs").apply { mkdirs() }
                    pdfDir.listFiles()?.forEach { if (it.isFile) it.delete() }
                    val pdfFile = File(pdfDir, safeFileName)

                    ExportHelper.generateDeliveryNotePdf(note, settings, pdfFile)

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
        fun shareExcelBase64(fileName: String, base64Data: String) {
            Thread {
                try {
                    val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").let {
                        if (it.endsWith(".xlsx", ignoreCase = true)) it else "$it.xlsx"
                    }
                    val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                    val excelDir = File(cacheDir, "excels").apply { mkdirs() }
                    excelDir.listFiles()?.forEach { if (it.isFile) it.delete() }
                    val excelFile = File(excelDir, safeName)
                    excelFile.writeBytes(bytes)

                    val uri = FileProvider.getUriForFile(
                        this@MainActivity,
                        "${packageName}.fileprovider",
                        excelFile
                    )

                    runOnUiThread {
                        val baseTitle = safeName.removeSuffix(".xlsx")
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, baseTitle)
                            putExtra(Intent.EXTRA_TEXT, baseTitle)
                            clipData = ClipData.newRawUri(safeName, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        val chooser = Intent.createChooser(shareIntent, "Sdílet Excel ($safeName)")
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
        fun shareExcel(payloadJson: String) {
            Thread {
                try {
                    val payload = JSONObject(payloadJson)
                    val note = payload.optJSONObject("note") ?: JSONObject()
                    val settings = payload.optJSONObject("settings") ?: JSONObject()
                    val safeBase = ExportHelper.buildSafeBaseName(note)
                    val safeFileName = "$safeBase.xlsx"

                    val excelDir = File(cacheDir, "excels").apply { mkdirs() }
                    excelDir.listFiles()?.forEach { if (it.isFile) it.delete() }
                    val excelFile = File(excelDir, safeFileName)

                    ExportHelper.generateDeliveryNoteXlsx(note, settings, excelFile)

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
            if (!after(now)) add(Calendar.DAY_OF_YEAR, 1)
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
                val targetFile = root.createFile("application/json", fileName) ?: run {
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
            val parsed = try { sdf.parse(match.groupValues[1])?.time } catch (_: Exception) { null }
            if (parsed != null && parsed < cutoff) f.delete()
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
        } else ""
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
