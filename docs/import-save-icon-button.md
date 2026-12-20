# 粘贴报修页新增保存图标按钮（2.0.3 / versionCode 26）

日期：2026-12-20（基于 `f75569d` 之后；本次只提交代码与测试，未部署 NAS、未发布 APK）

## 改动

- 新增矢量图标资源 `app/src/main/res/drawable/ic_save.xml`（Material Icons「save」24dp，软盘保存图标；由 `Icon` 着色）。
- `TicketImportScreen.kt`（粘贴报修 / 从微信分享导入页面）：
  - 在「解析」按钮**右侧**新增一个 `OutlinedIconButton`，里面是保存图标（`painterResource(R.drawable.ic_save)`，`contentDescription = "保存工单"`，`testTag("import_save_button")`）；
  - 可用条件与底部「保存 N 条工单」按钮一致：`selectedCount > 0 && !viewModel.saving`（解析出草稿并已勾选后才可用；没有草稿/解析中/保存中禁用）；初始进入页面时禁用（灰色）；
  - 与底部保存按钮**共用同一 `saveSelected` 逻辑**：`viewModel.save { 提示「已保存」; onSaved() }`（重复工单确认、保存中禁用、保存后返回列表等既有行为不变）；
  - 原「解析」按钮增加 `testTag("import_parse_button")`；原底部「保存 N 条工单」按钮保留不变（同样走 `saveSelected`）。
- 版本：App **2.0.3 / versionCode 26**（README 版本行 + changelog 已更新）。生产更新中心仍为 2.0.1 / 24，本次未发布。
- 未改数据库结构 / API / 包名 / 签名 / 服务端。

## 自动化测试

- `TicketImportBackTest` 新增 `saveIconButton_nextToParse_isDisabledUntilParsed_thenSavesTicket`（instrumented，内存 Room + 注入 ViewModel）：
  - 初始：保存图标按钮存在（`contentDescription = "保存工单"`）、位于「解析」按钮右侧且与解析按钮同一行（顶边差 ≤2px）、禁用；
  - 输入报修文本但未解析：仍禁用；
  - 点「解析」→ 解析出 1 条草稿后：按钮启用；
  - 点保存图标按钮 → 与底部保存同一逻辑：`onSaved` 被调用 1 次，数据库写入 1 条工单（community=长空小区、room=301）。
- 结果（最终 `2.0.3/26` 代码）：
  - `:app:testDebugUnitTest`：**130 / 130 通过**
  - `:app:connectedDebugAndroidTest`（API 36 模拟器）：**25 / 25 通过**（上阶段 24 + 新增 1）
  - `:app:assembleDebug` / `:app:assembleRelease`：成功（release 2.0.3 / 26）
  - `:app:lintDebug`：**0 errors / 13 warnings**

## 模拟器手工验证（emulator-5554 / API 36）

新构建 2.0.3/26 本地覆盖安装（数据仍 102 工单 / 249 历史；未发布）：

- 打开右下角「导入报修」→ 粘贴报修页：
  - 「从剪贴板粘贴」按钮 `[42,669][387,795]`、解析按钮 `[408,669][608,795]`、保存图标按钮 `[630,669][756,795]`（48dp 方形、与解析按钮同一行、紧挨在解析右侧）；
  - 保存按钮初始 `clickable=true, enabled=false`（无草稿时禁用），内部图标 contentDescription=「保存工单」；
  - 返回后正常回到列表（搜索/筛选/数据不变）。
- 解析后启用与点击保存的行为由上面的 instrumented 测试覆盖（真实解析样例「长空小区 3-1-301室，小卧室暖气不通，上暖下冰，19992659801」→ 解析 1 条 → 启用 → 点击保存 → 写库 1 条 + onSaved）。
- 未在模拟器生产数据上实际点保存，避免向生产数据新增测试工单；保存链路用内存数据库的 instrumented 测试验证。

## 说明

- 图标为项目内 vector drawable（不新增依赖；当前只依赖 material-icons-core，其中无 Save 图标）。
- 按钮为图标按钮，可访问性描述为「保存工单」；底部原有带文案的保存按钮保留。
- 本次未发布：生产更新中心仍为 2.0.1 / versionCode 24；本地产物为 2.0.3 / 26（待后续发布指令）。
