package com.heating.repair.ui.imports

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.data.settings.SettingsRepository
import com.heating.repair.model.TicketSource
import com.heating.repair.model.TicketStatus
import com.heating.repair.parse.CommunityRegistry
import com.heating.repair.parse.TicketParser
import kotlinx.coroutines.launch

/** 命中的重复工单提示 */
data class DuplicateHit(
    val draftIndex: Int,
    val draftTitle: String,
    val message: String
)

class ImportViewModel(
    private val repository: TicketRepository,
    private val settingsRepository: SettingsRepository,
    private val fromShare: Boolean
) : ViewModel() {

    var inputText by mutableStateOf("")
        private set

    var drafts by mutableStateOf<List<DraftTicket>>(emptyList())
        private set

    var parseWarnings by mutableStateOf<List<String>>(emptyList())
        private set

    var communities by mutableStateOf(CommunityRegistry.DEFAULT_COMMUNITIES)
        private set

    var defaultStatus by mutableStateOf(TicketStatus.UNDONE)
        private set

    var parsing by mutableStateOf(false)
        private set

    var saving by mutableStateOf(false)
        private set

    var message by mutableStateOf<String?>(null)
        private set

    /** 待用户确认的重复工单列表；非空时界面弹窗 */
    var pendingDuplicates by mutableStateOf<List<DuplicateHit>>(emptyList())
        private set

    private var pendingOnDone: (() -> Unit)? = null

    private var existingFingerprints: Set<String> = emptySet()

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { value ->
                communities = value.communities
                defaultStatus = value.defaultStatus
            }
        }
    }

    fun setInput(text: String) {
        inputText = text
    }

    /** 分享进来的文本：首次进入自动填好并解析 */
    fun prefillIfNeeded(text: String) {
        if (text.isBlank()) return
        if (inputText.isNotBlank()) return
        inputText = text
        parse()
    }

    fun parse() {
        val text = inputText
        if (text.isBlank()) {
            message = "先粘贴报修文本"
            return
        }
        parsing = true
        viewModelScope.launch {
            val parser = TicketParser(CommunityRegistry(communities, CommunityRegistry.DEFAULT_ALIASES))
            val report = parser.parse(text)
            existingFingerprints = runCatching { repository.existingFingerprints() }.getOrDefault(emptySet())
            drafts = report.tickets.map { parsed ->
                val draft = DraftTicket.from(parsed)
                draft.copy(duplicate = existingFingerprints.contains(draft.fingerprint()))
            }
            parseWarnings = report.warnings
            parsing = false
            if (drafts.isEmpty()) {
                message = "没解析出工单，可检查文本或手动新建"
            }

            // 陌生小区自动进名单
            val unknown = drafts.mapNotNull { it.community.trim().takeIf(String::isNotBlank) }
                .distinct()
                .filter { it !in communities }
            if (unknown.isNotEmpty()) {
                runCatching { settingsRepository.addCommunities(unknown) }
                communities = (communities + unknown).distinct()
            }
        }
    }

    fun updateDraft(index: Int, transform: (DraftTicket) -> DraftTicket) {
        drafts = drafts.mapIndexed { i, draft -> if (i == index) transform(draft) else draft }
    }

    fun toggleSelected(index: Int) {
        updateDraft(index) { it.copy(selected = !it.selected) }
    }

    fun removeDraft(index: Int) {
        drafts = drafts.filterIndexed { i, _ -> i != index }
    }

    fun save(onDone: () -> Unit) {
        val toSave = drafts.filter { it.selected }
        if (toSave.isEmpty()) {
            message = "没有勾选任何工单"
            return
        }
        saving = true
        viewModelScope.launch {
            val hits = mutableListOf<DuplicateHit>()
            drafts.forEachIndexed { index, draft ->
                if (!draft.selected) return@forEachIndexed
                val existing = runCatching {
                    repository.findDuplicates(draft.toEntity(defaultStatus))
                }.getOrDefault(emptyList())
                if (existing.isNotEmpty()) {
                    hits += DuplicateHit(
                        draftIndex = index,
                        draftTitle = draft.addressText.ifBlank { "（未识别地址）" },
                        message = describeDuplicate(existing)
                    )
                }
            }

            if (hits.isNotEmpty()) {
                saving = false
                pendingOnDone = onDone
                pendingDuplicates = hits
                return@launch
            }
            performSave(onDone)
        }
    }

    /** 用户选择「继续创建」 */
    fun confirmContinueSave() {
        val onDone = pendingOnDone
        pendingDuplicates = emptyList()
        pendingOnDone = null
        saving = true
        viewModelScope.launch { performSave(onDone ?: {}) }
    }

    /** 用户取消 */
    fun dismissDuplicates() {
        pendingDuplicates = emptyList()
        pendingOnDone = null
    }

    private suspend fun performSave(onDone: () -> Unit) {
        val toSave = drafts.filter { it.selected }
        if (toSave.isEmpty()) {
            saving = false
            message = "没有勾选任何工单"
            return
        }
        val entities = toSave.map { it.toEntity(defaultStatus) }
        val source = if (fromShare) TicketSource.SHARE else TicketSource.PASTE
        val count = repository.createTickets(entities, source)
        saving = false
        message = "已保存 $count 条工单"
        onDone()
    }

    /** 构造弹窗文案：未完成提示创建时间，已完成提示完成时间 */
    private fun describeDuplicate(matches: List<TicketEntity>): String {
        val latest = matches.first()
        val base = if (latest.status.isDone) {
            val time = latest.completedAt ?: latest.updatedAt
            "该工单在 ${fullTime(time)} 已完成，是否重复创建？"
        } else {
            "该工单已在 ${clockTime(latest.createdAt)} 创建，是否继续创建？"
        }
        val extra = matches.size - 1
        return if (extra > 0) base + "（另还有 $extra 条相同记录）" else base
    }

    private fun clockTime(timestamp: Long): String =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
            .format(java.util.Date(timestamp))

    private fun fullTime(timestamp: Long): String =
        java.text.SimpleDateFormat("MM月dd日 HH时mm分", java.util.Locale.CHINA)
            .format(java.util.Date(timestamp))

    fun consumeMessage() {
        message = null
    }
}
