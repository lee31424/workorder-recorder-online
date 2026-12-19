package com.heating.repair.ui.detail

import androidx.compose.runtime.saveable.Saver
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.model.TicketStatus
import com.heating.repair.model.VisitResult

/**
 * 详情页「编辑中草稿」的保存器：旋转屏幕 / 进程被系统回收后仍能恢复用户填写的内容。
 * 仅序列化 TicketEntity 的字段；不涉及数据库结构。
 */
internal val TicketEditSaver: Saver<TicketEntity?, Any> = Saver(
    save = { t ->
        if (t == null) null else listOf(
            t.id, t.community, t.building, t.unit, t.room, t.owner, t.phone, t.phone2,
            t.content, t.status.name, t.contactNote, t.assignee, t.source, t.rawText,
            t.createdAt.toString(), t.updatedAt.toString(), t.completedAt?.toString() ?: "",
            t.visitAt?.toString() ?: "", t.resultType?.name ?: "", t.resultNote,
            t.deletedAt?.toString() ?: "", t.rev.toString(), t.deviceId, t.syncState,
            t.syncedSnapshot
        )
    },
    restore = { raw ->
        val v: List<String> = (raw as? List<*>)?.map { it.toString() } ?: return@Saver null
        if (v.size < 25) return@Saver null
        TicketEntity(
            id = v[0], community = v[1], building = v[2], unit = v[3], room = v[4],
            owner = v[5], phone = v[6], phone2 = v[7], content = v[8],
            status = TicketStatus.fromLabel(v[9]), contactNote = v[10], assignee = v[11],
            source = v[12], rawText = v[13], createdAt = v[14].toLongOrNull() ?: 0L,
            updatedAt = v[15].toLongOrNull() ?: 0L, completedAt = v[16].toLongOrNull(),
            visitAt = v[17].toLongOrNull(), resultType = VisitResult.fromName(v[18]),
            resultNote = v[19], deletedAt = v[20].toLongOrNull(), rev = v[21].toIntOrNull() ?: 1,
            deviceId = v[22], syncState = v[23], syncedSnapshot = v[24]
        )
    }
)
