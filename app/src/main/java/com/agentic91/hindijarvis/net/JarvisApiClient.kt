package com.agentic91.hindijarvis.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/** Error with a message that can be shown directly to the user. */
class JarvisApiException(message: String, val code: String? = null) : Exception(message)

/** A model the backend has enabled, as returned by GET /api/models. */
data class BackendModel(val id: String, val provider: String)

/**
 * Client for the Hindi Jarvis Cloudflare Worker (see cloud/src/worker.js).
 *
 * Routes used by the app:
 *   GET  /health               no auth; checks the server is up
 *   GET  /api/models           Bearer token; lists enabled models
 *   POST /v1/chat/completions  Bearer token; OpenAI-compatible chat
 *
 * The app never talks to OpenAI or Gemini directly and holds no provider API key.
 */
class JarvisApiClient {

    /** GET /health. Succeeds only if the server answers with ok=true. */
    suspend fun health(baseUrl: String): Result<Unit> = safe {
        val (status, body) = request("GET", baseUrl, "/health", token = "", body = null)
        if (status == 404) throw routeMissing("/health")
        if (status !in 200..299) throw errorFor(status, body)
        val ok = runCatching { JSONObject(body).optBoolean("ok", false) }.getOrDefault(false)
        if (!ok) throw JarvisApiException("सर्वर ने सही स्थिति नहीं दी। (Unexpected health response)")
        Unit
    }

    /** GET /api/models. Needs the access token. */
    suspend fun models(baseUrl: String, token: String): Result<List<BackendModel>> = safe {
        val (status, body) = request("GET", baseUrl, "/api/models", token, body = null)
        if (status == 404) throw routeMissing("/api/models")
        if (status !in 200..299) throw errorFor(status, body)
        val list: JSONArray = try {
            JSONObject(body).getJSONArray("models")
        } catch (e: JSONException) {
            throw JarvisApiException("मॉडल सूची समझ नहीं आई। (Unreadable model list)")
        }
        (0 until list.length()).map { i ->
            val item = list.getJSONObject(i)
            BackendModel(item.getString("id"), item.optString("provider"))
        }
    }

    /** GET /api/models: the voice IDs the server allows for speech (empty when TTS is off). */
    suspend fun voices(baseUrl: String, token: String): Result<List<String>> = safe {
        val (status, body) = request("GET", baseUrl, "/api/models", token, body = null)
        if (status !in 200..299) throw errorFor(status, body)
        val tts = runCatching { JSONObject(body).getJSONObject("tts") }.getOrNull() ?: return@safe emptyList()
        if (!tts.optBoolean("configured", false)) return@safe emptyList()
        val list = tts.optJSONArray("voices") ?: JSONArray()
        (0 until list.length()).map { list.getString(it) }
    }

    /**
     * POST /api/tts: returns the MP3 bytes for [text]. The server holds the Fish Audio key.
     * The app never sends a provider key, only the text and the voice ID.
     */
    suspend fun speech(baseUrl: String, token: String, text: String, voiceId: String): Result<ByteArray> = safe {
        val payload = JSONObject()
            .put("text", text)
            .put("format", "mp3")
            .apply { if (voiceId.isNotBlank()) put("voice_id", voiceId) }
            .toString()
        val (status, bytes) = requestBytes(baseUrl, "/api/tts", token, payload)
        if (status == 404) {
            // The deployed Worker has no /api/tts route. The backend needs the latest deploy.
            throw JarvisApiException(
                "सर्वर पर आवाज़ सेवा अभी अपडेट नहीं है। (Server voice route missing)",
                "tts_route_missing"
            )
        }
        if (status !in 200..299) throw errorFor(status, String(bytes, Charsets.UTF_8))
        if (bytes.isEmpty()) throw JarvisApiException("आवाज़ नहीं मिली। (Empty audio)")
        bytes
    }

    /** history: (role, content) pairs, oldest first. Roles are "user" or "assistant". */
    suspend fun chat(
        backendUrl: String,
        clientToken: String,
        model: String,
        history: List<Pair<String, String>>
    ): Result<String> = safe {
        val messages = JSONArray()
        history.forEach { (role, content) ->
            messages.put(JSONObject().put("role", role).put("content", content))
        }
        val payload = JSONObject()
            .put("model", model)
            .put("temperature", 0.6)
            .put("max_tokens", 400)
            .put("messages", messages)
            .toString()

        val (status, body) = request("POST", backendUrl, "/v1/chat/completions", clientToken, payload)
        if (status !in 200..299) throw errorFor(status, body)

        val content = try {
            JSONObject(body)
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
                .trim()
        } catch (e: JSONException) {
            throw JarvisApiException("सर्वर का जवाब समझ नहीं आया। (Unreadable reply)")
        }
        if (content.isEmpty()) throw JarvisApiException("AI से खाली जवाब मिला। (Empty reply)")
        content
    }

