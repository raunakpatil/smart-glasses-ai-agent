package app.hermesglasses

import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HermesError(message: String) : Exception(message)

/** Talks to the user's own Hermes: signs in, opens voice calls and asks questions. */
class HermesClient(private val store: SecureStore, private val log: (String) -> Unit) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(50, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS).followRedirects(false).build()
    private val refreshing = Mutex()

    var address: String
        get() = store["address"].orEmpty()
        set(value) { store["address"] = normalise(value) }

    val signedIn get() = store["refresh"] != null && address.isNotEmpty()

    fun signOut() = listOf("access", "refresh", "expires", "provider").forEach { store[it] = null }

    // --- Sign-in: system browser + a one-time code sent to this phone only (RFC 8252 + PKCE) ---

    /** Runs a whole sign-in. [open] shows the page in the browser; the password is only ever typed there. */
    suspend fun signIn(open: (Uri) -> Unit) = withContext(Dispatchers.IO) {
        wake()
        val verifier = random(48)
        val state = random(24)
        val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val page = Uri.parse("$address/auth/native/authorize").buildUpon()
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("redirect_uri", "http://127.0.0.1:${server.localPort}/callback")
                .appendQueryParameter("state", state).build()
            withContext(Dispatchers.Main) { open(page) }
            val code = awaitCode(server, state)
            val body = JSONObject().put("code", code).put("code_verifier", verifier)
            saveTokens(json(send(request("/auth/native/token").post(body.body()).build())))
        }
        log("Signed in")
    }

    private fun awaitCode(server: ServerSocket, state: String): String {
        val deadline = System.currentTimeMillis() + 5 * 60_000
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw HermesError("Sign-in took too long. Please try again.")
            server.soTimeout = left.toInt()
            val socket = try { server.accept() } catch (e: SocketTimeoutException) { continue }
            val code = socket.use {
                it.soTimeout = 5_000
                val line = runCatching { it.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty()
                val uri = Uri.parse("http://127.0.0.1" + line.split(" ").getOrElse(1) { "/" })
                val good = uri.path == "/callback" && uri.getQueryParameter("state") == state
                val found = if (good) uri.getQueryParameter("code") else null
                val html = if (found != null) DONE_PAGE else "<p>Nothing here.</p>"
                val bytes = html.toByteArray()
                runCatching {
                    it.getOutputStream().apply {
                        write(("HTTP/1.1 ${if (found != null) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
                        write(bytes)
                        flush()
                    }
                }
                found
            }
            if (code != null) return code
        }
    }

    private fun saveTokens(t: JSONObject) {
        store["access"] = t.getString("access_token")
        store["refresh"] = t.getString("refresh_token")
        store["expires"] = t.optLong("expires_at").toString()
        store["provider"] = t.optString("provider")
    }

    private suspend fun accessToken(force: Boolean = false): String = refreshing.withLock {
        val now = System.currentTimeMillis() / 1000
        val expires = store["expires"]?.toLongOrNull() ?: 0
        store["access"]?.takeIf { !force && expires - now > 60 }?.let { return it }
        val refresh = store["refresh"] ?: throw HermesError("Please sign in first.")
        val body = JSONObject().put("refresh_token", refresh).put("provider", store["provider"].orEmpty())
        val r = send(request("/auth/native/refresh").post(body.body()).build())
        if (r.code == 401 || r.code == 400) {
            r.close()
            signOut()
            throw HermesError("Your sign-in ended. Please sign in again.")
        }
        saveTokens(json(r))
        store["access"]!!
    }

    // --- Requests ---

    /** Hermes Cloud sleeps when idle; the first requests wake it. Waits until Hermes itself answers. */
    suspend fun wake() = withContext(Dispatchers.IO) {
        if (address.isEmpty()) throw HermesError("Enter your Hermes address first.")
        val started = System.currentTimeMillis()
        var told = false
        while (true) {
            val up = try {
                http.newCall(request("/api/status").build()).execute().use { it.code < 500 && isJson(it) }
            } catch (e: IOException) { false }
            if (up) return@withContext
            if (System.currentTimeMillis() - started > WAKE_MS) throw HermesError("Hermes didn't answer. Check the address and your internet.")
            if (!told) { log("Waking Hermes…"); told = true }
            delay(3_000)
        }
    }

    private suspend fun authed(path: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        fun call(token: String) = send(request(path).header("Authorization", "Bearer $token").post(body.body()).build())
        var r = call(accessToken())
        if (r.code == 401) {
            r.close()
            r = call(accessToken(force = true))
        }
        json(r)
    }

    /** Hands the phone's WebRTC offer to Hermes, which opens the GPT-Live call and returns the answer. */
    suspend fun openVoiceCall(sdp: String): JSONObject =
        authed("/api/audio/voice-live/session", JSONObject().put("engine", "gpt-live").put("sdp", sdp).put("history", JSONArray()))

    suspend fun releaseVoiceCall(id: String) {
        authed("/api/audio/voice-live/release", JSONObject().put("engine", "gpt-live").put("release_id", id))
    }

    suspend fun openChat(): HermesChat {
        val ticket = authed("/api/auth/ws-ticket", JSONObject()).getString("ticket")
        return HermesChat(http, "$address/api/ws?ticket=${Uri.encode(ticket)}").also { it.start() }
    }

    private fun request(path: String) = Request.Builder().url(address + path).header("Accept", "application/json")

    private fun send(r: Request): Response = try { http.newCall(r).execute() } catch (e: IOException) {
        throw HermesError("Can't reach Hermes: ${e.message ?: e.javaClass.simpleName}")
    }

    private fun json(r: Response): JSONObject = r.use {
        val text = it.body?.string().orEmpty()
        val parsed = runCatching { JSONObject(text) }.getOrNull()
        if (it.isSuccessful && parsed != null) return parsed
        val detail = parsed?.opt("detail")
        val why = (detail as? JSONObject)?.optString("message") ?: (detail as? String)
        throw HermesError(why?.takeIf { w -> w.isNotBlank() } ?: "Hermes answered with error ${it.code}.")
    }

    private fun isJson(r: Response) = r.header("Content-Type").orEmpty().contains("json")
    private fun JSONObject.body() = toString().toRequestBody("application/json".toMediaType())
    private fun random(n: Int) = base64Url(ByteArray(n).also { SecureRandom().nextBytes(it) })
    private fun base64Url(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    companion object {
        private const val WAKE_MS = 120_000L
        private const val DONE_PAGE = "<!doctype html><meta name=viewport content='width=device-width'><body style='font:18px sans-serif;" +
            "background:#101425;color:#fff;text-align:center;padding-top:20vh'><h2>You're signed in</h2>" +
            "<p><a style='color:#8fb4ff' href='hermesglasses://open'>Back to the app</a></p>"

        /** Only https, so the sign-in and voice never travel unprotected. */
        fun normalise(raw: String): String {
            val host = raw.trim().removePrefix("https://").removePrefix("http://").substringBefore("/").substringBefore("#").trim()
            return if (host.isEmpty()) "" else "https://$host"
        }
    }
}

/** One Hermes conversation. It can only use web search: no files, commands or messages. */
class HermesChat(private val http: OkHttpClient, private val url: String) {
    private val ids = AtomicInteger()
    private val replies = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
    private val turns = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val done = ConcurrentHashMap<String, String>() // answers that arrived before their receipt
    private lateinit var socket: WebSocket
    private lateinit var session: String
    @Volatile var closed = false
        private set

    suspend fun start() {
        val ready = CompletableDeferred<Unit>()
        socket = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { ready.complete(Unit) }
            override fun onMessage(webSocket: WebSocket, text: String) { runCatching { receive(JSONObject(text)) } }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = fail("Hermes closed the connection.")
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                ready.completeExceptionally(HermesError("Can't open a Hermes chat: ${response?.code ?: t.message}"))
                fail("The connection to Hermes dropped.")
            }
        })
        withTimeout(30_000) { ready.await() }
        // No title: Hermes reopens an old chat with the same title, which would grow longer with every call.
        val made = call("session.create", JSONObject().put("source", "gui").put("request_id", UUID.randomUUID().toString())
            .put("toolsets", JSONArray().put("web"))
            .put("client", JSONObject().put("name", "hermes-glasses").put("version", "0.1.0")))
        session = made.getString("session_id")
    }

    /** Asks Hermes and returns its spoken-style answer. */
    suspend fun ask(text: String, context: String): String {
        if (closed) throw HermesError("The connection to Hermes dropped.")
        val receipt = call("prompt.submit", JSONObject().put("session_id", session).put("text", text)
            .put("submission_id", UUID.randomUUID().toString()).put("voice_turn", true)
            .apply { if (context.isNotBlank()) put("voice_context", context.takeLast(6_000)) })
        val id = receipt.getString("admission_id")
        val turn = turns.getOrPut(id) { CompletableDeferred() }
        done.remove(id)?.let { turn.complete(it) }
        return try { withTimeout(180_000) { turn.await() } } finally { turns.remove(id) }
    }

    fun close() {
        closed = true
        if (::socket.isInitialized) socket.close(1000, null)
    }

    private suspend fun call(method: String, params: JSONObject): JSONObject {
        val id = ids.incrementAndGet()
        val reply = CompletableDeferred<JSONObject>()
        replies[id] = reply
        socket.send(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params).toString())
        val r = try { withTimeout(45_000) { reply.await() } } finally { replies.remove(id) }
        r.optJSONObject("error")?.let { throw HermesError("Hermes refused $method: ${it.optString("message")}") }
        return r.getJSONObject("result")
    }

    private fun receive(m: JSONObject) {
        if (m.has("method") && m.has("id")) {
            // Hermes is asking for an approval or a secret. This app never grants either.
            socket.send(JSONObject().put("jsonrpc", "2.0").put("id", m.get("id"))
                .put("error", JSONObject().put("code", -32601).put("message", "not supported by this client")).toString())
            return
        }
        if (m.has("id")) {
            replies.remove(m.optInt("id"))?.complete(m)
            return
        }
        val p = m.optJSONObject("params") ?: return
        if (p.optString("type") != "message.complete") return
        val id = p.optString("admission_id")
        val payload = p.optJSONObject("payload")
        val answer = (payload?.opt("text") as? String)?.takeIf { it.isNotBlank() }
            ?: "Sorry, Hermes couldn't answer that."
        val turn = turns[id]
        if (turn != null) turn.complete(answer) else {
            done[id] = answer
            turns[id]?.let { t -> done.remove(id)?.let(t::complete) }
        }
    }

    private fun fail(why: String) {
        closed = true
        (replies.values).forEach { it.completeExceptionally(HermesError(why)) }
        (turns.values).forEach { it.completeExceptionally(HermesError(why)) }
    }
}
