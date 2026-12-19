# 第二阶段：同步正确性修复（代码与测试，未部署）

> App 源码版本：1.6.1 / versionCode 20（未构建分发包、未部署 NAS、未要求用户升级）。
> 服务端不改（仍为已部署 1.5.0）。Room schema 不变；API 协议不变。

## 0. 开工前确认

1. **NAS 实际环境与代码默认值**
   - `docker inspect heating-sync`：`BIND_APPROVAL=true`、`ADMIN_COOKIE_SECURE=true`；NAS `.env` 同上。
   - 代码 `Main.kt`：`bindApprovalEnabled = !env("BIND_APPROVAL").trim().equals("false", ignoreCase = true)` → 默认 true。
   - 本机用不设 `BIND_APPROVAL` 的新 jar 实测：启动日志「设备绑定审批: 开启」，带 key 的 `/v1/bind` 返回 **202**。
2. **5 分钟绑定轮询超时后的申请密钥/申请状态**
   - 申请密钥存 `sync_prefs` 的 `bind_request_key`，`bindRequestKey()` 在存在时直接返回；超时路径不清除它。
   - 服务端 `bind_requests` 没有过期清理；模拟器 debug 包现存密钥的 SHA-256 与 NAS `bind_requests.key_hash` 一致（`59fa2494…`），证明密钥跨成功绑定一直复用。
   - 原实现超时文案为「等待审批超时，可重新提交申请或联系管理员」，易被理解为要重新申请。本次改为：
     - 新增 `bindTimedOut` 状态；超时提示「等待审批超时：申请仍保留，点「继续查询审批」可继续查询原申请」；
     - 按钮显示「继续查询审批」，再次提交使用**同一个申请密钥**、不置 `resubmit`；服务端幂等返回同一个 pending 申请；
     - 只有管理员拒绝（403）后才置 `needsResubmit=true`，由用户主动「重新申请」。

## 1. 修改内容

### 1) 远端删除处理 / 墓碑优先 / 冲突提示
- 新增 `SyncMerge`（纯函数）：`deletedAt` 不再套用普通字段规则，改为墓碑优先：
  - 服务端新增删除（base 未删、服务端已删）→ 用服务端删除时间，优先于本地字段编辑；
  - 仅本地删除 → 保留本地删除时间；
  - base 已删、服务端未改、本地恢复 → 允许恢复；服务端已恢复 → 以服务端为准；
  - 双方都新删 → 用服务端原始删除时间（不用本地再次删除的时间覆盖）。
  - 其它字段仍按原规则（我未改→服务端；服务端未改→我的；都改→本地优先）。
- `SyncEngine` 的 push 冲突重试、pull 合并都改用 `SyncMerge`。
- **`TicketDetailViewModel.verifyOnServer()` 不再调用 `repository.softDelete(ticketId)`**：不再把远端删除写成本地操作人的删除历史/当前时间；改为设置提示并触发 `syncNow()`，由 pull 应用服务端墓碑（原始 `deletedAt`）与服务端删除历史。对话框文案改为「本机将同步移入最近删除（删除时间与操作人以服务端记录为准）」。
- 本地用户主动删除（`TicketRepository.softDelete`）不变，仍写本地删除历史并传播。
- 冲突提示：`SyncPrefs` 新增 `conflictCount / conflictIds / conflictAt`（存 prefs，不改 DB）；`SyncEngine` 在 push 冲突与 pull 合并时收集冲突工单 id，成功后 `prefs.recordConflicts(ids)`；列表页顶部显示可关闭的提示条「同步冲突：N 条工单已自动合并（删除优先），请核对」，可「查看」首条或「知道了」清除；`SyncScreen` 手动同步消息仍显示冲突数。

### 2) 单条推送失败隔离
- `pushPending` 按工单逐条 try：HTTP/响应类异常只计 `failed++` 并跳过该条，继续后续工单；失败工单保持 DIRTY，下一轮重试；**网络异常（IOException）仍中止整轮**（避免离线时对每张工单反复超时）；`CancellationException` 不吞。
- 重试推送（冲突合并后的第二次 push）同样隔离。
- `SyncReport` 新增 `failed`、`conflictIds`；消息增加「失败 N 条（下次重试）」。

### 3) baseRev 与连续本地修改
- `syncedSnapshot` JSON 增加 `"_baseRev"`（= 该快照对应的服务端 rev），不改 DB 列/服务端接口。
- 推送 `baseRev` 取值：
  - 新快照：`_baseRev`；本地 rev 连续增加时 baseRev 保持不变（不再用 `rev-1` 造成必然冲突）；
  - 旧快照（无 `_baseRev`）：回退旧逻辑 `rev-1`；空快照 → 0（兼容旧数据，冲突仍可合并）；
  - 成功后 `markSynced` 写 `_baseRev=新 rev`；pull 覆盖/合并后快照 `_baseRev=dto.rev`；冲突重试前把合并后的本地票据快照基线更新为服务端 `snapshotJson(server)`。
- 下一轮推送成功后再更新快照，连续修改不会误用旧 rev。

### 4) duplicate 分支
- 结果为 `duplicate`：不再只标历史；工单也 `markSynced`（rev 取 `result.newRev ?: ticket.rev`，快照写 `_baseRev`），随行历史 `markHistorySynced`；随后 pull 若发现服务端更新会覆盖校准。