    /** Sends one HTTP request to the backend and returns (status, body). Never sends a token over plain HTTP. */
    private suspend fun request(
        method: String,
        baseUrl: String,
        path: String,
        token: String,
        body: String?
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val url = try {
            URL(baseUrl.trim().trimEnd('/') + path)
        } catch (e: Exception) {
            throw JarvisApiException("बैकएंड URL गलत है। (Invalid backend URL)")
        }
        if (!url.protocol.equals("https", ignoreCase = true)) {
            throw JarvisApiException("केवल HTTPS बैकएंड URL मान्य है। (HTTPS only)")
        }

        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("Accept", "application/json")
            if (token.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $token")
            }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            status to text
        } finally {
            conn.disconnect()
        }
    }

    /** A 404 on a specific path: say which route is missing so the cause is visible. */
    private fun routeMissing(path: String): JarvisApiException = JarvisApiException(
        "सर्वर पर $path रूट नहीं मिला। बैकएंड URL और Worker deploy जाँचें। (Route $path not found)",
        "route_missing"
    )

    /** Like [request] but returns the raw response bytes (used for audio). Same HTTPS-only rule. */
    private suspend fun requestBytes(
        baseUrl: String,
        path: String,
        token: String,
        body: String
    ): Pair<Int, ByteArray> = withContext(Dispatchers.IO) {
        val url = try {
            URL(baseUrl.trim().trimEnd('/') + path)
        } catch (e: Exception) {
            throw JarvisApiException("बैकएंड URL गलत है। (Invalid backend URL)")
        }
        if (!url.protocol.equals("https", ignoreCase = true)) {
            throw JarvisApiException("केवल HTTPS बैकएंड URL मान्य है। (HTTPS only)")
        }
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("Accept", "audio/mpeg, application/json")
            if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            status to bytes
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Maps the Worker's error code (error.code in its JSON body) to a clear message.
     * The raw provider body is never shown: the Worker never sends one.
     */
    private fun errorFor(status: Int, body: String): JarvisApiException {
        val code = runCatching { JSONObject(body).getJSONObject("error").getString("code") }.getOrNull()
        val message = when (code) {
            "unauthorized" -> "एक्सेस टोकन गलत है। Settings में टोकन जाँचें। (Invalid access token)"
            "server_misconfigured" -> "सर्वर पर टोकन सेट नहीं है। (Server token not configured)"
            "model_not_allowed" -> "यह मॉडल सर्वर पर सक्षम नहीं है। दूसरा मॉडल चुनें। (Model not enabled)"
            "provider_not_configured" -> "इस AI मॉडल की key सर्वर पर सेट नहीं है। (Provider key missing on server)"
            "rate_limited", "provider_rate_limited" -> "बहुत अधिक अनुरोध। एक मिनट बाद प्रयास करें। (Rate limited)"
            "upstream_timeout" -> "AI सर्वर का जवाब समय पर नहीं आया। फिर से प्रयास करें। (Timed out)"
            "upstream_unreachable", "provider_error", "empty_reply" ->
                "AI सेवा अभी उपलब्ध नहीं है। बाद में प्रयास करें। (AI provider unavailable)"
            "invalid_messages", "invalid_body", "invalid_json" -> "अनुरोध का फ़ॉर्मेट गलत है। (Bad request)"
            "provider_auth_error" -> "सर्वर पर AI key सही नहीं है। एडमिन से जाँच करवाएँ। (Server AI key rejected)"
            "tts_not_configured" -> "सर्वर पर आवाज़ (TTS) सेट नहीं है। (Voice not configured on server)"
            "voice_not_allowed" -> "यह आवाज़ सर्वर पर सक्षम नहीं है। दूसरी आवाज़ चुनें। (Voice not enabled)"
            "tts_rate_limited" -> "आवाज़ सेवा की सीमा पहुँच गई। बाद में प्रयास करें। (Voice rate limited)"
            "text_too_long", "invalid_text" -> "बोलने के लिए टेक्स्ट गलत है। (Invalid speech text)"
            else -> when (status) {
                401, 403 -> "एक्सेस टोकन गलत है। Settings में टोकन जाँचें। (Invalid access token)"
                404 -> "बैकएंड रूट नहीं मिला। URL जाँचें। (Route not found)"
                429 -> "बहुत अधिक अनुरोध। एक मिनट बाद प्रयास करें। (Rate limited)"
                in 500..599 -> "सर्वर में त्रुटि ($status)। (Server error)"
                else -> "अनुरोध विफल रहा ($status)। (Request failed)"
            }
        }
        return JarvisApiException(message, code ?: "http_$status")
    }

    private suspend fun <T> safe(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: JarvisApiException) {
        Result.failure(e)
    } catch (e: SocketTimeoutException) {
        Result.failure(JarvisApiException("बैकएंड का जवाब समय पर नहीं आया। (Timed out)"))
    } catch (e: IOException) {
        Result.failure(JarvisApiException("नेटवर्क त्रुटि: बैकएंड से कनेक्ट नहीं हो सका। (Network error)"))
    }
}
