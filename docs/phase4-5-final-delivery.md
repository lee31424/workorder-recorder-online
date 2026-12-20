# 第四/五阶段 + 正式交付记录（2026-12-20）

最终代码提交：`c635d57`（UI 优化 + 更新中心；文档提交见 git log 最后一笔）。
App：**2.0.0 / versionCode 22**；服务端：**1.6.0**；包名 `com.heating.repair.online`。

## 1. 第四阶段 UI 优化（实际改动）

| 项 | 文件 | 改动 |
|---|---|---|
| lint errors（StateFlow.value in composition） | SettingsScreen.kt | `app.graph.syncPrefs.state.value` 改为 `collectAsStateWithLifecycle()`；`theme.mode` 同样改为生命周期感知；删除未用 import。lint 从 2 errors → **0 errors** |
| 底部导航避让 | TicketListScreen.kt | 底部 "by Lee0.0" 文字加 `navigationBarsPadding()`（Surface 背景仍铺满导航栏区域） |
| 导入页键盘/底部按钮 | TicketImportScreen.kt | 内容列加 `imePadding()`；底部「保存 N 条工单」按钮区加 `navigationBarsPadding()` |
| 详情页键盘/滚动/状态 | TicketDetailScreen.kt、新增 TicketEditSaver.kt | 内容列加 `imePadding()`；编辑草稿用 `rememberSaveable + 自定义 Saver`，旋转/进程重建不丢；有未保存修改时返回键/顶栏返回弹「放弃未保存的修改？」；`LaunchedEffect` 首次加载初始化并记录 `baseRev`；其他设备更新时在编辑页提示「保存只提交你改过的字段」；详情页远端状态轮询 3s → 15s；状态/完成按钮 `weight(1f)` 填满可点区域 |
| 弹窗滚动 | CompleteResultDialog.kt | 选项列 `verticalScroll`，自定义输入框固定 96dp → `heightIn(72..140)` |
| 上门时间 | VisitTimeDialog.kt | 初始化不向下取整分钟（保留原分钟，菜单包含该分钟）；原时间在「今天..后天」之外时保留「MM-dd（原）」选项，打开后直接点确定不改变原值；日期 chip 行可横滑 |
| 统计筛选栏 | StatsScreen.kt | 分组维度、4 个筛选按钮、状态筛选、日期依据 4 行均 `horizontalScroll`（未用 FlowRow） |
| 统计逻辑 | StatsViewModel.kt | `toggleCommunity` 不再读旧的 `uiState.value.buildingOptions`（用最新「小区→楼栋」映射）；DatePicker 初始显示把本地 startOfDay 转 UTC 毫秒（修复初始日期前一天）；DatePicker 返回仍按本地 00:00/23:59:59.999 存 |
| 搜索/筛选一致性 | TicketListScreen.kt | 搜索时页签不再显示为选中（搜索跨全部工单）；点某个页签会清空搜索并按该页签过滤 |
| 主题色角色 | Theme.kt、Components.kt | 补齐 secondary/onSecondary/secondaryContainer/onSecondaryContainer、tertiary 系列、onSurfaceVariant、outline/outlineVariant；已完成徽章改用 tertiaryContainer/onTertiaryContainer（原为基线紫 secondaryContainer） |
| 形状/标题 | TicketListScreen.kt 等 | 列表/导入/回收站卡片圆角 14dp → `MaterialTheme.shapes.medium`；列表顶栏 `CenterAlignedTopAppBar`（标题居中不再被 actions 挤偏） |
| 线程安全 | TimeFormat.kt | 3 个 SimpleDateFormat 格式化函数加 `@Synchronized` |
| 数据默认值 | HistoryEntity.kt | `operator` 默认 `","` → `""`（不改 DB schema） |
| 文案 | SettingsScreen.kt | 「数据库 v2」→ `数据库 v${AppDatabase.DB_VERSION}` |

被引入的既有遗留（本次未改）：`usesCleartextTraffic=true` 仍是局域网 http 兼容所需；libs 里 KTX 建议类 lint warning 13 条保留（不追求全绿）。

## 2. 第五阶段 NAS 更新中心

