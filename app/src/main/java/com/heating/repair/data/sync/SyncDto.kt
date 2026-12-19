package com.heating.repair.data.sync

import kotlinx.serialization.Serializable

/** 与服务端 DTO 一一对应（字段名必须一致） */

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

@Serializable
data class BindRequest(
    val operatorName: String,
    val deviceId: String,
    val deviceName: String = "",
    /** 本次安装生成的随机申请密钥（旧服务端忽略该字段） */
    val requestKey: String = "",
    /** 被拒绝后由用户主动重新申请时置 true；等待审批轮询时为 false */
    val resubmit: Boolean = false
)

@Serializable
data class BindPendingResponse(
    val status: String = "pending"
)

@Serializable
data class ErrorResponseDto(
    val error: String = ""
)

/** /v1/bind 的客户端结果 */
sealed interface BindOutcome {
    data class Approved(val response: BindResponse) : BindOutcome
    data object Pending : BindOutcome
    data class Rejected(val message: String) : BindOutcome
}

@Serializable
data class BindResponse(
    val token: String,
    val operatorId: String,
    val operatorName: String,
    val serverId: String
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
    val serverId: String = "",
    val nextSeq: Long = 0,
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
    val history: List<HistoryDto> = emptyList()
)

@Serializable
data class PushRequest(
    val deviceId: String,
    val ops: List<PushOp> = emptyList()
)

@Serializable
data class PushResult(
    val opId: String,
    val status: String,
    val newRev: Int? = null,
    val serverSeq: Long? = null,
    val server: TicketDto? = null,
    val fieldConflicts: List<String> = emptyList(),
    val message: String? = null
)

@Serializable
data class PushResponse(
    val results: List<PushResult> = emptyList(),
    val nextSeq: Long = 0
)

@Serializable
data class HealthResponse(
    val status: String = "",
    val serverId: String = "",
    val version: String = "",
    val seq: Long = 0
)

@Serializable
data class WaitResponse(val seq: Long)

@Serializable
data class TicketStateDto(
    val id: String = "",
    val exists: Boolean = false,
    val deleted: Boolean = false
)
