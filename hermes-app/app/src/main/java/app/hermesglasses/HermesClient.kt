package app.hermesglasses

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class MemoryFact(val id: String, val text: String)
data class ModelGroup(val provider: String, val name: String, val models: List<String>)
data class AiModels(val voice: String, val voiceReady: Boolean, val thinking: String, val provider: String?)

class HermesError(message: String, val status: Int = 0) : Exception(message)

/** Where the address and sign-in are kept. */
interface Store {
    operator fun get(name: String): String?
    operator fun set(name: String, value: String?)
}

/** Talks to the user's own Hermes: signs in, opens voice calls and asks questions. */
class HermesClient(private val store: Store, private val log: (String) -> Unit) {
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
    @OptIn(InternalCoroutinesApi::class)
    suspend fun signIn(open: (String) -> Unit) {
        wake()
        val verifier = random(48)
        val state = random(24)
        val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val server = withContext(Dispatchers.IO) { ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")) }
        // Closing the server also stops the wait when the user gives up.
        val stop = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true) { runCatching { server.close() } }
        try {
            val page = "$address/auth/native/authorize".toHttpUrl().newBuilder()
                .addQueryParameter("code_challenge", challenge)
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("redirect_uri", "http://127.0.0.1:${server.localPort}/callback")
                .addQueryParameter("state", state).build()
            open(page.toString())
            withContext(Dispatchers.IO) {
                val code = awaitCode(server, state)
                val body = JSONObject().put("code", code).put("code_verifier", verifier)
                saveTokens(json(send(request("/auth/native/token").post(body.body()).build())))
            }
        } finally {
            stop?.dispose()
            runCatching { server.close() }
        }
        log("Signed in")
    }

