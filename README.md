# 工单助手 · 联网版 (Work Order Recorder — Online)

> **该软件还有离线版**（纯单机、零权限、数据只存手机），请移步：
> <https://github.com/lee31424/workorder-recorder-offline>

联网版 = 离线版的全部功能 + **NAS 多设备同步**（账号、实时共享、字段级冲突合并、断网可用）。应用名：**工单助手联网版**。

- 仓库：`lee31424/workorder-recorder-online`
- 包名：`com.heating.repair.online`（与离线版 `com.heating.repair` 并存，互不覆盖）
- 版本：2.0.1（versionCode 24；23 已被更新中心测试包占用并撤回，故跳过）
- 最低系统：Android 8.0（minSdk 26）
- 权限：仅 `INTERNET`（同步用）；不申请存储 / 通讯录 / 电话权限

> 联网功能状态：**P2 双向同步已接入**（配对、推送、拉取、字段级冲突合并）。服务端代码见 [`server/`](server/)，协议见
> [docs/sync-protocol.md](docs/sync-protocol.md)，决策记录见 [docs/network-decisions.md](docs/network-decisions.md)。

---

## 一、快速开始

```bash
cd HeatingRepairAssistant

# 解析器测试（35 条：23 条解析 + 12 条剪贴板判定）
./gradlew :app:testDebugUnitTest

# 打包
./gradlew :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

Android Studio 直接 `Open` 本目录即可（wrapper、SDK 路径、镜像都已配好）。

依赖走阿里云镜像；Gradle 发行版走腾讯云镜像（`gradle/wrapper/gradle-wrapper.properties`）。

---

## 二、功能

| 功能 | 说明 |
|---|---|
| 微信分享导入 | 微信里「分享」文本到本应用，直接进确认页并自动解析 |
| 回到前台读剪贴板 | 每次回到前台读一次；**内容像报修信息且与上次读取不同**才自动弹确认页 |
| 粘贴导入 | 首屏「＋」→ 粘贴或从剪贴板一键读取 |
| 解析确认 | 逐条列出，字段全部可改，低置信高亮，重复检测 |
| 工单列表 | 搜索 + 状态/小区筛选；页签顺序：**未完成 · 已完成 · 全部 · 更早工单** |
| 状态 | 只有 **未完成 / 已完成**，默认未完成；卡片角标可点开直接改 |
| 联系备注 | 有备注时显示在卡片下方 |
| 上门时间 | 详情页设置「今天/明天/后天 + 时分」，卡片显示「上门：明天 09:00」，列表可按上门时间排序 |
| 处理结果 | 标记完成时必选（温度正常 / 滤网堵塞 / 水力不平衡 / 自定义 + 备注），已完成可再修改 |
| 统计 | 按小区 / 楼栋号 / 日期分组，支持小区多选、楼栋多选、日期区间与状态组合筛选，组内可点进工单详情 |
| 重复工单提醒 | 导入时若电话、地址、故障描述全同，弹窗提示已存在的工单时间，可继续创建或取消 |
| 剪贴板预读 | 纯号码（单个电话/姓名+电话）不再弹窗；内容与上次相同也不重复弹 |
| 详情页 | 全字段编辑、状态切换、拨号、操作历史时间线 |
| 左滑删除（二次确认） | 左滑一次只"上膛"（4 秒内有效），再左滑一次才删除，防止误触 |
| 批量删除 | 长按卡片进入多选，顶栏批量删除 |
| 最近删除 | 恢复 / 永久删除 / 批量删除；保留 14 天后自动清理 |
| 更早工单 | 创建超过 4 个月的工单自动归档，不再出现在「全部」里 |
| 小区名单 | 设置 → 小区名单（二级页），可增删 |
| 陌生小区自动入库 | 解析到名单外小区时自动加入名单 |
| 深色模式 | 设置里三选一：跟随系统 / 浅色 / 深色 |
| CSV 导出 | UTF-8 + BOM，Excel 直接打开 |
| 空字段 | 允许为空（解析失败时先存下来，后续补） |

## 三、NAS 同步

多设备同步协议设计见 [docs/sync-protocol.md](docs/sync-protocol.md)：
服务端游标增量、`baseRev` 冲突判定、字段级三方合并、墓碑删除、幂等推送。
客户端 `rev / deviceId / syncState / deletedAt` 字段已就位，接入时不需要改表结构。

---

## 四、技术栈

| 项 | 版本 |
|---|---|
| Kotlin | 2.2.20 |
| AGP / Gradle | 8.9.3 / 8.11.1 |
| compileSdk / targetSdk / minSdk | 36 / 36 / 26 |
| Compose BOM | 2026.06.01（Material 3） |
| Room | 2.8.5（KSP） |
| Navigation Compose | 2.9.8 |
| DataStore | 1.2.1 |

---

## 五、目录结构

```
app/src/main/java/com/heating/repair/
├─ HeatingApp.kt            Application + 依赖容器 AppGraph
├─ MainActivity.kt          入口；ACTION_SEND 分享文本；主题
├─ model/TicketStatus.kt    状态/来源/历史/主题枚举
├─ data/
│  ├─ entity/               TicketEntity、HistoryEntity（含同步预留字段）
│  ├─ dao/                  TicketDao、HistoryDao
│  ├─ db/                   AppDatabase（v2 + MIGRATION_1_2）
│  ├─ repo/                 TicketRepository：唯一写入口
│  └─ settings/             SettingsRepository（DataStore）、ThemeController
├─ parse/                   规范化 / 分段 / 字段抽取 / 置信度
├─ export/                  CsvExporter、SafIo
└─ ui/
   ├─ list/      列表：搜索、四页签、左滑删除、多选、状态角标菜单
   ├─ imports/   粘贴/分享 → 解析 → 确认 → 保存
   ├─ detail/    全字段编辑 + 状态 + 拨号 + 历史
   ├─ settings/  设置 + 小区名单（二级页）
   └─ trash/     最近删除
