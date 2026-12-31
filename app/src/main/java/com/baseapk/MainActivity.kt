package com.baseapk

import android.app.Activity
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val network = Executors.newSingleThreadExecutor()

    @Suppress("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK
        val web = WebView(this)
        web.setBackgroundColor(android.graphics.Color.BLACK)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(NseBridge(web), "NseBridge")
        web.webChromeClient = WebChromeClient()
        web.webViewClient = WebViewClient()
        setContentView(web)
        web.loadUrl("file:///android_asset/chart.html")
    }

    inner class NseBridge(private val web: WebView) {
        @JavascriptInterface
        fun fetch(url: String, requestId: String) {
            if (!url.startsWith("https://query1.finance.yahoo.com/v8/finance/chart/")) {
                val script = "window.__nseFetch(" + org.json.JSONObject.quote(requestId) + ",null,'Blocked URL')"
                web.post { web.evaluateJavascript(script, null) }
                return
            }
            network.execute {
                var connection: HttpURLConnection? = null
                try {
                    connection = URL(url).openConnection() as HttpURLConnection
                    connection.connectTimeout = 15000
                    connection.readTimeout = 20000
                    connection.setRequestProperty("User-Agent", "Mozilla/5.0")
                    connection.setRequestProperty("Accept", "application/json")
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val body = stream.bufferedReader().use { it.readText() }
                    val id = org.json.JSONObject.quote(requestId)
                    val data = org.json.JSONObject.quote(body)
                    web.post { web.evaluateJavascript("window.__nseFetch(" + id + "," + data + ",null)", null) }
                } catch (e: Exception) {
                    val id = org.json.JSONObject.quote(requestId)
                    val error = org.json.JSONObject.quote(e.message ?: "Network error")
                    web.post { web.evaluateJavascript("window.__nseFetch(" + id + ",null," + error + ")", null) }
                } finally {
                    connection?.disconnect()
                }
            }
        }
    }

    override fun onDestroy() {
        network.shutdownNow()
        super.onDestroy()
    }
}
