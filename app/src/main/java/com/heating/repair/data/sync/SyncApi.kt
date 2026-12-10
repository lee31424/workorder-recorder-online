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

    /** 绑定操作人（取代配对码）：只上报操作人姓名 + 机器码 */
    suspend fun bind(
        baseUrl: String,
        operatorName: String,
        deviceId: String,
        deviceName: String
    ): Result<BindResponse> {
        val payload = json.encodeToString(
            BindRequest.serializer(),
            BindRequest(operatorName = operatorName.trim(), deviceId = deviceId, deviceName = deviceName)
        )
        return request(
            url = "${normalize(baseUrl)}/v1/bind",
            token = null,
            body = payload,
            method = "POST"
        ).mapCatching { json.decodeFromString(BindResponse.serializer(), it) }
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
        method: String,
        readTimeoutMs: Long = 15_000L
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val requestClient = client.newBuilder()
                .readTimeout(readTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                .build()
            val builder = Request.Builder().url(url)
            if (!token.isNullOrBlank()) builder.header("Authorization", "Bearer $token")
            when (method) {
                "GET" -> builder.get()
                "POST" -> builder.post((body ?: "{}").toRequestBody(jsonMedia))
            }
            requestClient.newCall(builder.build()).execute().use { response ->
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

    private fun normalize(baseUrl: String): String = normalizeSyncUrl(baseUrl)

    /** 长轮询：等服务端有新变更（或超时返回当前 seq），用于准实时同步 */
    suspend fun waitChange(
        baseUrl: String,
        token: String,
        since: Long,
        timeoutSec: Int = 25
    ): Result<Long> {
        val url = "${normalize(baseUrl)}/v1/wait?since=$since&timeout=$timeoutSec"
        return request(url = url, token = token, body = null, method = "GET", readTimeoutMs = (timeoutSec + 10) * 1000L)
            .mapCatching { json.decodeFromString(WaitResponse.serializer(), it).seq }
    }

    /** 查询服务端上这张工单是否已被删除 */
    suspend fun ticketState(
        baseUrl: String,
        token: String,
        id: String
    ): Result<TicketStateDto> {
        return request(
            url = "${normalize(baseUrl)}/v1/ticket/$id",
            token = token,
            body = null,
            method = "GET"
        ).mapCatching { json.decodeFromString(TicketStateDto.serializer(), it) }
    }
}
