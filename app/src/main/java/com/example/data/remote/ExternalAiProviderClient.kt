package com.example.data.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class ExternalAiProviderClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()
) {
    suspend fun chatCompletion(
        providerType: String,
        modelId: String,
        endpointUrl: String,
        apiKey: String,
        systemPrompt: String,
        messages: List<Pair<String, String>>
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            require(apiKey.isNotBlank()) { "API key for $providerType is not configured in Connections & Settings." }
            when (providerType) {
                "ANTHROPIC" -> callAnthropic(modelId, endpointUrl, apiKey, systemPrompt, messages)
                else -> callOpenAiCompatible(providerType, modelId, endpointUrl, apiKey, systemPrompt, messages)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun callOpenAiCompatible(
        providerType: String,
        modelId: String,
        endpointUrl: String,
        apiKey: String,
        systemPrompt: String,
        messages: List<Pair<String, String>>
    ): Result<String> {
        val url = when {
            endpointUrl.isNotBlank() -> endpointUrl.trim().trimEnd('/') +
                if (endpointUrl.contains("chat/completions")) "" else "/chat/completions"
            providerType == "OPENAI" -> "https://api.openai.com/v1/chat/completions"
            else -> return Result.failure(IllegalStateException("Endpoint URL required for custom provider."))
        }

        val msgArray = JSONArray().apply {
            if (systemPrompt.isNotBlank()) {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
            }
            messages.forEach { (role, content) ->
                put(JSONObject().put("role", if (role == "USER") "user" else "assistant").put("content", content))
            }
        }

        val payload = JSONObject().apply {
            put("model", modelId.ifBlank { "gpt-4o-mini" })
            put("messages", msgArray)
        }.toString().toRequestBody(JSON_MEDIA)

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .header("Content-Type", "application/json")
            .post(payload)
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                return Result.failure(IllegalStateException("Provider HTTP ${resp.code}: ${raw.take(350)}"))
            }
            val text = JSONObject(raw)
                .optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                .orEmpty()
            return if (text.isNotBlank()) Result.success(text)
            else Result.failure(IllegalStateException("Provider returned empty completion."))
        }
    }

    private fun callAnthropic(
        modelId: String,
        endpointUrl: String,
        apiKey: String,
        systemPrompt: String,
        messages: List<Pair<String, String>>
    ): Result<String> {
        val url = endpointUrl.ifBlank { "https://api.anthropic.com/v1/messages" }
        val msgArray = JSONArray().apply {
            messages.forEach { (role, content) ->
                put(JSONObject().put("role", if (role == "USER") "user" else "assistant").put("content", content))
            }
        }
        val payload = JSONObject().apply {
            put("model", modelId.ifBlank { "claude-3-5-sonnet-latest" })
            put("max_tokens", 2048)
            if (systemPrompt.isNotBlank()) put("system", systemPrompt)
            put("messages", msgArray)
        }.toString().toRequestBody(JSON_MEDIA)

        val req = Request.Builder()
            .url(url)
            .header("x-api-key", apiKey.trim())
            .header("anthropic-version", "2023-06-01")
            .header("Content-Type", "application/json")
            .post(payload)
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                return Result.failure(IllegalStateException("Anthropic HTTP ${resp.code}: ${raw.take(350)}"))
            }
            val contentArr = JSONObject(raw).optJSONArray("content")
            val text = (0 until (contentArr?.length() ?: 0))
                .mapNotNull { contentArr?.optJSONObject(it)?.optString("text") }
                .joinToString("\n")
            return if (text.isNotBlank()) Result.success(text)
            else Result.failure(IllegalStateException("Anthropic returned empty response."))
        }
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
