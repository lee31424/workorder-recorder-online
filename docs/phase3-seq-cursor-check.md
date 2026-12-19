# 核查：Db.push() 响应 seq 的读取时机与 lastSeq 游标

> 结论：**当前实现不存在“A 读到 B 的 change_seq 而跳过 B 变更”的实际问题**；
> 未修改任何生产代码，只新增了 2 个服务端测试 + 2 个 App 单测。App 测试 100/100、instrumented 8/8、服务端 25/25 通过。

## 1. 相关服务端代码

- `Db.push()`（`server/.../Db.kt:413-452`）：**整个函数体在 `synchronized(this)` 内**；事务 `commit`（442）之后，仍在同一把锁内调用 `PushResponse(results, currentSeq())`（451）。`currentSeq()` 本身也是 `synchronized(this)`，被已持有该锁的 push 线程重入调用。
- `Db.currentSeq()`（191-199）：新开连接 `SELECT COALESCE(MAX(id),0) FROM change_seq`。虽然新连接能读到已提交的其他事务，但当前 JVM 中没有任何其他线程能在 A 的 `commit` 与 `currentSeq()` 之间提交：
  - `change_seq` 仅由私有 `nextSeq()` 写入（570+）；
  - `nextSeq()` 只被 `applyTicket`（520/541）与 `applyCommunity`（566）调用；
  - 二者只被 `Db.push()` 调用，而 `Db.push()` 全程持有 `Db` 实例锁；
  - 生产环境只有一个 `Db` 实例、单容器单 JVM；不存在第二个进程写同一 SQLite 文件的设计。
- `Db.push()` 没有使用“commit 后释放锁再取 currentSeq”的写法；`currentSeq()` 的独立连接不会引入窗口。
- 例外假设：若绕过服务、用外部进程直接写同一 DB 文件（不属于当前部署/API），JVM 锁不覆盖；当前运维方式不存在这种写入者。

## 2. Android 对 seq 的处理

- `SyncEngine.pushPending()`：只读取 `response.results`（137 行首结果、200 行冲突重试结果）；**从不读 `PushResponse.nextSeq`，也从不读 `PushResult.serverSeq`**。全工程搜索 `nextSeq`：App 侧只有 `SyncDto` 字段定义 + `pullChanges` 的 `ChangesResponse.nextSeq`。
- `SyncEngine.pullChanges()`（246-281）：
  - `since = prefs.state.value.lastSeq`（247）
  - 应用本次响应的全部 tickets / history（258-274）
  - 才 `since = response.nextSeq; prefs.setLastSeq(since)`（276-277）
  - 若 `hasMore` 继续用新 since 拉下一页（278）。
- `SyncEngine.waitForChange()`（287-293）：`/v1/wait` 返回的 seq **只用于 `seq > state.lastSeq` 判断**，不写 lastSeq。
- `SyncPrefs.setLastSeq` 的唯一生产调用方是 `pullChanges`；`lastSeq` 仅在 `unpair` 时清零。
- `/v1/health.seq` 不用于 lastSeq。
- `Db.changes()` 的 `nextSeq = rows.last().first`（返回页最后一行 change_seq 的 id）；客户端处理完该页全部实体后才推进游标。若期间有更新的变更，其 id 大于该 nextSeq，下一次 pull 仍会拿到，不会跳过。

## 3. 四个问题的答复

1. **push 响应中的 seq 是否被 Android 用来更新 lastSeq？** 否。`PushResponse.nextSeq` 与 `PushResult.serverSeq` 在 App 中没有任何读取；lastSeq 只由 `/v1/changes` 的 `ChangesResponse.nextSeq` 推进。
2. **A commit 后、currentSeq 前 B 能否先提交并被 A 读到？** 当前实现下不能：A 在整个 push（含 commit→currentSeq）期间持有 `Db` 实例锁，B 的 push（唯一 change_seq 写入路径）无法进入。`currentSeq()` 的新连接只读到 A 自己事务及更早已提交的数据；不存在“A commit 后插入 B”的窗口。
3. **A 是否会因此跳过 B 尚未拉取的变更？** 当前不会：未使用 push seq 作游标。**并且**：`push.nextSeq` 是**全局当前最大 seq**，天然包含更早的其他设备提交；若未来任何客户端把它当 lastSeq，即便没有线程窗口，也可能越过尚未拉取的变更（服务端测试 2 已演示 `A.nextSeq > B 早先 seq`）。所以不要把它当游标。
4. **能否在 A 的事务内、commit 前读取本事务最大 change_seq 并 commit 后返回？** 技术上可以：同一连接在 commit 前能读到本事务已插入的 change_seq（`SELECT MAX(id) FROM change_seq`，或让 `nextSeq()` 的返回值累计局部 max）；commit 后把该局部变量拼响应即可。但需注意：
   - 若本次请求只产生 duplicate/conflict（没有新 seq），局部 max 应为 0/未产生，不能拿全局 max 冒充；
   - push 响应本就不应作为拉取游标；在 App 未消费该字段的情况下，改动无实际收益，反而改变既有服务端响应语义。
   - 因此本次**不做代码修改**。

## 4. 测试依据（新增）

### 服务端 `PushSequenceConsistencyTest`（2 条，通过）
- `并发 push 的响应 nextSeq 只等于本次请求自身的 seq`：
  - 两线程、40 轮，用 CountDownLatch 同时发起两个**不同工单**的 push（baseRev=0，各产生 1 条 ticket 变更）；
  - 断言每个响应 `nextSeq == 该响应 results[0].serverSeq` 且两线程的 seq 相邻。
  - 若存在“A commit 后 B 在 A.currentSeq 前提交”的窗口，先提交者的 nextSeq 会等于后提交者的 seq，断言必失败。当前 40 轮全部通过。
- `push nextSeq 是全局当前最大 seq 包含更早的其他设备提交`：
  - B 先 push（seq=b），A 后 push（seq=b+1）；断言 A.nextSeq=b+1 > b —— 演示若当游标使用会越过 B 更早的变更（反证不可当游标）。

### App `SyncCursorTest`（2 条，通过）
- `push 响应的 nextSeq 与 serverSeq 不推进 lastSeq ...`：
  - Fake push 返回 `nextSeq=999`、`serverSeq=555`；`/v1/changes` 第一次 `nextSeq=7`；
  - 同步后 `lastSeq==7`（不是 999/555），`changes` 调用起点仍是 0；
  - `/v1/wait` 返回 999 → `waitForChange` true，但 `lastSeq` 仍 7；下一次 changes 起点仍为 7（不是 999）；
  - 直到第二次 `changes.nextSeq=12` 才变为 12。
- `只有处理完 pull 的 changes 响应后才以 ChangesResponse nextSeq 推进 lastSeq`：
  - changes 响应包含一条远端 ticket + nextSeq=42 → 本地落库且 lastSeq=42。

## 5. 最终结果

| 测试 | 结果 |
|---|---|
| App JVM 单测（原 98 + `SyncCursorTest` 2） | **100 / 100 通过** |
| App instrumented（Room 迁移 2 + Repository 6） | **8 / 8 通过** |
| 服务端测试（原 23 + `PushSequenceConsistencyTest` 2） | **25 / 25 通过** |

- 生产代码未改；未修改数据库结构/API/签名/包名；未部署 NAS；未构建或分发正式 APK。
- 新增测试文件：`server/src/test/kotlin/com/heating/server/PushSequenceConsistencyTest.kt`、`app/src/test/java/com/heating/repair/data/sync/SyncCursorTest.kt`。
