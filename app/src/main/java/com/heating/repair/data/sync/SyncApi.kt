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
class SyncApi : SyncRemote {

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

    /**
     * 提交绑定申请 / 轮询审批结果（同一个接口）：
     * - 200：已批准，返回 token
     * - 202：等待管理员审批
     * - 4xx：被拒绝 / 需要密钥 / 已有其他申请
     * 旧服务端收到 requestKey 会忽略并直接返回 200，因此新 App 兼容旧服务端。
     */
    override suspend fun bind(
        baseUrl: String,
        operatorName: String,
        deviceId: String,
        deviceName: String,
        requestKey: String,
        resubmit: Boolean
    ): Result<BindOutcome> {
        val payload = json.encodeToString(
            BindRequest.serializer(),
            BindRequest(
                operatorName = operatorName.trim(),
                deviceId = deviceId,
                deviceName = deviceName,
                requestKey = requestKey,
                resubmit = resubmit
            )
        )
        return requestRaw(
            url = "${normalize(baseUrl)}/v1/bind",
            token = null,
            body = payload,
            method = "POST"
        ).mapCatching { raw ->
            when {
                raw.code == 200 || raw.code == 201 ->
                    BindOutcome.Approved(json.decodeFromString(BindResponse.serializer(), raw.body))
                raw.code == 202 -> BindOutcome.Pending
                raw.code in 400..499 -> BindOutcome.Rejected(bindErrorMessage(raw.body, raw.code))
                else -> throw IllegalStateException("HTTP ${raw.code}: " + raw.body.take(200))
            }
        }
    }

    override suspend fun changes(baseUrl: String, token: String, since: Long, limit: Int): Result<ChangesResponse> =
        request(
            url = "${normalize(baseUrl)}/v1/changes?since=$since&limit=$limit",
            token = token,
            body = null,
            method = "GET"
        ).mapCatching { json.decodeFromString(ChangesResponse.serializer(), it) }

    override suspend fun push(baseUrl: String, token: String, request: PushRequest): Result<PushResponse> {
        val payload = json.encodeToString(PushRequest.serializer(), request)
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
    ): Result<String> = requestRaw(url, token, body, method, readTimeoutMs).mapCatching { raw ->
        if (raw.code !in 200..299) {
            throw IllegalStateException("HTTP ${raw.code}: " + raw.body.take(200))
        }
        raw.body
    }

    private data class RawResponse(val code: Int, val body: String)

    private suspend fun requestRaw(
        url: String,
        token: String?,
        body: String?,
        method: String,
        readTimeoutMs: Long = 15_000L
    ): Result<RawResponse> = withContext(Dispatchers.IO) {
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
                RawResponse(response.code, text)
            }
        }
    }

    private fun bindErrorMessage(body: String, code: Int): String =
        runCatching { json.decodeFromString(ErrorResponseDto.serializer(), body).error }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "绑定被拒绝（HTTP $code）"

    private fun normalize(baseUrl: String): String = normalizeSyncUrl(baseUrl)

    /** 长轮询：等服务端有新变更（或超时返回当前 seq），用于准实时同步 */
    override suspend fun waitChange(
        baseUrl: String,
        token: String,
        since: Long,
        timeoutSec: Int
    ): Result<Long> {
        val url = "${normalize(baseUrl)}/v1/wait?since=$since&timeout=$timeoutSec"
        return request(url = url, token = token, body = null, method = "GET", readTimeoutMs = (timeoutSec + 10) * 1000L)
            .mapCatching { json.decodeFromString(WaitResponse.serializer(), it).seq }
    }

    /** 查询服务端上这张工单是否已被删除 */
    override suspend fun ticketState(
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