```

---

## 六、数据模型

`tickets` 除业务字段外预留给 NAS 同步：`rev`（版本号）、`deviceId`、`syncState`、`deletedAt`（软删除）。

`ticket_history` 记录字段级变更（字段名 + 前后值 + 设备 + 时间）。

数据库版本 **2**：
- `1 → 2`：旧状态「已联系」统一并入「未完成」（`MIGRATION_1_2`）

---

## 七、解析器

流水线：规范化 → 分段 → 字段抽取 → 置信度。

支持：
- 三种地址写法：`18号楼1单元102`、`18号楼604`、`3-1-301室`
- 「层-室」房号：`19-01`
- 手机（允许空格/横线）+ 座机；多个号码进 `phone2`
- 姓名在电话前 / 电话后 / 带「女士」后缀 / 紧贴电话无分隔
- 小区简称与错别字别名：`翰辰府 → 汇成翰辰府`、`龙慧春天 → 龙惠春天`
- 名单外小区按后缀通用识别（小区/家园/花园/家属区/苑/府/城/春天）
- 描述不会被整行丢弃

---

## 八、测试

- `app/src/test/java/com/heating/repair/parse/TicketParserTest.kt` — 23 条解析用例，其中 17 条为现场真实消息（已脱敏）
- `app/src/test/java/com/heating/repair/ui/nav/ClipboardImportTest.kt` — 12 条剪贴板判定用例（格式识别 + 去重）

---

## 九、已知限制

- 同一行塞两户人家的信息只切一条（需人工改）
- 语音转文字 / 方言描述靠人工
- 无电话工单可保存，标低置信
- 更早工单的判定依据是「创建时间 > 4 个月」

## 版本约定

每次需求变更都递增版本号：改 `app/build.gradle.kts` 里的 `versionCode` 与 `versionName`，
「关于」页通过 `BuildConfig.VERSION_NAME` 自动显示，不再手写。

| 版本 | versionCode | 内容 |
|---|---|---|
| 2.0.1 | 24 | 原生交互与返回逻辑优化：键盘优先收起、弹窗/菜单优先关闭、主页面双击返回退出、编辑/新增未保存放弃确认、详情返回列表保留筛选与滚动位置、统一返回入口防重复导航、页面切换轻滑入淡出动画、工单卡片行距收紧 |
| 2.0.0 | 22 | 最终 UI 优化（lint 清零、底部栏/键盘避让、详情草稿旋转保存与未保存返回确认、弹窗滚动、时间选择器保留原值、统计筛选可横滑、主题色角色补全）；NAS App 更新中心（管理员上传/发布/撤回 APK，App 检查/下载/断点续传/SHA-256/签名校验/调系统安装）；服务端 1.6.0 |
| 1.6.2 | 21 | 第三阶段测试补齐与并发修复（未部署）：Room 1→6 真实迁移测试、Repository 事务/并发测试、推送期间本地编辑不再被旧响应标记已同步（条件 markSynced + 基线快照）；pull/冲突合并基于当前本地状态原子执行；服务端 push 整请求 SQLite 事务化、重复历史不再新增变更序列；服务端 1.5.1 |
| 1.6.1 | 20 | 第二阶段同步正确性（未部署，待审查）：远端删除应用服务端墓碑（保留删除时间/来源，不再记成本地删除）、冲突提示；单条推送失败隔离；快照 _baseRev 基线修正连续修改冲突；duplicate 标记同步；历史/拨号历史随工单补推、冲突重试后历史同步 |
| 1.6.0 | 19 | 第一阶段安全与并发：设备绑定改为管理员审批（App 申请密钥只存哈希、审批事务化、换绑吊销旧 token）；后台 Cookie 会话 + CSRF + PBKDF2 + 登录限速 + XSS 全转义 + 安全响应头 + 日志脱敏；SyncGate 单飞；仓库写事务化与写互斥；服务端 1.5.0 |
| 1.5.0 | 18 | 同步离线版 v1.2.0–v1.2.2 全部功能：加号可拖动、搜索跨页签、备注清洗、纯号码不弹窗、重复工单提醒、卡片电话完整、处理结果弹窗、上门时间（今天/明天/后天）与排序、统计模块（统计+明细、小区/楼栋多选、日期区间、状态组合筛选）；CSV 增加处理结果与上门时间；后台工单表增加处理结果与上门时间；数据库 v5→v6；上门时间/处理结果/结果备注纳入多设备同步；修复前台长轮询重复启动占满反向代理 |
| 1.4.2 | 17 | README 与文档脱敏（域名/IP/serverId/口令/账号ID/设备型号改为占位符） |
| 1.4.1 | 16 | 修复删除/恢复未标记同步导致删除不同步；列表与最近删除支持下拉刷新；打开工单前校验服务端是否已删除 |
| 1.4.0 | 15 | 准实时同步（前台长轮询 /v1/wait + 本地改动即时推送）；后台记录并展示操作人的历史设备 |
| 1.3.1 | 14 | 修复已绑定后无法修改操作人：绑定判定要求操作人有值，新增「更换操作人」，输入框加 IME 避让 |
| 1.3.0 | 13 | 取消配对码，改为「操作人」手动绑定；历史记录操作人并随同步推送；后台可解绑设备、修改管理口令 |
| 1.2.4 | 12 | 同步离线版改动：首页默认页签改为「未完成」；忽略 .kotlin 构建产物 |
| 1.2.3 | 11 | 地址只填 IP 时自动补 :18080 端口（修复「failed to connect :80」），地址栏加提示 |
| 1.2.2 | 10 | 联网版改为独立包名 com.heating.repair.online、应用名「工单助手联网版」，可与离线版共存 |
| 1.2.1 | 9 | 接入 NAS 双向同步：配对、增量拉取、批量推送、字段级三方合并、同步设置页 |
| 1.2.0 | 8 | 联网版仓库基线 |
| 1.1.1 | 7 | 仓库更名为 offline；README 增加在线版入口 |
| 1.1.0 | 6 | 正式版：最近删除支持批量删除；回收站 14 天自动清理 |
| 1.0.5 | 5 | 移除开屏页；剪贴板改为每次回前台预读（格式判断 + 与上次比对）；版本号改为自动读取 |
| 1.0.0 | 1 | 首个完整版本：离线工单、微信解析、状态/多选/最近删除/更早工单、深色模式、CSV 导出 |

---

## 相关仓库

| 仓库 | 说明 |
|---|---|
| [workorder-recorder-offline](https://github.com/lee31424/workorder-recorder-offline) | **本仓库**：离线版，Android 单机，数据只存本地 |
| [workorder-recorder-online](https://github.com/lee31424/workorder-recorder-online) | 在线版，多端 / 云端同步 |

## 服务端（NAS 同步）

代码在 [server/](server/)，Kotlin + Ktor + SQLite，Docker 一键部署：

```bash
cd server && echo 'ADMIN_TOKEN=换成你自己的管理口令' > .env && docker compose up -d --build
```

- 管理页：`http://<NAS地址>:18080/admin`（口令登录，Cookie 会话；不再通过 URL 传递口令）
- 后台登录：`POST /admin/login`；正式 NAS（HTTPS）部署需设置 `ADMIN_COOKIE_SECURE=true`；`BIND_APPROVAL=false` 可应急退回旧绑定流程
- 绑定审批：`POST /v1/bind` 带 App 申请密钥 → 202 等待 → 管理员在后台批准 → 同一接口轮询拿到 token
- 接口：`/v1/health` `/v1/bind` `/v1/changes` `/v1/push` `/v1/wait` `/v1/ticket/{id}` `/v1/app/latest` `/v1/app/download/{versionCode}`
- 每日自动导出 JSON 备份到 `data/`，保留 30 份
- 部署与公网反代（lucky + DDNS）见 [server/README.md](server/README.md)

