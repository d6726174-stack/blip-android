package app.blip

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import app.blip.blipgo.BlipAndroidBridge
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private var webView: WebView? = null
    private var blipBridge: BlipAndroidBridge? = null
    private val scope = CoroutineScope(Dispatchers.Main)
    private val gson = Gson()

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface", "AddJavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webview)
        setupWebView()
        setupBlipBridge()
        loadWebApp()
    }

    private fun setupWebView() {
        webView?.apply {
            val settings = this.settings
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.allowFileAccessFromFileURLs = true
            settings.allowUniversalAccessFromFileURLs = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.setAppCacheEnabled(true)
            settings.setAppCachePath(cacheDir.absolutePath)
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.supportMultipleWindows = false
            settings.mediaPlaybackRequiresUserGesture = false

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                settings.setForceDark(WebSettings.FORCE_DARK_OFF)
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        view.loadUrl(url)
                        return true
                    }
                    return false
                }

                override fun onReceivedError(view: WebView, request: android.webkit.WebResourceRequest?, error: android.webkit.WebResourceError?) {
                    Log.e("BlipWebView", "WebView error: ${error?.description}")
                }
            }

            webChromeClient = WebChromeClient()

            // Add JavaScript interface for native-to-web communication
            addJavascriptInterface(BlipJsInterface(this@MainActivity), "BlipAndroidBridge")

            // Load local assets
            loadUrl("file:///android_asset/index.html")
        }
    }

    private fun setupBlipBridge() {
        blipBridge = BlipAndroidBridge(this) { jsonPayload ->
            scope.launch {
                try {
                    val payload = JSONObject(jsonPayload)
                    val event = payload.getString("event")
                    val data = payload.getString("data")
                    handleNativeEvent(event, data)
                } catch (e: Exception) {
                    Log.e("BlipBridge", "Failed to parse native event", e)
                }
            }
        }
        lifecycle.addObserver(blipBridge!!)
    }

    private fun loadWebApp() {
        // Web app is loaded in setupWebView()
    }

    private fun handleNativeEvent(event: String, data: String) {
        val js = when (event) {
            "blipgo:pc-discovered" -> """
                if (window.BlipGO?.onPcDiscovered) {
                    window.BlipGO.onPcDiscovered($data);
                }
            """
            "blipgo:pairing-result" -> """
                if (window.BlipGO?.onPairingResult) {
                    window.BlipGO.onPairingResult($data);
                }
            """
            "blipgo:pairing-error" -> """
                if (window.BlipGO?.onPairingError) {
                    window.BlipGO.onPairingError("$data");
                }
            """
            "blipgo:sync-result" -> """
                if (window.BlipGO?.onSyncResult) {
                    window.BlipGO.onSyncResult($data);
                }
            """
            "blipgo:sync-error" -> """
                if (window.BlipGO?.onSyncError) {
                    window.BlipGO.onSyncError("$data");
                }
            """
            "blipgo:sse-message" -> """
                if (window.BlipGO?.onSseMessage) {
                    window.BlipGO.onSseMessage("$data");
                }
            """
            "blipgo:sse-error" -> """
                if (window.BlipGO?.onSseError) {
                    window.BlipGO.onSseError("$data");
                }
            """
            "blipgo:discovery-error" -> """
                if (window.BlipGO?.onDiscoveryError) {
                    window.BlipGO.onDiscoveryError("$data");
                }
            """
            else -> ""
        }
        if (js.isNotBlank()) {
            webView?.evaluateJavascript(js.trimIndent()) { _ -> }
        }
    }

    override fun onDestroy() {
        blipBridge?.shutdown()
        webView?.destroy()
        scope.cancel()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Handle permission results if needed
    }

    // Check and request necessary permissions
    private fun checkPermissions() {
        val requiredPermissions = arrayOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
            android.Manifest.permission.ACCESS_WIFI_STATE,
            android.Manifest.permission.CHANGE_WIFI_MULTICAST_STATE,
            android.Manifest.permission.POST_NOTIFICATIONS
        )
        val missingPermissions = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missingPermissions.isNotEmpty()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                requestPermissions(missingPermissions.toTypedArray(), 1001)
            }
        }
    }
}

// JavaScript Interface for WebView to call native methods
class BlipJsInterface(private val activity: MainActivity) {

    @android.webkit.JavascriptInterface
    fun startPairing(pcIp: String, pcPort: Int, code: String, deviceName: String) {
        activity.blipBridge?.pairWithPc(pcIp, pcPort, code, deviceName)
    }

    @android.webkit.JavascriptInterface
    fun startSync(pcIp: String, pcPort: Int, token: String, apiKeysJson: String, manifestJson: String) {
        activity.blipBridge?.syncWithPc(pcIp, pcPort, token, apiKeysJson, manifestJson)
    }

    @android.webkit.JavascriptInterface
    fun startSse(pcIp: String, pcPort: Int, token: String) {
        activity.blipBridge?.startSseConnection(pcIp, pcPort, token)
    }

    @android.webkit.JavascriptInterface
    fun getDiscoveredPc(): String {
        return activity.blipBridge?.getLastDiscoveredPc()?.let { gson.toJson(it) } ?: "null"
    }

    @android.webkit.JavascriptInterface
    fun getDeviceModel(): String {
        return android.os.Build.MODEL
    }
}