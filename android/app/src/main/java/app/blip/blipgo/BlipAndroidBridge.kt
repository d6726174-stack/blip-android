package app.blip.blipgo

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.OnLifecycleEvent
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.util.Collections
import java.util.concurrent.Executors

class BlipAndroidBridge(
    private val context: Context,
    private val webViewCallback: (String) -> Unit
) : LifecycleObserver {

    private val TAG = "BlipAndroidBridge"
    private var multicastLock: WifiManager.MulticastLock? = null
    private var discoverySocket: DatagramSocket? = null
    private var isListening = false
    private val discoveryExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val gson = Gson()
    private var lastDiscoveredPc: DiscoveredPc? = null
    private val scope = CoroutineScope(Dispatchers.IO)

    data class DiscoveredPc(
        val ip: String,
        val port: Int,
        val name: String
    )

    @OnLifecycleEvent(Lifecycle.Event.ON_START)
    fun startDiscovery() {
        if (isListening) return
        acquireMulticastLock()
        startUdpListener()
    }

    @OnLifecycleEvent(Lifecycle.Event.ON_STOP)
    fun stopDiscovery() {
        isListening = false
        releaseMulticastLock()
        closeSocket()
    }

    fun getLastDiscoveredPc(): DiscoveredPc? {
        return lastDiscoveredPc
    }

    fun pairWithPc(pcIp: String, pcPort: Int, code: String, deviceName: String) {
        scope.launch {
            try {
                val url = "http://$pcIp:$pcPort/pair"
                val json = JsonObject().apply {
                    addProperty("code", code)
                    addProperty("deviceName", deviceName)
                }
                val client = okhttp3.OkHttpClient.Builder()
                    .build()
                val requestBody = okhttp3.RequestBody.create(
                    okhttp3.MediaType.parse("application/json; charset=utf-8"),
                    json.toString()
                )
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .post(requestBody)
                    .build()
                val response = client.newCall(request).execute()
                val responseBody = response.body?.string() ?: ""
                if (response.isSuccessful) {
                    sendToWebView("blipgo:pairing-result", responseBody)
                } else {
                    sendToWebView("blipgo:pairing-error", "HTTP ${response.code()}: $responseBody")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Pairing failed", e)
                sendToWebView("blipgo:pairing-error", e.message ?: "Unknown error")
            }
        }
    }

    fun syncWithPc(pcIp: String, pcPort: Int, token: String, apiKeysJson: String, manifestJson: String) {
        scope.launch {
            try {
                val url = "http://$pcIp:$pcPort/sync"
                val json = JsonObject().apply {
                    add("apiKeys", gson.fromJson(apiKeysJson, com.google.gson.JsonElement::class.java))
                    add("manifest", gson.fromJson(manifestJson, com.google.gson.JsonElement::class.java))
                }
                val client = okhttp3.OkHttpClient.Builder()
                    .build()
                val requestBody = okhttp3.RequestBody.create(
                    okhttp3.MediaType.parse("application/json; charset=utf-8"),
                    json.toString()
                )
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer $token")
                    .post(requestBody)
                    .build()
                val response = client.newCall(request).execute()
                val responseBody = response.body?.string() ?: ""
                if (response.isSuccessful) {
                    sendToWebView("blipgo:sync-result", responseBody)
                } else {
                    sendToWebView("blipgo:sync-error", "HTTP ${response.code()}: $responseBody")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Sync failed", e)
                sendToWebView("blipgo:sync-error", e.message ?: "Unknown error")
            }
        }
    }

    fun startSseConnection(pcIp: String, pcPort: Int, token: String) {
        scope.launch {
            try {
                val url = "http://$pcIp:$pcPort/events"
                val client = okhttp3.OkHttpClient.Builder()
                    .build()
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Accept", "text/event-stream")
                    .build()
                val call = client.newCall(request)
                val response = call.execute()
                if (!response.isSuccessful) {
                    sendToWebView("blipgo:sse-error", "HTTP ${response.code()}")
                    return@launch
                }
                val body = response.body?.charStream() ?: return@launch
                val reader = java.io.BufferedReader(body)
                var line: String?
                while (!Thread.currentThread().isInterrupted && reader.readLine().also { line = it } != null) {
                    if (line.isNotEmpty()) {
                        sendToWebView("blipgo:sse-message", line)
                    }
                }
            } catch (e: Exception) {
                if (!Thread.currentThread().isInterrupted) {
                    Log.e(TAG, "SSE connection error", e)
                    sendToWebView("blipgo:sse-error", e.message ?: "Connection error")
                }
            }
        }
    }

    private fun acquireMulticastLock() {
        val wifiManager = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifiManager.createMulticastLock("BlipGoMulticastLock")
        multicastLock?.acquire()
    }

    private fun releaseMulticastLock() {
        multicastLock?.release()
        multicastLock = null
    }

    private fun startUdpListener() {
        isListening = true
        discoveryExecutor.execute {
            try {
                discoverySocket = DatagramSocket(54321).apply {
                    setBroadcast(true)
                    setReuseAddress(true)
                }
                val buffer = ByteArray(2048)
                while (isListening && !Thread.currentThread().isInterrupted) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        discoverySocket?.receive(packet)
                        val data = String(packet.data, 0, packet.length)
                        val senderIp = packet.address.hostAddress
                        parseBeacon(data, senderIp, packet.port)
                    } catch (e: Exception) {
                        if (isListening) Log.w(TAG, "UDP receive error", e)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "UDP listener failed", e)
                sendToWebView("blipgo:discovery-error", e.message ?: "Failed to start discovery")
            }
        }
    }

    private fun parseBeacon(json: String, senderIp: String, senderPort: Int) {
        try {
            val obj = gson.fromJson(json, JsonObject::class.java)
            if (obj.has("type") && obj.get("type").asString == "blipgo-beacon") {
                val port = obj.get("port").asInt
                val name = obj.get("name").asString
                lastDiscoveredPc = DiscoveredPc(senderIp, port, name)
                sendToWebView("blipgo:pc-discovered", gson.toJson(lastDiscoveredPc))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse beacon: $json", e)
        }
    }

    private fun closeSocket() {
        discoverySocket?.close()
        discoverySocket = null
    }

    private fun sendToWebView(event: String, data: String) {
        handler.post {
            val payload = JsonObject().apply {
                addProperty("event", event)
                addProperty("data", data)
            }
            webViewCallback(payload.toString())
        }
    }

    fun shutdown() {
        stopDiscovery()
        discoveryExecutor.shutdown()
        scope.cancel()
    }
}