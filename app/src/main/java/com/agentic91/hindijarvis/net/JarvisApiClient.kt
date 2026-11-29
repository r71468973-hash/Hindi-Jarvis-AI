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
class JarvisApiException(message: String) : Exception(message)

/**
 * Client for YOUR backend (see BACKEND_SETUP.md). It speaks the OpenAI-compatible
 * chat format: POST {base}/v1/chat/completions.
 *
 * The app never talks to an AI provider directly and holds no provider API key.
 */
class JarvisApiClient {

    /** history: list of (role, content) pairs, oldest first. Roles are "user" or "assistant". */
    suspend fun chat(
        backendUrl: String,
        clientToken: String,
        model: String,
        history: List<Pair<String, String>>
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            Result.success(callChat(backendUrl, clientToken, model, history))
        } catch (e: JarvisApiException) {
            Result.failure(e)
        } catch (e: SocketTimeoutException) {
            Result.failure(JarvisApiException("AI सर्वर का जवाब समय पर नहीं आया। फिर से प्रयास करें।"))
        } catch (e: IOException) {
            Result.failure(JarvisApiException("नेटवर्क त्रुटि: बैकएंड से कनेक्ट नहीं हो सका। इंटरनेट और URL जाँचें।"))
        }
    }

    private fun callChat(
        backendUrl: String,
        clientToken: String,
        model: String,
        history: List<Pair<String, String>>
    ): String {
        val url = try {
            URL(backendUrl.trimEnd('/') + "/v1/chat/completions")
        } catch (e: Exception) {
            throw JarvisApiException("बैकएंड URL गलत है।")
        }
        if (!url.protocol.equals("https", ignoreCase = true)) {
            throw JarvisApiException("केवल HTTPS बैकएंड URL मान्य है।")
        }

        val messages = JSONArray()
        history.forEach { (role, content) ->
            messages.put(JSONObject().put("role", role).put("content", content))
        }
        val body = JSONObject()
            .put("model", model)
            .put("temperature", 0.6)
            .put("max_tokens", 400)
            .put("messages", messages)
            .toString()

        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            if (clientToken.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $clientToken")
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            when {
                code in 200..299 -> Unit
                code == 401 || code == 403 ->
                    throw JarvisApiException("बैकएंड ऑथेंटिकेशन विफल। Settings में टोकन जाँचें।")
                code == 429 ->
                    throw JarvisApiException("बहुत अधिक अनुरोध। थोड़ी देर बाद प्रयास करें।")
                code >= 500 ->
                    throw JarvisApiException("बैकएंड में त्रुटि ($code)। बैकएंड लॉग देखें।")
                else ->
                    throw JarvisApiException("अनुरोध विफल रहा ($code)।")
            }

            return try {
                val content = JSONObject(responseText)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                    .trim()
                if (content.isEmpty()) throw JarvisApiException("AI से खाली जवाब मिला।")
                content
            } catch (e: JSONException) {
                throw JarvisApiException("सर्वर का जवाब समझ नहीं आया।")
            }
        } finally {
            conn.disconnect()
        }
    }
}
