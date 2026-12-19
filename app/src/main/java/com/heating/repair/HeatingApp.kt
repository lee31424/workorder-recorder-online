package com.heating.repair

import android.app.Application
import android.content.Context
import androidx.room.withTransaction
import com.heating.repair.data.DeviceIdentity
import com.heating.repair.data.db.AppDatabase
import com.heating.repair.data.repo.TransactionRunner
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.data.settings.SettingsRepository
import com.heating.repair.data.settings.ThemeController
import com.heating.repair.data.sync.SyncApi
import com.heating.repair.data.sync.SyncEngine
import com.heating.repair.data.sync.SyncPrefs
import com.heating.repair.data.update.UpdateApi
import com.heating.repair.data.update.UpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 手写依赖容器：应用规模不大，不引 Hilt */
class AppGraph(context: Context) {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: AppDatabase = AppDatabase.get(context)
    val deviceId: String = DeviceIdentity.getOrCreate(context)
    val syncPrefs: SyncPrefs = SyncPrefs(context)
    private val roomTransactions = object : TransactionRunner {
        override suspend fun <T> run(block: suspend () -> T): T =
            database.withTransaction { block() }
    }
    val repository: TicketRepository = TicketRepository(
        ticketDao = database.ticketDao(),
        historyDao = database.historyDao(),
        deviceId = deviceId,
        operatorProvider = { syncPrefs.state.value.operatorName },
        transactionRunner = roomTransactions
    )
    val settings: SettingsRepository = SettingsRepository(context)
    val theme: ThemeController = ThemeController(context)
    val syncApi: SyncApi = SyncApi()
    val syncEngine: SyncEngine = SyncEngine(
        repository = repository,
        prefs = syncPrefs,
        api = syncApi,
        deviceId = deviceId,
        deviceName = android.os.Build.MODEL ?: "Android",
        scope = applicationScope
    )
    val updateManager: UpdateManager = UpdateManager(
        context = context.applicationContext,
        prefs = syncPrefs,
        api = UpdateApi(),
        scope = applicationScope
    )

    init {
        // 本地一改就立刻推一次，其他设备通过长轮询马上看到
        applicationScope.launch {
            repository.mutations.collect {
                kotlinx.coroutines.delay(300)
                syncInBackground()
            }
        }
        // 启动时清理回收站里超过保留期的工单
        applicationScope.launch {
            runCatching { repository.purgeExpiredTrash() }
        }
        // 注册 15 分钟周期同步（WorkManager）
        runCatching { com.heating.repair.data.sync.SyncWorker.schedule(context) }

        // 启动时如果已配对就后台同步一次
        applicationScope.launch {
            runCatching {
                if (syncPrefs.state.value.enabled && syncPrefs.state.value.paired) {
                    syncEngine.syncNow()
                }
            }
        }
        // 启动时自动检查 App 更新（最多 6 小时一次，失败不影响使用）
        applicationScope.launch {
            runCatching { updateManager.autoCheck() }
        }
    }

    /** 回前台时触发一次同步（不阻塞 UI） */
    fun syncInBackground() {
        if (!syncPrefs.state.value.enabled || !syncPrefs.state.value.paired) return
        applicationScope.launch { runCatching { syncEngine.syncNow() } }
    }
}

class HeatingApp : Application() {

    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}
