package com.heating.repair.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.heating.repair.data.entity.HistoryEntity
import com.heating.repair.data.entity.TicketEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TicketDao {

    @Query("SELECT * FROM tickets WHERE deletedAt IS NULL ORDER BY updatedAt DESC")
    fun observeActive(): Flow<List<TicketEntity>>

    @Query("SELECT * FROM tickets WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<TicketEntity?>

    @Query("SELECT * FROM tickets WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): TicketEntity?

    @Query("SELECT * FROM tickets WHERE deletedAt IS NULL")
    suspend fun findAllActive(): List<TicketEntity>

    /**
     * 重复工单判定：手机号 + 小区/楼栋/单元/房号 + 故障描述 全同（仅比对未删除工单）。
     * 返回按创建时间倒序，第一条即「最近的那条」。
     */
    @Query(
        """
        SELECT * FROM tickets
        WHERE deletedAt IS NULL
          AND TRIM(phone) = TRIM(:phone)
          AND TRIM(community) = TRIM(:community)
          AND TRIM(building) = TRIM(:building)
          AND TRIM(unit) = TRIM(:unit)
          AND TRIM(room) = TRIM(:room)
          AND TRIM(content) = TRIM(:content)
        ORDER BY createdAt DESC
        """
    )
    suspend fun findDuplicates(
        phone: String,
        community: String,
        building: String,
        unit: String,
        room: String,
        content: String
    ): List<TicketEntity>

    @Query("SELECT * FROM tickets ORDER BY createdAt ASC")
    suspend fun findAll(): List<TicketEntity>

    @Query("SELECT * FROM tickets WHERE deletedAt IS NOT NULL ORDER BY deletedAt DESC")
    fun observeDeleted(): Flow<List<TicketEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(ticket: TicketEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(tickets: List<TicketEntity>)

    @Query("UPDATE tickets SET deletedAt = :timestamp, updatedAt = :timestamp, rev = rev + 1, syncState = 'DIRTY' WHERE id = :id")
    suspend fun softDelete(id: String, timestamp: Long)

    @Query("UPDATE tickets SET deletedAt = NULL, updatedAt = :timestamp, rev = rev + 1, syncState = 'DIRTY' WHERE id = :id")
    suspend fun restore(id: String, timestamp: Long)

    @Query("SELECT COUNT(*) FROM tickets WHERE deletedAt IS NULL")
    fun observeActiveCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM tickets WHERE deletedAt IS NULL AND status = :label")
    fun observeCountByStatus(label: String): Flow<Int>

    @Query("DELETE FROM tickets WHERE id = :id")
    suspend fun deleteById(id: String)

    /** 清理超过保留期的回收站工单，返回删除条数 */
    @Query("DELETE FROM tickets WHERE deletedAt IS NOT NULL AND deletedAt <= :cutoff")
    suspend fun deleteDeletedBefore(cutoff: Long): Int

    @Query("DELETE FROM tickets")
    suspend fun deleteAllHard()
}

@Dao
interface HistoryDao {

    @Query("SELECT * FROM ticket_history WHERE ticketId = :ticketId ORDER BY createdAt DESC")
    fun observeByTicket(ticketId: String): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM ticket_history ORDER BY createdAt ASC")
    suspend fun findAll(): List<HistoryEntity>

    @Insert
    suspend fun insert(history: HistoryEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(items: List<HistoryEntity>)

    @Query("DELETE FROM ticket_history")
    suspend fun deleteAll()

    @Query("SELECT * FROM ticket_history WHERE synced = 0 ORDER BY createdAt ASC")
    suspend fun pendingSync(): List<HistoryEntity>

    @Query("UPDATE ticket_history SET synced = 1 WHERE id IN (:ids)")
    suspend fun markSynced(ids: List<String>)
}
