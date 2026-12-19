# 第三阶段：测试补齐与并发修复（未部署）

> 第二阶段提交 `629d687` 保持不动（未 amend/rebase）。本阶段在其上新增测试与修复。
> App 源码：1.6.2 / versionCode 21；服务端源码：1.5.1（均未部署、未分发 APK）。
> 未修改 Room schema；未修改服务端 API 协议；未改包名/签名。

## 1. 新增测试

### Room 迁移（androidTest，`AppDatabaseMigrationTest`，2 条）
- `每个历史版本迁移到6后数据完整`：分别用 `MigrationTestHelper` 建 v1、v2、v3、v4、v5 数据库并插入工单/历史，执行真实 `MIGRATION_1_2…5_6` 迁移到 v6，逐版本断言：
  - 工单字段、地址/业主/电话/内容、createdAt/updatedAt、rev、deviceId、syncState；
  - 删除状态（`deletedAt`）、已完成工单的 `completedAt`；
  - `syncedSnapshot`：v3 起保留原值，v1/v2 迁移后为 `''`；
  - v1 `已联系` → `未完成`；
  - 历史明细/before/after/createdAt；`operator`（v4 起保留，之前默认 `''`）；`synced`（v5 起保留 1，之前默认 0）；
  - v6 新列：`visitAt/resultType` 为 NULL、`resultNote=''`；
  - `runMigrationsAndValidate` 自动校验每步 schema（含索引）。
- `v1到6完整链迁移后Room可打开并通过DAO读取`：v1 → 6 全链后用正式 `Room.databaseBuilder(...).addMigrations(...)` 打开并 DAO 读取验证。

### Repository / Room + SyncEngine 集成（androidTest，`RepositoryAndPushRaceTest`，6 条）
- 真实 Room in-memory + 生产 `TicketRepository`（注入 `db.withTransaction`）：
  1. `createTickets` 时 ticket_history 触发器失败 → 工单+历史整体回滚；
  2. `setStatus` 历史失败 → 状态/rev 不变；
  3. `saveEdits` 历史失败 → 字段/rev 不变；
  4. 并发 `setStatus` + `setContactNote` → 两个修改都保留（rev 3）；
  5. 同步写（markSynced）在可暂停事务中持有写互斥时，本地写必须等待；释放后两者效果都在（rev3、DIRTY、联系备注、baseRev 2）；
  6. **推送期间用户再次编辑（真实 Room）**：第一次 push 卡在 suspend 请求；`repo.setContactNote` 写第二次修改（rev3）；放行第一次响应；断言第二次修改仍 DIRTY、rev3、字段保留、基线快照 baseRev=2、第一次历史已同步而第二次仍 pending；下一轮以 baseRev=2 补推成功。

### SyncEngine 交互/边界（JVM 单测，`SyncEngineRaceTest`，9 条）
Fake 的 push 改为 suspend 回调，可模拟请求延迟/挂起。
1. 推送期间本地再次编辑 → 旧响应不覆盖、不标已同步、下轮补推（第一次先失败于旧实现）；
2. 推送冲突响应返回时本地已再次修改 → 合并必须基于最新本地状态（第一次先失败于旧实现）；
3. 网络超时重试 → 两次请求携带同一批历史 id，不产生重复本地历史；
4. 网络超时但服务端已应用 → 下轮冲突合并 + 重试仍带同一历史，只留一份；
5. duplicate 带 newRev；
6. 服务端 rev 高于本地 → 冲突后以高版本重试；
7. 两台设备同时修改同一工单的不同字段 → 合并两边都保留；
8. 多条工单带延迟连续推送，单条失败只跳过该条；
9. 本地删除 + 服务端同时改其它字段 → 本地墓碑与远端字段都保留。

### 服务端真实 SQLite（JUnit，`PushConsistencyTest`，8 条）
1. 同一工单并发 push（两线程）→ 一个 applied、一个 conflict，rev 不丢；
2. 相同 opId 重复 push → duplicate，无工单/历史/seq/op_log 变化；
3. 冲突不递增 rev；用正确 baseRev 重试后 rev 正常 +1；
4. 历史按 ID 去重：重复历史不新增行，也不新增 change_seq 历史事件；
5. 新建工单时历史写入失败（SQLite trigger）→ 工单/历史/op_log/change_seq 全回滚；
6. 已有工单更新时历史失败 → 字段/rev/变更序列全回滚；
7. 同一请求多 op 中途失败 → 前面的 op 也回滚（整请求事务）；
8. 删除/恢复的服务端历史保留原始 operator/createdAt/deviceId；恢复后 ticket rev=3、deletedAt=null。

## 2. 新测试暴露的问题与修复

