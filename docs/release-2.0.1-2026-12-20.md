# 2.0.1 正式发布记录（2026-12-20）

- 代码提交：`fa3744b`（父提交 `1be1335`，未改写历史）
- App：**2.0.1 / versionCode 24**，包名 `com.heating.repair.online`
- 服务端：**1.6.0**（本次无服务端代码改动，未重新部署服务端）
- 发布方式：管理员登录生产后台 → App 更新中心 → 上传 2.0.1 APK（草稿）→ 发布（自动撤回旧发布版本）
- 本阶段未改数据库结构、API、签名、包名。

## 1. APK 与校验值

| 项 | 值 |
|---|---|
| 文件 | `工单助手联网版-v2.0.1.apk`（项目根目录，gitignore，不随仓库提交） |
| 大小 | 10,463,284 字节 |
| SHA-256 | `77395b147363ccbc41271cfbd2ddafe1484d16000117f1ff41bc0b0fd9d2528e` |
| 包名 / versionCode / versionName | `com.heating.repair.online` / `24` / `2.0.1` |
| 签名证书 DN | `C=US, O=Android, CN=Android Debug`（沿用既有 debug 签名） |
| 签名证书 SHA-256 | `d6fc0d3cacb374514c8c2a9dd7ed862d1e67cf166b7b7d019f4393edb681e0c9`（与 2.0.0 / 1.6.0 相同） |
| 下载地址 | `https://work.pj1993.me/v1/app/download/24` |
| 最新版本信息 | `https://work.pj1993.me/v1/app/latest` |
| 管理后台 | `https://work.pj1993.me/admin` → App 更新中心 |

说明：`versionCode 23` 已被上一阶段发布后又撤回的 `2.0.1` 测试包占用；更新中心要求新上传 versionCode 严格大于历史最大值，因此正式版用 24（versionName 仍按 +1 为 2.0.1）。

## 2. 生产更新中心状态（发布后）

`app_releases`（NAS `/home/Lee/heating-sync/data/sync.db`）：

| versionCode | versionName | status | 说明 |
|---|---|---|---|
| 22 | 2.0.0 | withdrawn（发布 24 时自动撤回） | 文件保留 `/data/apk/app-22-f37fb51010be.apk` |
| 23 | 2.0.1（测试包） | withdrawn（上一阶段已撤回） | 文件保留，不可下载 |
| **24** | **2.0.1** | **published**，mandatory=false | `app-24-77395b147363.apk`，10,463,284 字节，sha256 `77395b14…2528e`，published_at `1797778352614` |

- `/v1/app/latest` 返回 versionCode 24 / versionName 2.0.1 / sha256 与本地 APK 一致 / size 10463284 / publishedAt / downloadPath `/v1/app/download/24`；不泄露服务器文件名。
- NAS 数据文件 `app-24-77395b147363.apk` SHA-256 与本地 APK 一致；HTTPS 下载完整包 SHA-256 一致；`Range: bytes=100000-199999` 返回 206 且字节正确（支持断点续传）。
- 上传/发布走管理员 Cookie 会话 + CSRF；未登录上传被拒、CSRF 错误 403；草稿阶段 latest 仍为旧版本；草稿不可下载；发布后切换为 24。
- 服务端健康：`{"status":"ok","serverId":"nas-e006717f","version":"1.6.0","seq":3632}`；容器 `Up 21 hours (healthy)`。
- 管理员口令记录仍匹配 `.env` 的 ADMIN_TOKEN（上一阶段事件后已重置一致）；本次未改口令。

## 3. 数据核对（发布前后一致，未清库）

| 数据 | 发布前 | 发布后 |
|---|---|---|
| 工单 | 102 | 102 |
| 历史 | 249 | 249 |
| 设备 | 8 | 8 |
| Token | 15 | 15 |
| 操作人 | 21 | 21 |

本次只新增 `app_releases` 行与 `/data/apk` 文件（通过更新中心接口），未迁移/重建数据库，未改服务端代码，未重新部署容器。

## 4. 端到端升级验证（生产更新中心，API 36 模拟器 emulator-5554）

