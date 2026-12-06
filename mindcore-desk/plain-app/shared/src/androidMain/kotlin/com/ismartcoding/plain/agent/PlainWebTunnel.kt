package com.ismartcoding.plain.agent

import android.content.Context
import android.os.Build
import com.ismartcoding.plain.HttpServerManager
import com.ismartcoding.plain.Prefs
import com.ismartcoding.plain.lib.logcat.LogCat
import com.ismartcoding.plain.services.HttpServerForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * MindCore-Desk "Open web app" tunnel (phone side).
 *
 * The console asks for it with the CDAP command widget `plainweb_tunnel` ({url, ticket}). The phone then opens ONE
 * WebSocket to the MindCore-Desk server and relays the console's Plain web window to this app's own Plain HTTP
 * server on 127.0.0.1 (GraphQL, /auth, /fs, /upload, /screen ...). Operator auth is enforced by the MindCore-Desk
 * console session that opened the tunnel. Browser Cookie/Origin from the console are stripped; the phone injects
 * its Local runtime Bearer so the Plain HTTP server treats the console as an already-authorized local client
 * (unattended — no phone password / approve prompt).
 *
 * Frames: JSON text for control, binary = [kind:u8][streamId:u32 BE][payload].
 *
 * STRICT ONE-WAY: the phone only listens and answers. It never sends a request to the server, never opens a
 * stream of its own and never reads anything from the server or from other devices. Everything it sends is an
 * answer (hello, res, res_end, err, ws_opened, ws_close, response/WS frames) to a stream the console opened, and
 * every request it serves goes ONLY to this app's own server on 127.0.0.1. The server enforces the same rule and
 * drops the tunnel on any phone-initiated message. The tunnel only exists while a console window uses it and
 * closes itself after IDLE_CLOSE_MS without console requests.
 */
object PlainWebTunnel {
    private const val TAG = "PlainWebTunnel"
    private const val K_REQ_BODY = 1
    private const val K_RES_BODY = 2
    private const val K_WS_BIN = 3
    private const val K_WS_TEXT = 4
    private const val CHUNK = 64 * 1024
    private const val WINDOW = 2L * 1024 * 1024
    private const val MAX_REQ_BODY = 128 * 1024 * 1024
    private const val IDLE_CLOSE_MS = 10L * 60 * 1000
    /** The only control messages the phone may send: answers. */
    private val PHONE_OUT = setOf("hello", "res", "res_end", "err", "ws_opened", "ws_close")
    /** The only control messages the phone accepts: console instructions. */
    private val CONSOLE_IN = setOf("req", "req_end", "cancel", "ack", "ws_open", "ws_close")

    /** A console request path: must be a plain absolute path on this app's own local server. */
    private fun safeLocalPath(path: String): String? {
        if (!path.startsWith("/") || path.startsWith("//")) return null
        if (path.contains('\\') || path.any { it.isISOControl() }) return null
        // Re-parse: the resolved target must still be this app's own loopback server.
        val u = "http://127.0.0.1:8080$path".toHttpUrlOrNull() ?: return null
        if (u.host != "127.0.0.1") return null
        return path
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    private val STRIP_REQ = setOf(
        "host", "connection", "keep-alive", "upgrade", "te", "trailer", "transfer-encoding", "content-length",
        "authorization", "cookie", "origin", "referer", "proxy-authorization", "proxy-connection",
        "sec-websocket-key", "sec-websocket-version", "sec-websocket-extensions", "sec-websocket-accept",
    )

    private val tunnelClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
    private val localHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .writeTimeout(5, TimeUnit.MINUTES)
            .build()
    }
    private val localWs: OkHttpClient by lazy {
        localHttp.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    }

    @Volatile
    private var current: Session? = null

    fun isOpen(): Boolean = current != null

