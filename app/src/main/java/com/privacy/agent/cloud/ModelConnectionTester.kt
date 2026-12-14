package com.privacy.agent.cloud

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.privacy.agent.model.ModelConfigProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class ModelConnectionTester {
    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun test(profile: ModelConfigProfile): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = CloudAgentAPI.normalizeServerUrl(profile.serverUrl)
            val body = JsonObject().apply {
                addProperty("model", profile.modelName)
                add(
                    "messages",
                    gson.toJsonTree(
                        listOf(
                            mapOf("role" to "system", "content" to "You are a connection tester."),
                            mapOf("role" to "user", "content" to "Reply with OK.")
                        )
                    )
                )
                addProperty("max_tokens", 8)
                addProperty("temperature", 0.0)
                addProperty("stream", false)
            }

            val requestBuilder = Request.Builder()
                .url(endpoint)
                .addHeader("Content-Type", "application/json")
                .post(body.toString().toRequestBody("application/json".toMediaType()))

            if (profile.apiKey.isNotBlank()) {
                requestBuilder.addHeader("Authorization", "Bearer ${profile.apiKey}")
            }

            client.newCall(requestBuilder.build()).execute().use { response ->
                val responseText = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}: ${responseText.take(300)}")
                }
                val modelReply = extractModelReply(responseText)
                "连接成功: ${profile.modelName}" + modelReply.takeIf { it.isNotBlank() }?.let { "，返回: $it" }.orEmpty()
            }
        }
    }

    private fun extractModelReply(body: String): String {
        return runCatching {
            val json = JsonParser.parseString(body).asJsonObject
            val choices = json.getAsJsonArray("choices") ?: return@runCatching ""
            if (choices.size() == 0) return@runCatching ""
            val message = choices[0].asJsonObject.getAsJsonObject("message")
            message?.get("content")?.asString?.trim().orEmpty()
        }.getOrDefault("")
    }
}
