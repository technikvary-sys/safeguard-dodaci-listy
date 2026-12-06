package cz.safeguard.dodacilist

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val dataFileName = "safeguard_dl_data.json"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            webChromeClient = WebChromeClient()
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
