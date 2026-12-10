# NAS 同步协议设计（v1）

> 目标：多台手机围绕一台 NAS 共享工单，离线优先、冲突可解释、不依赖公网。
> 本文只定义协议与数据契约，不含具体实现。

---

## 一、设计原则

1. **离线优先**：手机任何时候都能读写本地库；联网时后台同步，断网不影响使用。
2. **服务端不发明业务规则**：NAS 只是"权威存储 + 变更分发"，合并策略在客户端可解释。
3. **字段级合并**：两个人改同一张工单的不同字段，不应该互相覆盖。
4. **一切删除皆墓碑**：`deletedAt` 是普通字段，随同步传播，避免"删除被对端复活"。
5. **幂等**：重复推送同一操作不会产生重复数据。
6. **可审计**：谁、在什么设备、什么时候改了什么（history 表随工单同步）。

---

## 二、拓扑

```
 手机 A ─┐
 手机 B ─┼── HTTPS(局域网自签证书) ──→ NAS: 同步服务 (Docker)
 手机 C ─┘                                 │
                                            ├── PostgreSQL / SQLite
                                            └── 对象存储（附件，二期）
```

- 端口：`8443`（自签 TLS，客户端首次配对时 pin 证书指纹）
- 部署：NAS 上跑一个容器，数据目录挂载到 NAS 卷
- 无公网暴露；异地使用走 VPN 或 Tailscale（不在本协议范围）

---

## 三、身份与配对

| 概念 | 说明 |
|---|---|
| `user` | 一期只有"管理员"，二期加账号 |
| `device` | 每台手机一个 `deviceId`（App 首次启动生成，已实现） |
| `token` | 配对时由 NAS 下发，长期有效，可吊销 |

配对流程：

1. 手机扫码/输入 NAS 地址 + 一次性配对码（NAS 端生成，5 分钟有效）
2. `POST /v1/bind（操作人绑定，取代配对码）` → 返回 `deviceToken` + `serverId`
3. 手机保存 token（EncryptedSharedPreferences）

---

## 四、服务端数据模型

```sql
-- 全局递增序列，所有变更共用一个游标空间
CREATE TABLE change_seq (
  id      BIGSERIAL PRIMARY KEY,
  entity  TEXT NOT NULL,      -- 'ticket' | 'history' | 'community'
  entity_id TEXT NOT NULL,
  rev     INT NOT NULL,
  origin_device TEXT NOT NULL,
  changed_at BIGINT NOT NULL
);

CREATE TABLE tickets (
  id            TEXT PRIMARY KEY,
  community     TEXT NOT NULL DEFAULT '',
  building      TEXT NOT NULL DEFAULT '',
  unit          TEXT NOT NULL DEFAULT '',
  room          TEXT NOT NULL DEFAULT '',
  owner         TEXT NOT NULL DEFAULT '',
  phone         TEXT NOT NULL DEFAULT '',
  phone2        TEXT NOT NULL DEFAULT '',
  content       TEXT NOT NULL DEFAULT '',
  status        TEXT NOT NULL DEFAULT '未完成',
  contact_note  TEXT NOT NULL DEFAULT '',
  assignee      TEXT NOT NULL DEFAULT '',
  source        TEXT NOT NULL DEFAULT 'PASTE',
  raw_text      TEXT NOT NULL DEFAULT '',
  created_at    BIGINT NOT NULL,
  updated_at    BIGINT NOT NULL,
  completed_at  BIGINT,
  deleted_at    BIGINT,
  rev           INT NOT NULL DEFAULT 1,
  device_id     TEXT NOT NULL,
  sync_state    TEXT NOT NULL DEFAULT 'SYNCED'
);

CREATE TABLE ticket_history (
  id         TEXT PRIMARY KEY,
  ticket_id  TEXT NOT NULL,
  action     TEXT NOT NULL,
  detail     TEXT NOT NULL DEFAULT '',
  field_name TEXT,
  before_val TEXT,
  after_val  TEXT,
  device_id  TEXT NOT NULL,
  created_at BIGINT NOT NULL
);
CREATE INDEX ON ticket_history (ticket_id, created_at);

CREATE TABLE communities (
  name       TEXT PRIMARY KEY,
  deleted_at BIGINT,
  rev        INT NOT NULL DEFAULT 1
);
```

> 与手机端现有的 `rev / deviceId / syncState / deletedAt` 完全对齐，**不需要改客户端表结构**。

---

## 五、同步游标

- 服务端维护单调递增的 `seq`（change_seq）。
- 客户端保存 `lastSeq`（本机已拉到的位置）。
- 每次 pull：`GET /v1/changes?since=<lastSeq>&limit=500`
- 返回的是**变更后的完整实体**（upsert 语义，客户端直接覆盖本地），而不是 diff —— 简单、可重放、不怕丢失中间态。

---

## 六、接口

### 6.1 拉取变更

```
GET /v1/changes?since=0&limit=500
Authorization: Bearer <deviceToken>

200 {
  "serverId": "nas-01",
  "nextSeq": 1287,
  "hasMore": false,
  "tickets":      [ { ...实体... } ],
  "history":      [ { ...实体... } ],
  "communities":  [ { "name": "...", "deletedAt": null, "rev": 3 } ]
}
```

### 6.2 推送变更（批量）

```
POST /v1/push
{
  "deviceId": "…",
  "ops": [
    {
      "opId": "uuid",              // 幂等键
      "entity": "ticket",
      "id": "…",
      "baseRev": 3,                // 客户端这次修改基于的版本
      "entityData": { ...完整实体... },
      "history": [ { ...新增的历史条目... } ]
    }
  ]
}
```

