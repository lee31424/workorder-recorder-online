package com.heating.repair.data.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/** 操作历史：字段级留痕，同步后可回放 */
@Entity(
    tableName = "ticket_history",
    indices = [Index("ticketId"), Index("createdAt")]
)
data class HistoryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val ticketId: String,
    val operator: String = ",",
    val synced: Boolean = false,
    val action: String = "EDIT",
    val detail: String = "",
    val fieldName: String? = null,
    val before: String? = null,
    val after: String? = null,
    val deviceId: String = "",
    val createdAt: Long = System.currentTimeMillis()
)