| # | 问题 | 旧实现后果 | 修复 |
|---|---|---|---|
| 1 | **推送成功时用户再次编辑同一工单**：`markSynced` 按发起推送时的旧对象无条件把 rev 设为服务端 newRev、syncState=SYNCED、快照写旧字段 | 第二次修改被标成已同步（rev 被旧响应覆盖），永不补推；随后 pull 会用服务端旧版本覆盖本地，数据丢失 | `SyncStore.markSynced(..., expectedRev)` 返回 Boolean：仓库在同一写互斥事务中比较当前 rev；相等才标 SYNCED；不等（推送期间有新编辑）只把 `syncedSnapshot` 更新为「已推送版本 + 新 baseRev」，保留本地字段/rev/DIRTY；引擎 applied / duplicate / 冲突重试都传 expectedRev，未标成功则计 skipped、下轮补推 |
| 2 | **冲突响应返回前用户又改**：引擎用请求开始时捕获的 ticket 合并并 `upsertRaw(mergedTicket)` | 合并覆盖更新后的本地编辑（丢更新） | 新增 `SyncStore.mergeWithServerForRetry(ticketId, server)`：在写互斥+事务内读取**当前**本地状态做三方合并、以 server.rev 为基线；引擎不再用旧对象 upsert |
| 3 | **pull 合并读→合并→写窗口**：引擎 `findRaw` 后合并再 `upsertRaw` | 窗口内用户编辑会被旧合并结果覆盖 | 新增 `SyncStore.applyRemoteTicket(dto)`：写互斥+事务内读当前本地、判断 SYNCED/合并、写回；返回是否冲突合并；引擎 pull 只调用它 |
| 4 | **服务端 push 没有事务**（每列 autoCommit=true） | 历史插入失败时 ticket/seq/op_log 已提交，数据半写；多 op 请求前面的 op 不回滚 | `Db.push`：整请求 `autoCommit=false`，全部成功后 commit；任何 Throwable rollback 并抛出；`currentSeq()` 移到事务提交后另开连接读取 |
| 5 | **重复历史仍生成 change_seq**：`INSERT OR IGNORE` 后无条件 `nextSeq` | 重复提交同一批历史产生多余变更事件 | 只有实际插入（executeUpdate>0）才 `nextSeq("history", ...)` |

补充：新增 `SyncSnapshot.kt`（快照 `_baseRev` 读写、baseRevOf、`withMergedFields`），同步引擎与仓库共用一份映射；无行为的额外变更。
说明：服务端测试初始失败中「删除/恢复历史 deviceId=dev-A」是测试夹具把历史 deviceId 固定为 dev-A 引起（服务端按 DTO 保存），已修正夹具，不是代码问题。

## 3. 测试结果（最终）

| 测试 | 结果 |
|---|---|
| App JVM 单测（原 89 + 新 `SyncEngineRaceTest` 9） | **98 / 98 通过** |
| App instrumented（migration 2 + repository 6） | **8 / 8 通过**（API 36 emulator，`connectedDebugAndroidTest`） |
| 服务端测试（原 15 + 新 `PushConsistencyTest` 8） | **23 / 23 通过** |
| `assembleDebug` / `assembleRelease` | 成功；release APK 1.6.2 / code 21（仅编译验证，未分发） |
| lint | 既有 2 errors（SettingsScreen StateFlow，UI 批次）+ 11 warnings；本阶段无新增 error |

## 4. 未覆盖/残余风险

1. 迁移测试用手工构造的历史版本测试数据；覆盖版本 1..5 → 6 与全链 Room 打开，但未在真机旧生产数据库副本上跑（未清空/未触碰真实数据）。
2. Repository 原子性测试覆盖 createTickets/setStatus/saveEdits（及并发/同步交错）；setVisitAt/completeWithResult/softDelete/restore/hardDelete 等未逐一注入失败；它们走同一个 `write{}` 事务包装。
3. 并发测试是确定性窗口（gate/pause），不是高并发压力/模糊测试；仍可能出现未覆盖的线程调度。
4. 服务端整请求事务化后，多 op 请求异常会整请求回滚（返回 500）；当前 App 每次 push 只发一个 op；旧的多 op 调用方需要整请求重试（未见现有客户端使用）。
5. 未做端到端双设备 UI 验证（待最终交付阶段）。
6. 之前已记录的遗留仍在：旧版本写坏的远端删除历史无法自动还原；hardDelete 的本地历史无法上传；verifyOnServer 的 ViewModel 路径没有单独单测。
7. SyncEngine 仍没有失败退避/断点续推调度（除本轮的事务与并发）；网络超时重试依赖下一次触发。
8. 未测试社区（community）实体 push；未测试 SyncApi 真实 HTTP 层（Fake 层覆盖引擎，服务端真实 DB 覆盖 push 逻辑）。

## 5. 结论建议

- 建议进入最终 UI 优化及交付阶段。
- 注意：本阶段 **服务端也有改动**（Db.push 整请求事务 + 历史去重 seq + health 1.5.1），交付阶段需要构建并部署服务端（先备份 NAS data/app）、再安装 1.6.2 APK 并做模拟器/真机冒烟；不部署 NAS 之前当前运行时仍为 1.5.0，不含上述并发修复。
- 部署前继续遵守：不清空数据库、不动签名、不卸载手机。
