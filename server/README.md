# 工单助手 · 同步服务端

Kotlin + Ktor + SQLite 的轻量同步服务，给「工单助手 · 联网版」用。
协议见 [../docs/sync-protocol.md](../docs/sync-protocol.md)。

## 一、部署（fnOS / 任意 Linux）

```bash
cd server
echo 'ADMIN_TOKEN=换成你的密码' > .env
docker compose up -d --build
curl http://127.0.0.1:18080/v1/health
```

首次启动日志里会打印 `serverId` 和管理页地址：`http://<NAS地址>:18080/admin?token=<ADMIN_TOKEN>`

## 二、账号与配对

1. 打开管理页 → 填「账号名」（如：操作人A）→ 新增账号
2. 点「生成配对码」→ 页面显示 **6 位配对码 + 二维码**（5 分钟有效、只能用一次）
3. 手机 App：设置 → 同步 → 填 NAS 地址 + 配对码（或扫码）

> Q11 的决策是"每人一个账号、不要密码"。账号只用于归属（谁建的/谁改的），不做权限隔离。

## 三、公网访问（DDNS + 反代）

按你的环境（fnOS + lucky 反代 + `nas.example.com`）：

1. lucky 里新建一个**反向代理**：
   - 前端：`https://nas.example.com`（域名解析到你家公网 IP，lucky 负责申请/续期证书）
   - 后端：`http://127.0.0.1:18080`
2. NAS 防火墙只放行反代用的 443（以及 DDNS 需要的），**不要**把 18080 暴露到公网
3. 手机端地址填 `https://nas.example.com`

> 免费域名 2027-05 到期，换域名时只需在 App 设置里改地址，数据不受影响。

## 四、接口

| 接口 | 说明 |
|---|---|
| `GET /v1/health` | 探活，返回 `serverId` 与当前序列 |
| `POST /v1/pair` | `{code, deviceId, deviceName}` → `{token, accountId, accountName}` |
| `GET /v1/changes?since=&limit=` | 增量拉取（Bearer token） |
| `POST /v1/push` | 批量推送（Bearer token），返回 applied / duplicate / conflict |
| `GET /admin?token=` | 管理页（账号、配对码、二维码） |

推送冲突判定：`baseRev != 服务端 rev` → 返回 `conflict` + 服务端实体 + `fieldConflicts` 字段名列表，
客户端做三方合并后用新的 `baseRev` 重试。

## 五、备份

- **每日导出**：服务端每天写一份 `data/export-YYYYMMDD.json`，保留最近 30 份
- **NAS 快照**：建议在 fnOS 里对 `server/data` 目录开定时快照（这是 NAS 的本职）

## 六、本地开发

```bash
cd server
PORT=18080 DB_PATH=./data/dev.db ADMIN_TOKEN=devtoken ../gradlew run
curl http://127.0.0.1:18080/v1/health
```

## 七、待办

- [ ] App 端同步接入（设置页 / RemoteDataSource / WorkManager）
- [ ] 冲突 UI（列表 ⚠、详情页左右对比）
- [ ] token 吊销接口
- [ ] 账号改名/删除