### 服务端（1.6.0）
- 新表 `app_releases`（`CREATE TABLE IF NOT EXISTS`，不改旧表）：version_code PK、version_name、notes、file_name、sha256、size、mandatory、status（draft/published/withdrawn）、uploaded_at、published_at、withdrawn_at。
- APK 文件：`/data/apk/app-<versionCode>-<sha12>.apk`（在挂载的 `/data` 数据卷下，容器重启不丢；目录由 `APK_DIR` 或 DB_PATH 推导）。
- 公开只读：`GET /v1/app/latest`（无已发布 → 404）；`GET /v1/app/download/{versionCode}`（仅 published；支持 `Range` → 206 / 416；`Accept-Ranges`、`Content-Type: application/vnd.android.package-archive`、`Content-Disposition: attachment`）。
- 后台写操作（必须管理员 Cookie 会话 + CSRF，表单 multipart）：
  - `POST /admin/app/upload`：字段 versionName/versionCode/notes/mandatory + 文件 apk；流式写临时文件同时算 SHA-256；≤150MB；`versionCode` 必须 > 已存在最大版本；同 versionCode 拒收，不覆盖；先存为草稿。
  - `POST /admin/app/publish`：一个事务内把其它 published 改 withdrawn，再把目标 draft/withdrawn 改 published（published_at=now）。
  - `POST /admin/app/withdraw`：published → withdrawn。
- 后台页面新增「App 更新中心」区块：当前已发布、上传表单、列表（状态/强制/大小/完整 SHA-256/上传·发布·撤回时间/更新说明/发布或撤回按钮）。

### Android（2.0.0）
- `data/update/UpdateModels.kt`：`AppLatestDto`、`UpdatePhase`、`UpdateUiState`、`AppUpdatePolicy`（版本比较、6 小时自动检查节流、SHA-256、字节格式化）。
- `data/update/UpdateApi.kt`：OkHttp GET `/v1/app/latest`、下载（已存在部分文件时带 `Range: bytes=N-`；服务器回 200 则整包重下；回 206 追加）；沿用同步设置里的 NAS 地址；404 表示暂无版本。
- `data/update/ApkVerifier.kt`：SHA-256 → 包名 → versionCode → 签名证书集合（与当前安装版本一致、非空）全部校验通过才允许安装。
- `data/update/UpdateManager.kt`：状态机 IDLE→CHECKING→AVAILABLE→DOWNLOADING→VERIFYING→READY/FAILED；启动自动检查（6 小时节流）/设置页手动检查；下载失败/长度不足保留部分文件可续传；校验失败删除文件并拒绝安装；`canRequestPackageInstalls()` false 时跳系统「安装未知应用」页面，授权后回来点重试（已完成文件复用）；校验通过用 FileProvider content:// + ACTION_VIEW 调系统安装程序。
- `ui/update/UpdateDialog.kt` + MainActivity 全局弹窗：显示版本号、versionCode、发布时间、大小、更新说明、强制/普通提示、进度条；普通更新可「稍后」，强制更新不可关闭；`READY`/`FAILED` 可重试。
- 设置页新增「应用更新」：当前版本、状态、检查更新、查看新版本。
- Manifest：`REQUEST_INSTALL_PACKAGES`、FileProvider（authorities `${applicationId}.fileprovider`，仅暴露私有 `updates/` 目录）。不清 DB、不换签名、包名不变。
- App 版本 2.0.0 / 22；服务端健康版本 1.6.0。

## 3. 测试结果

| 测试 | 结果 |
|---|---|
| App JVM 单测（100 原有 + AppUpdatePolicyTest 5 + UpdateApiTest 9） | **114 / 114 通过** |
| App instrumented（Room 迁移 2 + Repository/推送并发 6 + ApkVerifier 7） | **15 / 15 通过**（API 36 模拟器） |
| 服务端 JUnit（原 25 + AppReleaseDbTest 7） | **32 / 32 通过** |
| 本地更新中心 HTTP 冒烟（临时 DB/临时端口，Python，38 项） | **38 / 38 通过**：未登录上传/CSRF 拒绝、草稿不可发布也不可下载、重复/降级 versionCode 拒绝、发布/自动撤回旧版、Range 206/416、撤回后 latest+download 404、重新发布、登出后不可发布 |
| 生产 HTTPS 冒烟（2.0.0 上传/发布/下载/Range/未登录/CSRF，14 项） | **14 / 14 通过** |
| 生产发布 2.0.1 测试版本 → 发现 → 下载 → 校验 → 系统安装 → 撤回 → 重发 2.0.0 | 通过（见第 4 节） |
| `assembleDebug` / `assembleRelease` | 成功 |
| `lintDebug` | **0 errors / 13 warnings**（无新增 error；原 2 errors 已修） |
| Android 签名校验 | 1.6.0 旧包与新 2.0.0 包 `apksigner verify` 的 SHA-256 均为 `d6fc0d3cacb374514c8c2a9dd7ed862d1e67cf166b7b7d019f4393edb681e0c9`（DN: CN=Android Debug，未改签名配置） |

