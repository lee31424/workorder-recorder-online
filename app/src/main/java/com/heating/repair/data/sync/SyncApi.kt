package com.heating.repair.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** 与服务端通信（OkHttp + kotlinx.serialization） */
class SyncApi {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun health(baseUrl: String): Result<HealthResponse> = request(
        url = "${normalize(baseUrl)}/v1/health",
        token = null,
        body = null,
        method = "GET"
    ).mapCatching { json.decodeFromString(HealthResponse.serializer(), it) }

    suspend fun pair(baseUrl: String, code: String, deviceId: String, deviceName: String): Result<PairResponse> {
        val payload = json.encodeToString(
            PairRequest.serializer(),
            PairRequest(code = code.trim(), deviceId = deviceId, deviceName = deviceName)
        )
        return request(
            url = "${normalize(baseUrl)}/v1/pair",
            token = null,
            body = payload,
            method = "POST"
        ).mapCatching { json.decodeFromString(PairResponse.serializer(), it) }
    }

    suspend fun changes(baseUrl: String, token: String, since: Long, limit: Int = 500): Result<ChangesResponse> =
        request(
            url = "${normalize(baseUrl)}/v1/changes?since=$since&limit=$limit",
            token = token,
            body = null,
            method = "GET"
        ).mapCatching { json.decodeFromString(ChangesResponse.serializer(), it) }

    suspend fun push(baseUrl: String, token: String, request0: PushRequest): Result<PushResponse> {
        val payload = json.encodeToString(PushRequest.serializer(), request0)
        return request(
            url = "${normalize(baseUrl)}/v1/push",
            token = token,
            body = payload,
            method = "POST"
        ).mapCatching { json.decodeFromString(PushResponse.serializer(), it) }
    }

    private suspend fun request(
        url: String,
        token: String?,
        body: String?,
        method: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val builder = Request.Builder().url(url)
            if (!token.isNullOrBlank()) builder.header("Authorization", "Bearer $token")
            when (method) {
                "GET" -> builder.get()
                "POST" -> builder.post((body ?: "{}").toRequestBody(jsonMedia))
            }
            client.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException(
                        "HTTP ${response.code}: " + text.take(200)
                    )
                }
                text
            }
        }
    }

    private fun normalize(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed
        else "http://$trimmed"
    }
}
