package com.heating.repair.data.db

import androidx.room.TypeConverter
import com.heating.repair.model.TicketStatus
import com.heating.repair.model.VisitResult

class Converters {
    @TypeConverter
    fun statusToLabel(status: TicketStatus): String = status.label

    @TypeConverter
    fun labelToStatus(label: String?): TicketStatus = TicketStatus.fromLabel(label)

    @TypeConverter
    fun resultToName(result: VisitResult?): String? = result?.name

    @TypeConverter
    fun nameToResult(name: String?): VisitResult? = VisitResult.fromName(name)
}