    /** Validates the target and (re)opens the tunnel. Returns "ok" or an error string for the CDAP response. */
    fun open(context: Context, url: String, ticket: String): String {
        if (ticket.length < 32 || !ticket.all { it.isLetterOrDigit() }) return "invalid_ticket"
        val uri = runCatching { URI(url) }.getOrNull() ?: return "invalid_url"
        val host = uri.host?.lowercase().orEmpty()
        val cdapUri = runCatching { URI(BetterDeskAgentConfig.cdapWsUrl) }.getOrNull()
        val cdapHost = cdapUri?.host?.lowercase().orEmpty()
        val allowedHosts = setOf(cdapHost, BetterDeskAgentConfig.publicFallbackHost.lowercase(), BetterDeskAgentConfig.publicHost.lowercase())
        val schemeOk = uri.scheme == "wss" || (uri.scheme == "ws" && host == cdapHost && cdapUri?.scheme == "ws")
        if (!schemeOk || host.isEmpty() || host !in allowedHosts || uri.path != "/plainweb-tunnel") {
            LogCat.e("$TAG: refused tunnel target $url")
            return "refused_target"
        }
        current?.close("replaced")
        val session = Session(context.applicationContext, "$url?ticket=$ticket")
        current = session
        session.start()
        return "ok"
    }

    private fun frame(kind: Int, id: Int, data: ByteArray, off: Int = 0, len: Int = data.size): ByteString {
        val out = ByteArray(5 + len)
        out[0] = kind.toByte()
        out[1] = (id ushr 24).toByte()
        out[2] = (id ushr 16).toByte()
        out[3] = (id ushr 8).toByte()
        out[4] = id.toByte()
        System.arraycopy(data, off, out, 5, len)
        return out.toByteString()
    }