## 联网部署状态（已上线）

| 项 | 值 |
|---|---|
| NAS | `<NAS 局域网 IP>`（fnOS / Debian 12，Docker） |
| 部署目录 | `~/heating-sync`（`app/` 程序、`data/` 数据库与每日导出） |
| 容器 | `heating-sync`，端口 `18080 -> 8080` |
| serverId | `<SERVER_ID>` |
| 局域网地址 | `http://<NAS 局域网 IP>:18080` |
| 公网地址 | `https://sync.example.com`（反代到 `18080`） |
| 管理页 | `http://<NAS 局域网 IP>:18080/admin`（口令登录） |

App 端「设置 → 同步设置」填地址 + **操作人姓名** 提交绑定申请，管理员在后台「待审批绑定申请」点击批准后自动完成绑定（无需配对码）。

## 常见问题：模拟器黑屏 / 缺少 Qt6 DLL

现象：`qemu-system-x86_64.exe - 系统错误`，提示找不到 `Qt6GuiAndroidEmu.dll`、`libandroid-emu-tracing.dll` 等。

原因：模拟器 DLL 位于 `sdk\emulator\lib64`（Qt 在 `lib64\qt\lib`），如果启动上下文没把这几个目录带进 PATH，qemu 子进程就找不到依赖。