    private fun awaitCode(server: ServerSocket, state: String): String {
        val deadline = System.currentTimeMillis() + 5 * 60_000
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw HermesError("Sign-in took too long. Please try again.")
            server.soTimeout = left.toInt()
            val socket = try { server.accept() } catch (e: SocketTimeoutException) { continue } catch (e: IOException) {
                throw if (server.isClosed) CancellationException("Sign-in was cancelled") else HermesError("Sign-in was interrupted. Please try again.")
            }
            val code = socket.use {
                it.soTimeout = 5_000
                val line = runCatching { it.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty()
                val uri = ("http://127.0.0.1" + line.split(" ").getOrElse(1) { "/" }).toHttpUrlOrNull()
                val good = uri?.encodedPath == "/callback" && uri.queryParameter("state") == state
                val found = if (good) uri?.queryParameter("code") else null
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

    /** What Hermes remembers, newest last. */
    suspend fun memories(): List<MemoryFact> {
        val graph = authed("/api/learning/graph", null, "GET")
        val nodes = graph.optJSONArray("nodes") ?: JSONArray()
        val ids = (0 until nodes.length()).map { nodes.getJSONObject(it) }.filter { it.optString("kind") == "memory" }.map { it.getString("id") }
        val cards = graph.optJSONArray("memory") ?: JSONArray()
        return ids.mapIndexedNotNull { i, id ->
            val card = cards.optJSONObject(i) ?: return@mapIndexedNotNull null
            card.optString("body").ifBlank { card.optString("title") }.trim().takeIf { it.isNotEmpty() }?.let { MemoryFact(id, it) }
        }
    }

    suspend fun forgetMemory(id: String) { authed("/api/learning/node", JSONObject().put("id", id), "DELETE") }

    suspend fun correctMemory(id: String, text: String) { authed("/api/learning/node", JSONObject().put("id", id).put("content", text), "PUT") }

    /** Hermes itself decides how to word and file a memory, so this goes through a chat. */
    suspend fun remember(text: String) {
        val chat = openChat()
        try { chat.ask("Save this to your memory about me, using your memory tool: $text", "") } finally { chat.close() }
    }

    /** The accounts this Hermes is signed in to, each with the models it offers. */
    suspend fun choices(): List<ModelGroup> {
        val rows = authed("/api/model/options?explicit_only=true", null, "GET").optJSONArray("providers") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.mapNotNull { row ->
            val list = row.optJSONArray("models") ?: return@mapNotNull null
            val ids = (0 until list.length()).mapNotNull { i -> (list.get(i) as? String) ?: list.optJSONObject(i)?.let { it.optString("id").ifEmpty { it.optString("name") } } }
            ModelGroup(row.optString("slug"), row.optString("name").ifEmpty { row.optString("slug") }, ids.filter { it.isNotEmpty() }).takeIf { it.models.isNotEmpty() }
        }
    }

    suspend fun models(): AiModels {
        val voice = authed("/api/audio/voice-live/status", null, "GET")
        val live = voice.optJSONObject("engines")?.optJSONObject("gpt-live")
        val thinking = runCatching { authed("/api/model/info", null, "GET") }.getOrNull()
        return AiModels(live?.optString("model").orEmpty().ifBlank { "GPT-Live" }, live?.optBoolean("available") == true,
            thinking?.optString("model").orEmpty().substringAfterLast('/').ifBlank { "Not set" }, thinking?.optString("provider").orEmpty().ifBlank { null })
    }

    private suspend fun authed(path: String, body: JSONObject?, method: String = "POST"): JSONObject = withContext(Dispatchers.IO) {
        fun call(token: String) = send(request(path).header("Authorization", "Bearer $token").method(method, body?.body()).build())
        var r = call(accessToken())
        if (r.code == 401) {
            r.close()
            r = call(accessToken(force = true))
        }
        json(r)
    }

    /** Hands the phone's WebRTC offer to Hermes, which opens the GPT-Live call and returns the answer. */
    suspend fun openVoiceCall(sdp: String, briefing: String = ""): JSONObject {
        fun body(history: JSONArray) = JSONObject().put("engine", "gpt-live").put("sdp", sdp).put("history", history)
        if (briefing.isBlank()) return authed(VOICE, body(JSONArray()))
        val note = JSONObject().put("type", "message").put("role", "developer")
            .put("content", JSONArray().put(JSONObject().put("type", "input_text").put("text", briefing)))
        return try {
            authed(VOICE, body(JSONArray().put(note)))
        } catch (e: HermesError) {
            if (e.status !in listOf(400, 422, 502)) throw e
            log("The voice didn't take this app's instructions; starting without them.")
            authed(VOICE, body(JSONArray()))
        }
    }

    suspend fun releaseVoiceCall(id: String) {
        authed("/api/audio/voice-live/release", JSONObject().put("engine", "gpt-live").put("release_id", id))
    }

    /** [model]: "provider|model" for this chat only, or empty for Hermes's own choice. */
    suspend fun openChat(model: String = ""): HermesChat {
        val ticket = authed("/api/auth/ws-ticket", JSONObject()).getString("ticket")
        return HermesChat(http, "$address/api/ws".toHttpUrl().newBuilder().addQueryParameter("ticket", ticket).build().toString()).also { it.start(model) }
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
        throw HermesError(why?.takeIf { w -> w.isNotBlank() } ?: "Hermes answered with error ${it.code}.", it.code)
    }

    private fun isJson(r: Response) = r.header("Content-Type").orEmpty().contains("json")
    private fun JSONObject.body() = toString().toRequestBody("application/json".toMediaType())
    private fun random(n: Int) = base64Url(ByteArray(n).also { SecureRandom().nextBytes(it) })
    private fun base64Url(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    companion object {
        private const val WAKE_MS = 120_000L
        private const val VOICE = "/api/audio/voice-live/session"
        private const val DONE_PAGE = "<!doctype html><meta name=viewport content='width=device-width'><body style='font:18px sans-serif;" +
            "background:#101425;color:#fff;text-align:center;padding-top:20vh'><h2>You're signed in</h2>" +
            "<p><a style='color:#8fb4ff' href='hermesglasses://open'>Back to the app</a></p>"

        /** Only https, so the sign-in and voice never travel unprotected. */
        fun normalise(raw: String): String {
            val host = raw.trim().removePrefix("https://").removePrefix("http://").substringBefore("/").substringBefore("#").trim()
            return when {
                host.isEmpty() -> ""
                // Just the agent's name from the Hermes Cloud address is enough.
                "." !in host -> "https://$host.agents.nousresearch.com"
                else -> "https://$host"
            }
        }
    }
}

/** One Hermes conversation. It can use web search and its own memory: no files, commands or messages. */
class HermesChat(private val http: OkHttpClient, private val url: String) {
    private val ids = AtomicInteger()
    private val replies = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
    private val turns = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val done = ConcurrentHashMap<String, String>() // answers that arrived before their receipt
    private lateinit var socket: WebSocket
    private lateinit var session: String
    @Volatile var closed = false
        private set

    suspend fun start(model: String = "") {
        val ready = CompletableDeferred<Unit>()
        socket = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { ready.complete(Unit) }
            override fun onMessage(webSocket: WebSocket, text: String) { runCatching { receive(JSONObject(text)) } }
            // Hermes hanging up only counts as closed once this side answers, which would otherwise take a failed ping.
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                fail("Hermes closed the connection.")
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = fail("Hermes closed the connection.")
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                ready.completeExceptionally(HermesError("Can't open a Hermes chat: ${response?.code ?: t.message}"))
                fail("The connection to Hermes dropped.")
            }
        })
        withTimeoutOrNull(30_000) { ready.await() } ?: run { close(); throw HermesError("Hermes took too long to open a chat.") }
        // No title: Hermes reopens an old chat with the same title, which would grow longer with every call.
        val made = call("session.create", JSONObject().put("source", "gui").put("request_id", UUID.randomUUID().toString())
            .put("toolsets", JSONArray().put("web").put("memory"))
            .put("client", JSONObject().put("name", "hermes-glasses").put("version", "2.0.0"))
            .apply { if ("|" in model) put("provider", model.substringBefore("|")).put("model", model.substringAfter("|")) })
        session = made.getString("session_id")
    }

    /** Asks Hermes and returns its spoken-style answer. */
    suspend fun ask(text: String, context: String, photo: ByteArray? = null): String {
        if (closed) throw HermesError("The connection to Hermes dropped.")
        val attached = photo?.let {
            val saved = call("image.attach_bytes", JSONObject().put("session_id", session).put("filename", "glasses.jpg")
                .put("content_base64", Base64.getEncoder().encodeToString(it)))
            JSONArray().put(JSONObject().put("path", saved.getString("path")).put("mime", saved.optString("mime", "image/jpeg")))
        }
        val receipt = call("prompt.submit", JSONObject().put("session_id", session).put("text", text)
            .put("submission_id", UUID.randomUUID().toString()).put("voice_turn", true).put("surface", "voice-live")
            .apply { if (context.isNotBlank()) put("voice_context", context.takeLast(6_000))
                if (attached != null) put("attachments", attached) })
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
        val sent = socket.send(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params).toString())
        if (!sent || closed) { // otherwise a dead line would only show after the full wait
            replies.remove(id)
            closed = true
            throw HermesError("The connection to Hermes dropped.")
        }
        val r = try { withTimeoutOrNull(45_000) { reply.await() } } finally { replies.remove(id) }
            ?: throw HermesError("Hermes took too long to answer.")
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
