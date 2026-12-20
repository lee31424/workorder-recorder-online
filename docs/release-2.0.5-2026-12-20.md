# 2.0.5 正式发布记录（2026-12-20）

- 发布提交：`53e76c1`（父提交 `1f5ef94`，未改写历史；版本号 27→28 / 2.0.4→2.0.5，另含一条弹窗返回测试时序稳定）
- 功能提交：`1f5ef94`（2.0.4 键盘空白修复）、`2825789`（2.0.3 保存图标按钮）、`f75569d`（2.0.2 筛选入口同一行）
- App：**2.0.5 / versionCode 28**，包名 `com.heating.repair.online`
- 服务端：**1.6.0**（本次无服务端代码改动，未重新部署服务端）
- 发布方式：管理员登录生产后台 → App 更新中心 → 上传 2.0.5 APK（草稿）→ 核对大小/SHA-256 → 发布（自动撤回旧发布版本 24）
- 本阶段未改数据库结构、API、签名、包名。

## 1. APK 与校验值

| 项 | 值 |
|---|---|
| 文件 | `工单助手联网版-v2.0.5.apk`（项目根目录，gitignore，不随仓库提交） |
| 大小 | 10,463,844 字节 |
| SHA-256 | `035b60ed979b5ef97630c69a9e4dc436684aaece3fb4ce48e3efca7489b00c8c` |
| 包名 / versionCode / versionName | `com.heating.repair.online` / `28` / `2.0.5` |
| 签名证书 DN | `C=US, O=Android, CN=Android Debug`（沿用既有 debug 签名） |
| 签名证书 SHA-256 | `d6fc0d3cacb374514c8c2a9dd7ed862d1e67cf166b7b7d019f4393edb681e0c9`（与 2.0.1 / 2.0.0 / 1.6.0 相同） |
| 下载地址 | `https://work.pj1993.me/v1/app/download/28` |
| 最新版本信息 | `https://work.pj1993.me/v1/app/latest` |
| 管理后台 | `https://work.pj1993.me/admin` → App 更新中心 |

版本说明：按用户发布指令，在 2.0.4/27 基础上版本号再前进一位为 **2.0.5/28**（2.0.2/25、2.0.3/26、2.0.4/27 均只做了本地构建与验证、未发布到生产；本次 2.0.5 一次包含全部改动）。

## 2. 本版本包含的功能改动

1. **2.0.2 首页筛选入口同一行**：`全部小区`、`全部楼栋`、`排序` 三个入口等宽同一行（不换行；窄屏/大字体自动省略「排序：」前缀）；「全选」移到数量行右侧。
2. **2.0.3 粘贴报修页保存图标按钮**：「解析」按钮右侧新增 Material save 图标按钮（`ic_save.xml`，无障碍描述「保存工单」），解析出已勾选草稿后启用，与底部「保存 N 条工单」共用同一保存逻辑。
3. **2.0.4 软键盘上方空白带修复**：键盘可见时隐藏被遮挡的底部栏（粘贴报修页底部保存栏、首页「by Lee0.0」底栏），内容在 `imePadding()` 前先 `consumeWindowInsets(padding)`，消除 273px≈104dp 的空白带。
4. 测试稳定性：弹窗返回测试在菜单关闭后等待 400ms 再发下一次返回；此前两处测试已改为等软键盘真正弹出后再按返回。

## 3. 生产更新中心状态（发布后）

`app_releases`（NAS `/home/Lee/heating-sync/data/sync.db`）关键行：

| versionCode | versionName | status | 大小 / SHA-256 | 说明 |
|---|---|---|---|---|
| 24 | 2.0.1 | withdrawn（发布 28 时自动撤回，withdrawn_at=1797782079684） | 10,463,284 / `77395b14…2528e` | 文件保留 `/data/apk/app-24-77395b147363.apk`，不可下载 |
| **28** | **2.0.5** | **published**，mandatory=false | **10,463,844 / `035b60ed…00c8c`** | `app-28-035b60ed979b.apk`，uploaded_at 1797782071959，published_at 1797782079684 |

- 草稿阶段：`/v1/app/latest` 仍返回 24（2.0.1）；`/v1/app/download/28` 返回 404；后台显示 28「草稿（未发布）」、大小 10463844、SHA-256 与本地一致。
- 发布后：`/v1/app/latest` 返回 versionCode **28** / versionName **2.0.5** / sha256 `035b60ed979b5ef97630c69a9e4dc436684aaece3fb4ce48e3efca7489b00c8c` / size 10463844 / mandatory=false / publishedAt 1797782079684 / downloadPath `/v1/app/download/28`；notes 为 2.0.5 更新说明（包含三项改动）。
- `/v1/app/download/28`：HTTPS 下载完整包 200，大小 10,463,844，SHA-256 与本地/最新接口一致；`Range: bytes=100000-199999` 返回 206、100000 字节且内容与完整包对应区间一致（支持断点续传）。
- `/v1/app/download/24`：404（旧发布已自动撤回；文件仍在 NAS，后台可重新发布 24 回滚）。
- 后台页面：已发布版本显示 2.0.5（code 28），24 状态为「已撤回」。
- NAS 文件 `/home/Lee/heating-sync/data/apk/app-28-035b60ed979b.apk` SHA-256 与本地一致（035b60ed…00c8c）。
- 服务端健康：`GET /v1/health` → `{"status":"ok","serverId":"nas-e006717f","version":"1.6.0","seq":3632}`；容器 `heating-sync` Up 22 hours (healthy)。