1. 模拟器先用旧包 `工单助手联网版-v2.0.0.apk`（2.0.0 / 22，sha `f37fb510…`）`adb install -r -d` 降级；数据仍 102 工单 / 249 历史 / user_version 6，`operator=ApproveTest`、`last_seq=3632`、base_url、device_id `33b6eeaa-5cf4-4376-baa8-c6410a27e23a` 保持。
2. 打开 2.0.0 → 更多 → 设置 → 应用更新 → 检查更新 → 弹窗显示：
   - 「发现新版本 v2.0.1」/「当前版本 2.0.0 · 新版本 24」/「发布时间 2026-12-20 22:52 · 大小 9.98 MB」/ 更新说明 / 「可稍后更新，不影响当前使用；升级不会影响本机工单与同步设置。」/ 稍后 / 下载并安装。
3. 点「下载并安装」→ 下载完成 → SHA-256 校验 → 签名证书/包名/versionCode 校验通过 → 调起系统安装程序（`PackageInstallerActivity`）→ 「工单助手联网版：要更新此应用吗？取消 / 更新」。
4. 点「更新」→ 系统安装成功（InstallSuccess「已安装应用。完成 / 打开」）→ 应用文件更新为 versionCode 24 / versionName 2.0.1。
5. 点「打开」→ 主界面正常：「搜索小区/房号/姓名/电话」（新 UI）、共 75 条 · 未完成 6 条 · 更早 0 条、工单助手。
6. 升级后数据：tickets 102、history 249、user_version 6；`sync_prefs` 中 operator=ApproveTest、last_seq=3632、enabled=true、base_url=`https://work.pj1993.me`；device_id 不变；已下载更新包 `/data/data/com.heating.repair.online/files/updates/update-24.apk` 10,463,284 字节。
7. 2.0.1 设置 → 应用更新：显示「当前版本 2.0.1（24）」→ 检查更新 →「当前已是最新版本（2.0.1）」。
8. 升级后重启 App、主界面/设置均正常；列表滚动位置/筛选等为进程内状态，本次重启后恢复默认（正常行为）。

## 5. 本次质量基线（代码提交 `fa3744b`，发布前已执行）

- App JVM 全量：**130 / 130 通过**
- App instrumented（API 36 模拟器）：**23 / 23 通过**（含 5 个新增返回交互测试）
- `assembleDebug` / `assembleRelease`：成功（release 重新构建用于发布：2.0.1 / 24）
- `lintDebug`：**0 errors / 13 warnings**
- 模拟器手工专项：返回键/边缘返回手势、键盘优先收起、菜单/弹窗优先关闭、主页面双击返回退出、详情与导入未保存确认、进详情返回后筛选/搜索/滚动保持、回收站多选退出、设置/同步设置/应用更新、页面动画。
- 详见 [native-interaction-back-navigation.md](native-interaction-back-navigation.md) 与 [ui-list-search-building-collapse.md](ui-list-search-building-collapse.md)。

## 6. 回滚 / 后续

- 如需回滚到 2.0.0：登录后台对 release 22 点击「发布」即可（22 文件仍在 `/data/apk`，记录为 withdrawn；发布 22 会自动撤回 24）。2.0.1 用户不会被强制降级（App 只认为更高 versionCode 是新版）；如需用户降级需手动安装旧包。也可对 24 点「撤回」，此时 latest 404（无发布版本）。
- 旧客户端：< 2.0.0 没有更新中心，仍需手动安装一次 2.0.1；2.0.0 及 2.0.1 会通过更新中心发现 24（普通更新，可稍后）。
- 未发布新的服务端版本；下次如改服务端需按既有部署流程备份后再部署。
- 本次未创建新的 NAS 数据备份（只通过后台新增 release 24 并发布）；上一阶段备份仍在 `/home/Lee/heating-sync/`。
- 仅模拟器验证，无物理真机；签名仍为 debug 签名（既有事项，后续上架前处理）。
- 已撤回的历史文件 `app-22-*.apk`、`app-23-*.apk` 仍保留在 `/data/apk`（不对外可下载），未做删除功能。