处理：

1. 重装模拟器包（修复缺失文件）
   ```bash
   android --sdk="H:\Program Files\android\sdk" sdk install emulator
   ```
   若提示已安装，先把 `sdk\emulator` 移走再装。
2. 把这两个目录加入系统 PATH（已在本机配置）：
   ```
   H:\Program Files\android\sdk\emulator\lib64
   H:\Program Files\android\sdk\emulator\lib64\qt\lib
   ```
3. 不要用 `-no-window` 无头启动，DSH 面板会看不到画面；用 `android_boot` 或正常窗口启动。

面板显示「请求被拒绝（仅限本机可信浏览器）」：请用 `http://127.0.0.1:<端口>` 打开，不要用局域网 IP 或域名访问。

## 公网访问配置（已上线，2026-12-10）

| 域名 | 反代目标 | 用途 |
|---|---|---|
| `sync.example.com` | `http://192.168.1.10:18080` | **工单助手同步服务**（App 填这个） |
| `nas.example.com` | `http://192.168.1.10:3912` | 飞牛 fnOS 面板（保持原样，未改动） |

- 证书：ZeroSSL ACME（DNS-01 / 阿里云），一张证书同时覆盖 `nas.example.com` 与 `sync.example.com`，有效期至 2027-03-10
- DDNS：lucky 动态域名任务使用可用的 IPv6 探测源（`v6.ident.me`、`api6.ipify.org`、`ipv6.icanhazip.com`），`nas` 与 `sync` 两条 AAAA 记录随前缀自动更新
- 验证：`curl https://sync.example.com/v1/health` → `{"status":"ok","serverId":"<SERVER_ID>","version":"1.4.0"}`

## 认证模型：操作人绑定 + 管理员审批（1.6.0 起）

**更早的配对码流程已废弃**。

**绑定流程**：

1. App「设置 → 同步设置」填 NAS 地址
2. 输入**操作人姓名**，点「绑定」
3. App 生成（首次）并保存随机**申请密钥**，把 `操作人 + 机器码(deviceId) + 设备名 + 申请密钥` 上报 `POST /v1/bind`
4. 服务端只保存密钥的 SHA-256，建立待审批申请，返回 202
5. 管理员打开后台「待审批绑定申请」核对后点「批准」；服务端在**一个 SQLite 事务**内创建操作人、更新设备、吊销该设备旧 token、发新 token、更新申请状态
6. App 每 2 秒用同一个接口轮询，拿到 200 token 后自动完成绑定

**安全细节**：

- 已批准 token 只有在 `deviceId + 申请密钥 + 操作人姓名` 全部匹配时才返回；**更换操作人必须重新审批**，审批前旧授权保持有效
- 知道 deviceId 和姓名但不知道密钥的人无法领取 token，也无法覆盖已有申请（返回 409）
- 被拒绝后轮询返回 403，只有用户主动「重新申请」才会重新进入待审批
- 申请密钥保存在 App 私有存储，随应用数据清除/卸载才会更换
- **已绑定设备不受影响**：服务端不改 `tokens`/`devices`/`operators` 结构，升级后原 token 继续可用，不需要重新绑定

**后台（`http://<NAS>:18080/admin` 或 https 域名）**：