### 5) 历史记录同步 / 6) 拨号历史同步 / 7) 冲突重试后的历史
- `pushPending` 的待推送集合 = 未同步工单 ∪ 「仍有未同步历史的（已同步）工单」；后者用当前票据 + 快照 `_baseRev` 作为基线补推，成功后正常 `markSynced` 并标历史已同步。`TicketRepository.logCall` 无需改变（历史 pending 即会被纳入）。
- 冲突首次返回 → 合并 → 重试成功/duplicate 时 `markHistorySynced(historyIds)`；失败/再次冲突则保持 pending，下轮继续。
- 远端历史仍随 `/v1/changes` 拉取并标 synced；已存在历史按 id 去重。

### 8) 可测试性（小范围，不迁移架构）
- 新增 `SyncRemote / SyncStateStore / SyncStore` 三个窄接口；`SyncApi / SyncPrefs / TicketRepository` 实现之；`SyncEngine` 构造参数改为接口类型。生产装配不变（`HeatingApp` 仍传原对象）。
- `SyncApi` 的 `bind/changes/push/waitChange/ticketState` 改为 override（实现体不变）。

## 2. 测试

新增测试（先写测试再实现）：
- `SyncMergeTest`（6 条）：墓碑优先各分支 + 普通字段规则。
- `SyncEnginePhase2Test`（12 条，内存 Fake store/remote/prefs）：
  1. pull 远端删除优先于本地编辑、保留服务端删除时间、不写本地删除历史、记录冲突提示；
  2. pull 已同步工单应用远端墓碑并写 `_baseRev`；
  3. 单条推送失败不阻塞其余工单、下轮重试失败项；
  4. 网络异常中止整轮、待同步保留；
  5. baseRev 来自 `_baseRev`，连续本地修改用同一基线；
  6. 旧快照回退 `rev-1`、首推 0；
  7. pull 合并后以服务端 rev 为新 baseRev；
  8. duplicate 分支同步工单 + 历史；
  9. 已同步工单的拨号历史补推并标记；
  10. 冲突重试成功后同步历史并记录冲突提示；
  11. 冲突重试中服务端墓碑优先；
  12. 无待推送数据不发推送。
- 测试支持文件 `SyncTestSupport.kt`（Fake）。

### 结果

- 全量 App 单元测试：**89 / 89 通过**（原 71 条 + `SyncMergeTest` 6 + `SyncEnginePhase2Test` 12）。
- `assembleDebug` / `assembleRelease`：通过（仅验证编译；本阶段不交付 APK）。
- `lintDebug`：仍为既有 2 errors（SettingsScreen 的 StateFlow.value，UI 批次处理）/ 11 warnings；本次无新增 error。
- 服务端：本阶段未修改、未重新部署。

## 3. 遗留问题 / 边界

1. **历史数据**：1.6.0 及以前的旧版本曾把远端删除写成本地操作人的删除；已被旧代码改写过的 `deletedAt`/本地删除历史无法自动还原原始值（本次只防止今后再发生）。是否需要根据服务端历史修复旧数据，建议单独评估，不在本阶段擅自处理。
2. **永久删除只在本机**（既定 Q3）：`hardDelete` 不传播；其产生的历史没有对应服务端工单可附着，仍是本地 pending 历史、不会上传；没有数据丢失，也不影响同步。
3. **冲突提示是最近一次同步的集合**：新的冲突会覆盖未确认的旧集合；点「查看/知道了」清除。状态存在 SharedPreferences，不是 DB 结构。
4. **duplicate 无 newRev** 时用当前本地 rev 标记；若服务端版本更高，后续 pull 或下一次 baseRev 冲突合并会校准（服务端正常 duplicate 极罕见）。
5. 非删除字段的「双方都改 → 本地优先」保持原规则不变；仅删除走墓碑优先。
6. `verifyOnServer` 的 ViewModel 路径没有单独单测（依赖 Android ViewModel），由 SyncEngine 墓碑/合并测试 + 代码审查覆盖；未部署前未做模拟器端验证。
7. 合并后的本地票据保持 DIRTY，下一轮同步才推回服务端（本设计；本轮不会二次推送）。
8. 旧 `SyncApi` 直接类型调用方已随接口调整（Engine/HeatingApp 不变）；无外部协议变化。

## 4. 部署建议（待审查后）

- 本阶段**无服务端改动**：NAS 不需要重新部署/迁移（继续 1.5.0）。
- 待第三阶段测试完成并审查后，再进入代码交付：构建 1.6.1 / 20 APK，沿用现有签名安装升级；安装前备份 NAS 数据（虽无 schema 变更，仍按惯例）。
- 升级后首轮同步会把历史旧快照补上 `_baseRev`（成功推送/拉取后）；不会批量改写历史工单内容。
- 建议升级后抽查：断网建单→恢复补传；两台设备同时改同一工单（看冲突提示条）；另一台设备删除→本机出现服务端墓碑且操作历史显示远端操作人；拨号后看历史是否出现在另一台设备。
- 回滚：仅 App 版本回退即可；服务端未变；本地 DB 未变。