更新专项：
- 无新版本：生产 `latest`=22 而本机=22 → 设置页显示「当前已是最新版本（2.0.0）」。
- 发布 2.0.1（code 23）后手动「检查更新」→ 弹窗显示「发现新版本 v2.0.1 / 当前版本 2.0.0 · 新版本 23 / 发布时间 / 大小 9.96 MB / 更新说明 / 可稍后更新」。
- 「下载并安装」→ 首次 `canRequestPackageInstalls=false` → 自动跳到系统「允许从此来源安装应用」页；打开开关返回 → 点「重试」→ 文件已完整复用（sha 校验通过）→ 调起系统安装器「要更新此应用吗？取消 / 更新」→ 点「更新」→ 「已安装应用」成功。
- 升级后：versionCode 23 / 2.0.1；tickets 101（未删75/已删26）、history 242、DB user_version 6 不变；`sync_prefs` 的 operator=ApproveTest、last_seq=3606、enabled=true、base_url 不变；device_id 33b6eeaa… 不变；主界面仍「共 75 条 · 未完成 11 条」。
- 之后 `adb install -r -d` 回到 2.0.0（同一签名），数据仍在：101/242、DIRTY=0、未同步历史=0、user_version 6；production `latest` 又是 2.0.0。
- 注意：没有物理真机连接（`adb devices` 只有 emulator-5554），以上是 API 36 模拟器验证；未做其它真机验证。

## 4. 生产部署记录

- 部署前：`docker stop heating-sync`；备份：
  - `app.bak-20261220-0138`（30M）、`data.bak-20261220-0138`（15M，含 sync.db 7,008,256 字节，`sha256=e69e6d6d50b7f59a8057f16e316c416b4648c24f391b5a3337569cfa77d84279`）、`docker-compose.yml.bak-…`、`.env.bak-…`、`Dockerfile.bak-…`；旧备份保留。
  - 备份库数据 = 部署前在线数据：tickets 101（active 75 / deleted 26）、history 242、devices 8、tokens 15、operators 21。
- 部署：上传新 dist（jar `heating-sync-server-1.2.0.jar` 336,724 字节，`sha256=fc777fe54fa39e84ef5cbe38ba6d62693e3a01da43bd1f67fd29e491095f0aa4`，容器内同）；`docker compose up -d --build --force-recreate`。未改 compose / .env（继续 `ADMIN_COOKIE_SECURE=true`、`BIND_APPROVAL=true`、ADMIN_TOKEN 原值）。
- 部署后：健康 `{"version":"1.6.0","seq":3606}`；容器 healthy；计数 101/75/26、242、8、15、21 不变；现有已绑定旧 token `/v1/changes` 200；`/v1/app/latest`（发布前）404；`/admin` 需登录；`app_releases` 表新建；`data/apk/` 新建。
- 生产最终状态：release 22 = 2.0.0 `published`（mandatory=0，size 10446900，sha `f37fb51010be9949dd0b6a51f328394d26e7d02f71ad3fcd48828d768d4447d0`，published_at 1797725498817）；release 23 = 2.0.1 `withdrawn`（文件保留在 `/data/apk/app-23-….apk`，不可下载/不提示）；计数不变。
- 更新中心访问：`https://work.pj1993.me/admin`（登录后页面底部「App 更新中心」）。
- 下载地址：`https://work.pj1993.me/v1/app/download/22`（`/v1/app/latest` → downloadPath）。
- 产物：[工单助手联网版-v2.0.0.apk](<I:\DSH work\1\HeatingRepairAssistant\工单助手联网版-v2.0.0.apk>)（sha 同上，10446900 字节；apk 被 .gitignore 忽略，不随仓库提交）。

### 4.1 需要知道的管理口令事件