    private class PendingReq(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
    ) {
        val body = ByteArrayOutputStream()
        @Volatile var call: Call? = null
        @Volatile var cancelled = false
        private val lock = Object()
        private var unacked = 0L
        fun sent(n: Int) = synchronized(lock) { unacked += n }
        fun ack(n: Long) = synchronized(lock) { unacked -= n; lock.notifyAll() }
        /** Waits until the console has drained enough of this response. False if it stalled too long. */
        fun awaitWindow(): Boolean {
            val deadline = System.currentTimeMillis() + 120_000
            synchronized(lock) {
                while (unacked > WINDOW && !cancelled) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) return false
                    lock.wait(minOf(left, 1000))
                }
            }
            return !cancelled
        }
    }

    private class Session(val ctx: Context, val url: String) : WebSocketListener() {
        @Volatile var ws: WebSocket? = null
        @Volatile var closed = false
        @Volatile var lastConsoleActivity = System.currentTimeMillis()
        val reqs = ConcurrentHashMap<Int, PendingReq>()
        val socks = ConcurrentHashMap<Int, WebSocket>()

        fun start() {
            ws = tunnelClient.newWebSocket(Request.Builder().url(url).build(), this)
            scope.launch {
                while (!closed) {
                    delay(30_000)
                    if (!closed && reqs.isEmpty() && socks.isEmpty() && System.currentTimeMillis() - lastConsoleActivity > IDLE_CLOSE_MS) {
                        LogCat.d("$TAG: no console requests for a while, closing tunnel")
                        close("idle")
                    }
                }
            }
        }

        fun close(reason: String) {
            closed = true
            runCatching { ws?.close(1000, reason) }
            cleanup()
        }

        private fun cleanup() {
            reqs.values.forEach { it.cancelled = true; runCatching { it.call?.cancel() } }
            reqs.clear()
            socks.values.forEach { runCatching { it.close(1001, "tunnel closed") } }
            socks.clear()
            if (current === this) current = null
        }

        fun port(): Int = Prefs.httpPort.value.takeIf { it in 1..65535 } ?: 8080

        private fun sendJson(obj: JsonObject) {
            val t = obj["t"]?.jsonPrimitive?.contentOrNull
            if (t == null || t !in PHONE_OUT) {
                LogCat.e("$TAG: one-way policy: refusing to send '$t'")
                return
            }
            val id = obj["id"]?.jsonPrimitive?.intOrNull
            // Answers only for streams the console opened and that are still alive (hello has no stream).
            if (t != "hello" && (id == null || id <= 0)) return
            ws?.send(obj.toString())
        }

        private fun sendBin(bs: ByteString) {
            val w = ws ?: return
            var spins = 0
            while (w.queueSize() > 8L * 1024 * 1024 && !closed && spins < 3000) { Thread.sleep(10); spins++ }
            w.send(bs)
        }

        private fun probe(): Boolean = runCatching {
            localHttp.newBuilder().readTimeout(2, TimeUnit.SECONDS).connectTimeout(2, TimeUnit.SECONDS).build()
                .newCall(Request.Builder().url("http://127.0.0.1:${port()}/health").build()).execute().use { true }
        }.getOrDefault(false)

        override fun onOpen(webSocket: WebSocket, response: Response) {
            scope.launch {
                var reachable = probe()
                if (!reachable) {
                    // The admin explicitly opened the web app: start Plain's own web service (shows its normal
                    // foreground notification on the phone) and give it a few seconds.
                    runCatching { HttpServerForegroundService.start(ctx) }
                    repeat(12) {
                        if (!reachable) { delay(500); reachable = probe() }
                    }
                }
                sendJson(buildJsonObject {
                    put("t", "hello")
                    put("proto", 1)
                    put("http_port", port())
                    put("server_state", HttpServerManager.httpServerState.value.name)
                    put("http_reachable", reachable)
                    put("app_version", BetterDeskAgentConfig.appVersion)
                    put("model", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                })
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            val t = msg["t"]?.jsonPrimitive?.contentOrNull ?: return
            if (t !in CONSOLE_IN) return
            val id = msg["id"]?.jsonPrimitive?.intOrNull ?: 0
            if (id <= 0) return
            lastConsoleActivity = System.currentTimeMillis()
            when (t) {
                "req" -> {
                    val headers = (msg["headers"] as? JsonObject)?.mapNotNull { (k, v) ->
                        val value = (v as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                        k.lowercase() to value
                    }?.toMap() ?: emptyMap()
                    val path = safeLocalPath(msg["path"]?.jsonPrimitive?.contentOrNull ?: "/")
                    if (path == null || reqs.containsKey(id)) {
                        sendJson(buildJsonObject { put("t", "err"); put("id", id); put("message", "Refused request path") })
                        return
                    }
                    reqs[id] = PendingReq(
                        method = msg["method"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "GET",
                        path = path,
                        headers = headers,
                    )
                }
                "req_end" -> reqs[id]?.let { p -> scope.launch { executeHttp(id, p) } }
                "cancel" -> reqs.remove(id)?.let { it.cancelled = true; runCatching { it.call?.cancel() }; it.ack(0) }
                "ack" -> reqs[id]?.ack(msg["n"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L)
                "ws_open" -> openLocalWs(id, msg)
                "ws_close" -> {
                    val code = msg["code"]?.jsonPrimitive?.intOrNull ?: 1000
                    val reason = (msg["reason"]?.jsonPrimitive?.contentOrNull ?: "").take(120)
                    socks.remove(id)?.let { runCatching { it.close(if (code in 1000..4999 && code != 1005 && code != 1006) code else 1000, reason) } }
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (bytes.size < 5) return
            lastConsoleActivity = System.currentTimeMillis()
            val arr = bytes.toByteArray()
            val kind = arr[0].toInt() and 0xff
            val id = ((arr[1].toInt() and 0xff) shl 24) or ((arr[2].toInt() and 0xff) shl 16) or
                ((arr[3].toInt() and 0xff) shl 8) or (arr[4].toInt() and 0xff)
            when (kind) {
                K_REQ_BODY -> reqs[id]?.let { p ->
                    if (p.body.size() + arr.size - 5 > MAX_REQ_BODY) {
                        reqs.remove(id)
                        sendJson(buildJsonObject { put("t", "err"); put("id", id); put("message", "Request body too large") })
                    } else {
                        p.body.write(arr, 5, arr.size - 5)
                    }
                }
                K_WS_BIN -> socks[id]?.send(arr.copyOfRange(5, arr.size).toByteString())
                K_WS_TEXT -> socks[id]?.send(String(arr, 5, arr.size - 5, Charsets.UTF_8))
            }
        }

        private fun executeHttp(id: Int, p: PendingReq) {
            var response: Response? = null
            try {
                val target = "http://127.0.0.1:${port()}${if (p.path.startsWith("/")) p.path else "/" + p.path}".toHttpUrlOrNull()
                    ?: throw IllegalArgumentException("Invalid path")
                val hb = Headers.Builder()
                p.headers.forEach { (k, v) -> if (k !in STRIP_REQ) runCatching { hb.addUnsafeNonAscii(k, v) } }
                // Unattended Local privilege for console-opened tunnel (operator already signed into MindCore-Desk).
                runCatching {
                    val bearer = com.ismartcoding.plain.rust.RustRuntime.authBearer()
                    if (!bearer.isNullOrBlank()) {
                        hb.removeAll("Authorization")
                        hb.add("Authorization", "Bearer $bearer")
                        val cid = Prefs.clientId.value
                        if (cid.isNotBlank()) {
                            hb.removeAll("c-id")
                            hb.add("c-id", cid)
                        }
                    }
                }
                val bytes = p.body.toByteArray()
                val needsBody = p.method in setOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT")
                val permitsBody = p.method !in setOf("GET", "HEAD")
                val body = if (needsBody || (permitsBody && bytes.isNotEmpty())) bytes.toRequestBody(null) else null
                val call = localHttp.newCall(Request.Builder().url(target).headers(hb.build()).method(p.method, body).build())
                p.call = call
                if (p.cancelled) return
                val resp = call.execute()
                response = resp
                sendJson(buildJsonObject {
                    put("t", "res")
                    put("id", id)
                    put("status", resp.code)
                    put("headers", buildJsonArray {
                        for (i in 0 until resp.headers.size) {
                            add(buildJsonArray { add(JsonPrimitive(resp.headers.name(i))); add(JsonPrimitive(resp.headers.value(i))) })
                        }
                    })
                })
                if (p.method != "HEAD") {
                    val input = resp.body.byteStream()
                    val buf = ByteArray(CHUNK)
                    while (!p.cancelled && !closed) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        if (!p.awaitWindow()) throw IllegalStateException("Console stopped reading")
                        p.sent(n)
                        sendBin(frame(K_RES_BODY, id, buf, 0, n))
                    }
                }
                if (!p.cancelled) sendJson(buildJsonObject { put("t", "res_end"); put("id", id) })
            } catch (e: Exception) {
                if (!p.cancelled && !closed) {
                    val refused = e is java.net.ConnectException
                    sendJson(buildJsonObject {
                        put("t", "err")
                        put("id", id)
                        put("message", if (refused) "The Plain web server on the phone is not running (port ${port()}). Turn on Web console in the MindCore-Desk app." else (e.message ?: e.javaClass.simpleName))
                    })
                }
            } finally {
                runCatching { response?.close() }
                reqs.remove(id)
            }
        }

        private fun openLocalWs(id: Int, msg: JsonObject) {
            val path = safeLocalPath(msg["path"]?.jsonPrimitive?.contentOrNull ?: "/")
            if (path == null || socks.containsKey(id)) {
                sendJson(buildJsonObject { put("t", "ws_close"); put("id", id); put("code", 1008); put("reason", "Refused path") })
                return
            }
            val headers = msg["headers"] as? JsonObject
            val rb = Request.Builder().url("http://127.0.0.1:${port()}$path")
            (headers?.get("sec-websocket-protocol") as? JsonPrimitive)?.contentOrNull?.let { rb.header("Sec-WebSocket-Protocol", it) }
            (headers?.get("user-agent") as? JsonPrimitive)?.contentOrNull?.let { rb.header("User-Agent", it) }
            localWs.newWebSocket(rb.build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    socks[id] = webSocket
                    sendJson(buildJsonObject {
                        put("t", "ws_opened")
                        put("id", id)
                        put("protocol", response.header("Sec-WebSocket-Protocol") ?: "")
                    })
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    sendBin(frame(K_WS_TEXT, id, text.toByteArray(Charsets.UTF_8)))
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    sendBin(frame(K_WS_BIN, id, bytes.toByteArray()))
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    runCatching { webSocket.close(code, null) }
                    if (socks.remove(id) != null) sendJson(buildJsonObject { put("t", "ws_close"); put("id", id); put("code", code); put("reason", reason.take(120)) })
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (socks.remove(id) != null) sendJson(buildJsonObject { put("t", "ws_close"); put("id", id); put("code", code); put("reason", reason.take(120)) })
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val wasOpen = socks.remove(id) != null
                    sendJson(buildJsonObject {
                        put("t", "ws_close")
                        put("id", id)
                        put("code", if (wasOpen) 1011 else (response?.code ?: 1011).coerceIn(1000, 4999).let { if (it < 3000) 1011 else it })
                        put("reason", (t.message ?: "local websocket failed").take(120))
                    })
                }
            })
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            runCatching { webSocket.close(1000, null) }
            closed = true
            cleanup()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            closed = true
            cleanup()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            LogCat.e("$TAG: tunnel failed: ${t.message}")
            closed = true
            cleanup()
        }
    }
}