响应（逐条）：

```
200 {
  "results": [
    { "opId": "…", "status": "applied",  "newRev": 4, "serverSeq": 1290 },
    { "opId": "…", "status": "duplicate" },                    // 幂等命中
    { "opId": "…", "status": "conflict", "server": {...}, "serverRev": 5,
      "fieldConflicts": ["content","status"] }
  ],
  "nextSeq": 1291
}
```

- `applied`：服务端 `rev = baseRev + 1` 入库，写 change_seq。
- `conflict`：`baseRev != 服务端当前 rev`。服务端**不覆盖**，把当前实体和字段级冲突清单返回。
- `duplicate`：`opId` 已处理过（客户端重试安全）。

### 6.3 其他

| 接口 | 用途 |
|---|---|
| `POST /v1/bind（操作人绑定，取代配对码）` | 设备配对，换 token |
| `GET /v1/health` | 探活，客户端判断 NAS 是否可达 |
| `POST /v1/communities` | 小区名单增删（小流量，可走 push 的 entity） |

---

## 七、冲突处理

### 7.1 判定

冲突的唯一依据是 **`baseRev` ≠ 服务端 `rev`**，与时间戳无关（手机时钟不可信）。

### 7.2 字段级三方合并

客户端持有：`base`（推送前的本地版本）、`mine`（我的修改）、`server`（服务端当前）。

对每个字段：

| 情况 | 结果 |
|---|---|
| `mine == base`（我没改） | 取 `server`（对方改的） |
| `server == base`（对方没改） | 取 `mine`（我改的） |
| 两边都改且 `mine == server` | 取任一 |
| 两边都改且不同 | **真冲突** → 该字段保持 `mine` 并标记，界面提示"本条有冲突，请确认" |

合并后以 `server.rev` 为 `baseRev` **重试推送**（此时 `baseRev == rev`，必然 applied）。

> 这样：不同字段并行修改自动合并；同字段冲突只影响该字段，并把决定权交给人。

### 7.3 删除 / 恢复

- 删除 = `deletedAt = now` + `rev + 1`，作为普通变更同步
- 恢复 = `deletedAt = null` + `rev + 1`
- 冲突规则同上；删除是"字段值"，不特殊对待

### 7.4 冲突可见性

- 工单卡片出现"⚠ 冲突待确认"标记
- 详情页展示字段级的"我的值 / 服务器值"，一键选用

---

## 八、客户端实现

### 8.1 本地状态

| 字段 | 含义 |
|---|---|
| `syncState = LOCAL` | 从未同步过（一期状态） |
| `syncState = DIRTY` | 有未推送修改 |
| `syncState = SYNCED` | 与服务器一致 |

写入路径（Repository）在 `saveEdits / setStatus / softDelete` 时把 `syncState` 置 `DIRTY`。

### 8.2 调度

- **WorkManager**：
  - 一个 `SyncWorker`，约束：`NetworkType.CONNECTED`
  - 触发：应用启动、写操作后 5 秒防抖、每 15 分钟周期（周期任务最小值）
  - 手动"立即同步"按钮
- 同步顺序：**先 push 再 pull**（或 pull→merge→push），避免刚推的数据又被自己拉回。

### 8.3 失败与退避

- 网络失败：指数退避（30s → 1m → 5m → 15m），不阻塞 UI
- token 失效：进入"需要重新配对"状态，停在设置页提示
- 冲突：不算失败，记入待确认队列

---

## 九、安全

| 项 | 方案 |
|---|---|
| 传输 | HTTPS + 自签证书，客户端 pin 指纹 |
| 鉴权 | 每设备独立 token，可在 NAS 端吊销 |
| 数据 | NAS 卷建议加密（LUKS / ZFS 加密数据集） |
| 审计 | 服务端保留 change_seq 历史，可回溯谁改了什么 |
| 备份 | NAS 自身快照（这是 NAS 的职责，手机端不再做备份） |

---

## 十、分阶段落地

| 阶段 | 内容 | 验收 |
|---|---|---|
| **P0 只读拉取** | 服务端导入现有数据；手机 pull 覆盖本地 | 两台手机看到同一批工单 |
| **P1 单向推送** | 手机 push 新建工单 | A 建单，B 15 分钟内看到 |
| **P2 双向 + 冲突** | 完整 push/pull + 三方合并 | 两人改不同字段自动合并；同字段出现冲突提示 |
| **P3 账号权限** | 多用户、角色（管理员/维修工）、按小区授权 | 权限外工单不可见 |
| **P4 附件** | 图片上传、对象存储、缩略图 | 附件随工单同步 |

---

## 十一、与现有客户端的衔接点

| 现有 | 用途 |
|---|---|
| `TicketEntity.rev` | `baseRev` 的来源 |
| `TicketEntity.deviceId` | 变更来源 |
| `TicketEntity.syncState` | 待推送队列标记 |
| `TicketEntity.deletedAt` | 墓碑同步 |
| `HistoryEntity` | 随操作一起推送，形成审计链 |
| `deviceId`（App 启动生成） | 配对后直接沿用 |

**不需要做数据库迁移**，只需新增一个 `SyncWorker`、一个 `RemoteDataSource` 和设置页里的配对入口。

---

## 十二、待定项

1. NAS 上的服务用什么写：Ktor / Go / Node —— 取决于你 NAS 的 Docker 能力
2. 是否需要"按小区授权"（多支维修队时）
3. 冲突提示的频率上限（避免一次拉取弹几十条）
4. 首次全量导入的通道（建议 NAS 端提供一个导入 CSV 的脚本）