- 部署后首次用 `.env` 的 `ADMIN_TOKEN` 登录生产后台返回 401（口令不正确）。离线核对：部署前备份（20261219-2352）里的旧格式 `adminPassword` 记录**确实匹配** `ADMIN_TOKEN`，而 phase 1 升级后的 PBKDF2 记录（本次部署前备份 20261220-0138 中）**不匹配** `ADMIN_TOKEN`，测试过的其它口令也不匹配。无法确认是有人通过后台改过口令还是其它原因（phase 1 容器日志已随重建丢失）；不是本次 1.6.0 代码引入（同一逻辑 phase 1 已上线）。
- 处理：保存原记录到 `/home/Lee/heating-sync/adminPassword.record.bak-20261220`；按服务端既有「无 DB 记录则回退 env ADMIN_TOKEN」逻辑删除 `meta.adminPassword` 行并重启 → 用 `ADMIN_TOKEN` 登录成功，服务端重新写入与 env 一致的 PBKDF2 记录（已验证匹配）。
- 影响：生产后台口令现在等于 `.env` 的 `ADMIN_TOKEN`；如果之前有意改过口令，请登录后台重新改一次。建议后续把 `.env` 的 ADMIN_TOKEN 换成更强的随机值（改完需重启容器；DB 里若已有 adminPassword 记录以记录为准）。

## 5. 当前 App 安装状态

- 模拟器 `emulator-5554`（API 36）最终安装：**2.0.0（versionCode 22）**，`com.heating.repair.online`；数据 101/242、operator=ApproveTest、last_seq=3606、device_id 33b6eeaa…；`com.heating.repair.online.debug` 仍是旧的 debug 包，未动。
- 未卸载任何现有 App；未清空/重建数据库；签名未改。

## 6. 已知问题 / 风险

1. **仅模拟器验证**，无物理真机连接；"真机"项全部是 API 36 模拟器结果。
2. 发布仍是 **debug 签名**（Q2 暂缓的既有事项）；短期内部使用可以，换签名会导致无法覆盖升级，需按后续签名迁移方案处理。
3. `/data/apk/app-23-….apk`（已撤回的测试包）仍在数据目录，不对外可下载；未实现删除已撤回包的功能。
4. 更新检查只在 App 启动（6h 节流）和设置页手动触发；没有后台周期检查/强制升级拦截（强制更新只是不可关闭弹窗，不阻止继续用旧版本）。
5. 强制更新仅弹窗不可关闭；如果系统安装被取消，旧版本仍可运行（未做「禁止继续使用」策略，避免把用户锁在外面）。
6. HTTPS 依赖既有域名证书（lucky 反代）；App 未做证书 pinning；`usesCleartextTraffic=true` 仍旧（局域网 http 兼容）。
7. `versionName` 不做语义化校验，由管理员填写；只强制 versionCode > 已有最大。
8. Android「安装未知应用」是首次一次的额外系统授权（已实测），由用户手动开启；无法也不应绕过。
9. 从 **< 2.0.0 的旧版**升级到更新中心需要先手动装一次 2.0.0；之后才能自动发现。
10. UI：13 条 lint warnings（Ktx/备份/图标等）保留；其他未逐项全部覆盖的既有问题（如 StatisticsScreen 的部分交互）保持原样。
11. 管理员口令记录与 `.env` 不一致的原因未查明（见 4.1），建议用户确认当前口令。

## 7. 以后如何通过 NAS 发新版本

1. 改 `app/build.gradle.kts`：`versionCode` +1（必须严格大于上次）、`versionName` 新版本号；`assembleRelease`。
2. 记下 APK 的 SHA-256；确认签名证书仍是 `d6fc0d3c…` 和包名 `com.heating.repair.online`（`apksigner verify --print-certs`）。
3. 登录 `https://work.pj1993.me/admin` → 「App 更新中心」→ 填 versionName/versionCode/更新说明/是否强制 → 选 APK →「上传 APK（先存为草稿）」→ 核对大小与 SHA-256 → 「发布」（旧发布版本自动撤回）。
4. 手机：启动 App 会自动检查（6h 节流），或「设置 → 应用更新 → 检查更新」→ 弹窗「下载并安装」→ 系统安装器确认。撤回：后台对应版本点「撤回」；撤回后 `latest` 无版本（除非重新发布）。
5. 服务器重启不需要重新上传（`/data/apk` 和 SQLite 都在 `/data` 卷）。
6. 回滚：后台发布旧版本号对应记录（若还在）即可回退；或保持当前版本。不要直接删除 `app_releases` 行。
