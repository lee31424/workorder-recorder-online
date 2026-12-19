# 第一阶段部署记录（2026-12-19）

> 部署内容：App 1.6.0 / versionCode 19；NAS 服务端 1.5.0（`server` 代码在 `b15b5a8`）。
> 部署前先原样提交了已部署但未提交的 wait 过载退避改动（`ae58dd7`），本地构建 jar 与 NAS 运行 jar SHA-256 一致（`96802DAD…`）。

## 1. 部署前数据核对（只读查询）

| 项 | 部署前 | 部署后 |
|---|---|---|
| 工单总数 | 101 | 101 |
| 活跃工单（未删除） | 75 | 75 |
| 删除（回收站）工单 | 26 | 26 |
| 操作历史 | 242 | 242 |
| 设备 devices | 9 | 9 |
| tokens | 17 | 17 |
| 操作人 operators | 19 | 19 |
| `bind_requests` 表 | 不存在 | 新建（0 行） |

- 部署前后计数完全一致，无数据丢失。
- 现有已绑定设备的旧 token 在部署后直接调用 `GET /v1/changes` 返回 **200**（无需重新绑定）。

## 2. 部署前备份（NAS `/home/Lee/heating-sync`）

- 备份时间：2026-12-19 23:53（容器先停止再备份，保证 SQLite 一致性）
- `app.bak-20261219-2352`（30 MB，旧服务端程序）
- `data.bak-20261219-2352`（14 MB，`sync.db` + 每日导出 JSON）
- `docker-compose.yml.bak-20261219-2352`、`.env.bak-20261219-2352`、`Dockerfile.bak-20261219-2352`

## 3. 部署动作

1. 上传新构建的 `heating-sync-server` 分发包（jar SHA-256 `3D6C3B07F8B5159813AED19F4094463E6E0F1913971E2391CBFB17A67F1E30CC`）。
2. 更新 `docker-compose.yml`：增加 `ADMIN_COOKIE_SECURE`、`BIND_APPROVAL` 环境变量透传（端口映射与 Dockerfile 保持不变）。
3. 更新 `.env`：`ADMIN_COOKIE_SECURE=true`、`BIND_APPROVAL=true`（`ADMIN_TOKEN` 保留原值，未改）。
4. 替换 `app/`，`docker compose up -d --build --force-recreate`。

## 4. 部署后验证

- `/v1/health` → `{"status":"ok","serverId":"<SERVER_ID>","version":"1.5.0",...}`；容器 `healthy`。
- 已绑定旧 token 调 `/v1/changes` → 200。
- 后台：未登录/`?token=` 均显示登录页；口令 POST 登录 302，Cookie 含 `HttpOnly; SameSite=Strict; Path=/admin; Max-Age=43200; Secure`。
- 后台响应头含 CSP、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer`、`Cache-Control: no-store`。
- 口令记录已由旧格式在登录成功后自动升级为 PBKDF2（`pbkdf2-sha256$600000$…`）。
- 启动日志无管理口令、无 token 输出。

## 5. 模拟器验证（API 36，`com.heating.repair.online.debug` 与 release 包）

- 旧已绑定设备升级到 1.6.0 后，同步设置显示原操作人（v15test/rr），最后同步时间更新，待同步 0，无需重新绑定。
- 「更换操作人」：提交后显示「已提交申请，等待管理员批准」，旧操作人仍显示；后台批准后 App 自动切换为新操作人（ApproveTest）。
- 首次绑定（解除绑定后重新申请）：提交后显示等待界面与机器码；后台批准后自动完成绑定（ApproveTest2），prefs 写入新 token。

## 6. 回滚方法（如需）

```bash
cd /home/Lee/heating-sync
docker stop heating-sync
rm -rf app && mv app.bak-20261219-2352 app
rm -rf data && mv data.bak-20261219-2352 data
mv docker-compose.yml.bak-20261219-2352 docker-compose.yml
mv .env.bak-20261219-2352 .env
docker compose up -d --build --force-recreate
```

注意：口令记录若已升级为 PBKDF2，旧服务端无法解析；回滚到旧程序时必须同时恢复 `data` 备份（或删除 `meta` 中 `adminPassword` 行，回退到环境变量口令）。