- 口令登录（POST 表单）→ 内存会话 Cookie（HttpOnly、SameSite=Strict、12h；HTTPS 部署设 `ADMIN_COOKIE_SECURE=true` 带 Secure）
- 所有 POST 表单带 CSRF 校验；登录失败按实际来源 IP 限速（5 次/10 分钟 → 锁 10 分钟）
- 口令用 PBKDF2-HMAC-SHA256（600,000 次）；历史 `salt:sha256` 记录继续可验证，登录成功后自动升级
- 待审批绑定申请（批准/拒绝）
- 查看工单（状态筛选、搜索、显示已删除）
- 查看已绑定设备（操作人/设备/机器码/最后在线）；解绑设备（同时删除绑定申请）
- 修改管理口令（≥8 位；改后全部会话需重新登录）

**操作历史**：每条历史记录都带「操作人」，详情页历史行显示为 `操作人 · 动作 · 明细`，历史随工单一起同步到服务端。
## App 更新中心（2.0.0 起，服务端 1.6.0）

以后发新版本只需在 NAS 后台操作，手机自动发现并走系统安装程序：

1. 构建新版 APK（**包名不变、签名证书不变、versionCode 严格递增**）。
2. 浏览器打开 `https://<你的域名>/admin` → 登录 → 页面底部「App 更新中心」：
   - 填版本名称（如 `2.0.1`）、`versionCode`（如 `23`）、更新说明；勾选是否强制更新；选 APK 文件上传（先存为草稿）；
   - 核对页面显示的大小与 SHA-256 后点「发布」；系统会自动撤回之前已发布的版本（同一时刻只有一个已发布版本）。
   - 需要下架时对已发布版本点「撤回」，之后 `latest` 返回 404、下载也 404。
   - `versionCode` 必须大于已上传/已发布的最大值；同一 versionCode 的再次上传会被拒绝（不覆盖已有包）。
3. 手机端：
   - App 启动会自动检查（最多 6 小时一次）；「设置 → 应用更新 → 检查更新」可手动检查；
   - 有新版本弹出窗口显示版本号、更新说明、发布时间、大小；强制更新不可关闭；
   - 点「下载并安装」→ 通过 HTTPS 从当前同步地址下载（支持断点续传）→ 校验 SHA-256 → 校验包名/versionCode/签名证书与当前版本一致 → 调用 Android 系统安装程序（仍需用户在系统界面确认）；
   - 下载或校验失败不会影响现有 App 与数据；已下载的部分文件会保留供重试续传；
   - 升级后工单、历史、设备绑定、同步游标都保留（Room 版本未变）。

安全约束：

- 上传 / 发布 / 撤回都在后台登录会话 + CSRF 保护下，未登录或 CSRF 错误一律拒绝；
- `/v1/app/latest`、`/v1/app/download/{code}` 为公开只读，只暴露**已发布**版本，草稿/已撤回不可下载；
- APK 文件保存在 NAS `/data/apk`（随 `/data` 数据卷持久化，容器重启不丢），元数据在 SQLite `app_releases` 表；
- 首次使用更新中心需要先手动安装一次带更新功能的版本（2.0.0 或之后）；之后才能由 NAS 推送升级；
- App 只调用系统安装程序，不绕过系统确认；如系统未允许「安装未知应用」，会跳到设置页，授权后回来再点一次即可。
## 准实时同步（1.4.0 起）

- 前台打开 App 时，客户端长轮询 `/v1/wait?since=<seq>&timeout=25`，服务端一有变更立即唤醒并拉取增量
- 本地建单 / 改单 / 删单会立刻触发一次推送（300ms 防抖），不再等 15 分钟
- 后台/其他设备改完 → 本机通常在 **1–2 秒内**刷新；后台保底 15 分钟周期同步
- 实测：另一台设备推送后，本机 6 秒内自动出现新工单；改成「已完成」后自动从未完成页签消失

## 后台设备历史（1.4.0 起）

后台「已绑定设备」表会区分：

- **当前**：这台设备现在绑定的操作人
- **历史**：该操作人以前用过、后来换绑给别人的设备

同一台手机先后绑到不同操作人时，两个操作人的记录都会保留（`device_history` 表）。

## 1.4.1 修复与新增

- **删除同步修复**：`softDelete` / `restore` 之前没把 `syncState` 置为 `DIRTY`，导致删除永远不会推送；现在删除会立刻同步到其他设备与服务端（实测服务端出现 `deletedAt`）
- **下拉刷新**：工单列表页、最近删除页均支持下拉手动同步（`PullToRefreshBox`）
- **打开前校验**：点开工单详情时向服务端查询该工单状态（`GET /v1/ticket/{id}`），若已被删除则弹出「工单已被删除」，本机同步移入最近删除；停留在详情页时每 3 秒复核一次