## 4. 数据核对（发布前后一致，未清库）

| 数据 | 发布前 | 发布后 |
|---|---|---|
| 工单 | 102 | 102 |
| 历史 | 249 | 249 |
| 设备 | 8 | 8 |
| Token | 15 | 15 |
| 操作人 | 21 | 21 |

本次只新增 `app_releases` 行（28）与 `/data/apk/app-28-*.apk` 文件，并将 24 标为 withdrawn；未迁移/重建数据库，未改服务端代码，未重新部署容器。

## 5. 端到端升级验证（生产更新中心，API 36 模拟器 emulator-5554）

1. 模拟器先 `adb install -r -d 工单助手联网版-v2.0.1.apk` 降级到 **2.0.1 / 24**（原 2.0.4/27 本地包 → 2.0.1/24）；数据仍 102 工单 / 249 历史，`operator=ApproveTest`、`last_seq=3632`、base_url、enabled=true、device_id `33b6eeaa-5cf4-4376-baa8-c6410a27e23a` 保持。
2. 打开 2.0.1 → 更多 → 设置 → 应用更新 → 检查更新 → 弹窗显示：
   - 「发现新版本 v2.0.5」/「当前版本 2.0.1 · 新版本 28」/「发布时间 2026-12-20 23:54 · 大小 9.98 MB」/ 2.0.5 更新说明（含三项改动）/「可稍后更新，不影响当前使用；升级不会影响本机工单与同步设置。」/ 稍后 / 下载并安装。
3. 点「下载并安装」→ 下载完成 → SHA-256、签名证书/包名/versionCode 校验通过 → 调起系统安装程序 → 「工单助手联网版：要更新此应用吗？取消 / 更新」。
4. 点「更新」→ 系统安装成功（「已安装应用。完成 / 打开」）→ 应用文件更新为 versionCode 28 / versionName 2.0.5。
5. 点「打开」→ 主界面正常：搜索提示「搜索小区/房号/姓名/电话」、**三个筛选入口同一行**（全部小区 `[112,656][241,702]`、全部楼栋 `[450,656][579,702]`、排序：最近更新 `[738,656][964,702]`，top 均为 656）、共 75 条 · 未完成 6 条 · 更早 0 条、工单助手。
6. 升级后数据：tickets 102、history 249、user_version 6；sync_prefs 中 operator=ApproveTest、last_seq=3632、enabled=true、base_url=`https://work.pj1993.me`；device_id 不变；已下载更新包 `/data/data/com.heating.repair.online/files/updates/update-28.apk` 10,463,844 字节。
7. 打开「导入报修」页：「解析」`[471,705][545,758]` 右侧仍是保存图标按钮（contentDescription=「保存工单」，bounds `[661,700][724,763]`）。
8. 2.0.5 设置 → 应用更新：显示「当前版本 2.0.5（28）」→ 检查更新 →「当前已是最新版本（2.0.5）」；关于显示「工单助手 2.0.5」。
9. 升级后返回列表正常；本地模拟器当前为 2.0.5 / 28（即生产发布包）。

## 6. 本次质量基线（代码提交 `53e76c1`，发布前已执行）

- App JVM 全量：**130 / 130 通过**
- App instrumented（API 36 模拟器）：**25 / 25 通过**（含 2.0.2 同一行布局测试、2.0.3 保存图标按钮测试；2.0.4 的键盘显隐断言在保存测试中）
- `assembleDebug` / `assembleRelease`：成功（release 重新构建用于发布：2.0.5 / 28）
- `lintDebug`：**0 errors / 13 warnings**
- 备注：发布前曾出现个别 TicketListScreenTest 偶发超时（模拟器长跑时序波动），单独重跑 7/7 通过、全量重跑 25/25 通过；并在 `back_withDropdownMenuOpen_closesMenuFirst` 增加菜单关闭后的 400ms 等待以稳定时序（提交 `53e76c1`，仅测试代码，不改功能）。
- 各功能阶段的手工验证详见：[ui-filter-single-row.md](ui-filter-single-row.md)、[import-save-icon-button.md](import-save-icon-button.md)、[ime-white-gap-fix.md](ime-white-gap-fix.md)。

## 7. 回滚 / 后续

- 如需回滚到 2.0.1：登录后台对 release 24 点击「发布」即可（24 文件仍在 `/data/apk`，记录为 withdrawn；发布 24 会自动撤回 28）。2.0.5 用户不会被强制降级（App 只认为更高 versionCode 是新版）；如需用户降级需手动安装旧包。也可对 28 点「撤回」，此时 latest 404（无发布版本）。
- 旧客户端：< 2.0.0 没有更新中心，仍需手动安装一次 2.0.5；2.0.0 及 2.0.1 会通过更新中心发现 28（普通更新，可稍后）。
- 未发布新的服务端版本；下次如改服务端需按既有部署流程备份后再部署。
- 本次未创建新的 NAS 数据备份（只通过后台新增 release 28 并发布）；上一阶段备份仍在 `/home/Lee/heating-sync/`。
- 仅模拟器验证，无物理真机；签名仍为 debug 签名（既有事项，后续上架前处理）。
- 已撤回的历史文件 `app-22-*`、`app-23-*`、`app-24-*` 仍保留在 `/data/apk`（不对外可下载），未做删除功能。
