package com.heating.server

import kotlinx.serialization.Serializable

// ---------------- 同步实体 ----------------

@Serializable
data class TicketDto(
    val id: String,
    val community: String = "",
    val building: String = "",
    val unit: String = "",
    val room: String = "",
    val owner: String = "",
    val phone: String = "",
    val phone2: String = "",
    val content: String = "",
    val status: String = "未完成",
    val contactNote: String = "",
    val assignee: String = "",
    val source: String = "PASTE",
    val rawText: String = "",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val completedAt: Long? = null,
    /** 上门时间（绝对时间戳） */
    val visitAt: Long? = null,
    /** 处理结果枚举名；null = 未选择 */
    val resultType: String? = null,
    /** 自定义处理结果 / 结果补充说明 */
    val resultNote: String = "",
    val deletedAt: Long? = null,
    val rev: Int = 1,
    val deviceId: String = "",
    val syncState: String = "SYNCED"
)

@Serializable
data class HistoryDto(
    val id: String,
    val ticketId: String,
    val operator: String = "",
    val action: String = "EDIT",
    val detail: String = "",
    val fieldName: String? = null,
    val before: String? = null,
    val after: String? = null,
    val deviceId: String = "",
    val createdAt: Long = 0
)

@Serializable
data class CommunityDto(
    val name: String,
    val deletedAt: Long? = null,
    val rev: Int = 1
)

// ---------------- 接口请求/响应 ----------------

@Serializable
data class HealthResponse(
    val status: String = "ok",
    val serverId: String,
    val version: String,
    val seq: Long
)

@Serializable
data class PairRequest(
    val code: String,
    val deviceId: String,
    val deviceName: String = ""
)

@Serializable
data class PairResponse(
    val token: String,
    val accountId: String,
    val accountName: String,
    val serverId: String
)

@Serializable
data class ChangesResponse(
    val serverId: String,
    val nextSeq: Long,
    val hasMore: Boolean = false,
    val tickets: List<TicketDto> = emptyList(),
    val history: List<HistoryDto> = emptyList(),
    val communities: List<CommunityDto> = emptyList()
)

@Serializable
data class PushOp(
    val opId: String,
    val entity: String,
    val id: String,
    val baseRev: Int = 0,
    val entityData: TicketDto? = null,
    val history: List<HistoryDto> = emptyList(),
    val community: CommunityDto? = null
)

@Serializable
data class PushRequest(
    val deviceId: String,
    val ops: List<PushOp> = emptyList()
)

@Serializable
data class PushResult(
    val opId: String,
    val status: String,             // applied | duplicate | conflict | error
    val newRev: Int? = null,
    val serverSeq: Long? = null,
    val server: TicketDto? = null,
    val fieldConflicts: List<String> = emptyList(),
    val message: String? = null
)

@Serializable
data class PushResponse(
    val results: List<PushResult>,
    val nextSeq: Long
)

@Serializable
data class CreateAccountRequest(val name: String)

@Serializable
data class AccountResponse(val id: String, val name: String, val createdAt: Long)

@Serializable
data class PairCodeResponse(val code: String, val accountId: String, val expiresAt: Long)

@Serializable
data class ErrorResponse(val error: String)

/** 每日备份导出文件 */
@Serializable
data class ExportDocument(
    val exportedAt: Long,
    val serverId: String,
    val tickets: List<TicketDto>,
    val history: List<HistoryDto>,
    val communities: List<CommunityDto>
)

// ---------------- 操作人绑定（取代配对码） ----------------

@Serializable
data class BindRequest(
    val operatorName: String,
    val deviceId: String,
    val deviceName: String = "",
    /** 新版 App 的申请密钥（旧版 App / 旧服务端忽略该字段） */
    val requestKey: String = "",
    /** 被拒绝后由用户主动重新申请时置 true；轮询时不置 */
    val resubmit: Boolean = false
)

/** 等待管理员审批（HTTP 202） */
@Serializable
data class BindPendingResponse(
    val status: String = "pending"
)

/** 后台「待审批绑定申请」一行 */
data class PendingBindRow(
    val deviceId: String,
    val operatorName: String,
    val deviceName: String,
    val createdAt: Long
)

// ---------------- App 更新中心 ----------------

/** 后台/数据库里的一个发布记录 */
data class AppReleaseRow(
    val versionCode: Int,
    val versionName: String,
    val notes: String,
    val fileName: String,
    val sha256: String,
    val size: Long,
    val mandatory: Boolean,
    val status: String,          // draft / published / withdrawn
    val uploadedAt: Long,
    val publishedAt: Long?,
    val withdrawnAt: Long?
)

/** 公开的「最新已发布版本」信息（不含文件路径） */
@Serializable
data class AppLatestResponse(
    val versionCode: Int,
    val versionName: String,
    val notes: String,
    val mandatory: Boolean,
    val size: Long,
    val sha256: String,
    val publishedAt: Long,
    val downloadPath: String
)

/** /v1/bind 的内部结果（不直接序列化） */
sealed interface BindOutcome {
    data class Approved(val response: BindResponse) : BindOutcome
    data object Pending : BindOutcome
    data object Rejected : BindOutcome
    data object Conflict : BindOutcome
    data object NeedsKey : BindOutcome
}

@Serializable
data class BindResponse(
    val token: String,
    val operatorId: String,
    val operatorName: String,
    val serverId: String
)

@Serializable
data class DeviceDto(
    val deviceId: String,
    val deviceName: String,
    val operatorName: String,
    val boundAt: Long,
    val lastSeen: Long
)

@Serializable
data class OperatorDto(
    val id: String,
    val name: String,
    val createdAt: Long,
    val devices: List<DeviceDto> = emptyList(),
    val historicDevices: List<DeviceDto> = emptyList()
)

@Serializable
data class WaitResponse(
    val seq: Long
)

@Serializable
data class TicketStateResponse(
    val id: String,
    val exists: Boolean,
    val deleted: Boolean
)
