# 修复软键盘上方空白带（2.0.4 / versionCode 27）

日期：2026-12-20（基于 `2825789` 之后；只提交代码/测试，未部署 NAS、未发布 APK）

## 问题：截图里键盘上方的白色区域

**是显示 bug（底部栏被键盘盖住、但仍占 Scaffold 内容底部高度的布局问题），不是设计留白。**

复现（模拟器 API 36，粘贴报修页，输入并解析出 1 条草稿 + 软键盘打开）：

- IME 高度 `mImeHeight=820px`，键盘顶边 = 2400 − 820 = **1580px**；
- 底部「保存 1 条工单」栏节点 `[0,2127][1080,2400]`（高 273px ≈ 104dp）实际在键盘下方（被键盘盖住）；
- 但 `Scaffold` 的 `padding` 仍把底部栏高度算进内容区，Column 又叠加了 `.imePadding()`（820px）：
  - 内容区底 = 2400 − 273（bottomBar）− 820（IME）≈ **1307px**；
  - 1307 → 1580 这 **273px ≈ 104dp** 就成了键盘上方的空白带（截图里卡片在「单元/房号」处被截断，下面一整块白）。
- 首页底栏「by Lee0.0」同理：键盘打开时它被键盘遮住，但仍占底部 padding，会在键盘上方留下小空白带。

## 修复（不改业务逻辑，仅布局）

1. **键盘可见时隐藏被盖住的底部栏**：
   - `TicketImportScreen.kt`：`bottomBar` 条件从 `viewModel.drafts.isNotEmpty()` 改为 `!imeVisible && viewModel.drafts.isNotEmpty()`（粘贴报修页底部带文案的「保存 N 条工单」栏在键盘打开时不显示；解析按钮旁的保存图标按钮仍可用，保存逻辑不变）；
   - `TicketListScreen.kt`：底栏 `by Lee0.0` 仅在 `!imeVisible` 时显示（键盘打开时不再占位）。
2. **内容 imePadding 前先消费 Scaffold 已给的 insets**：
   - 两页的 content 都加 `.consumeWindowInsets(padding)`（放在 `.padding(padding)` 之后、`.imePadding()` 之前），避免 Scaffold 的底部系统栏 inset 与 IME padding 重复叠加。
   - `TicketImportScreen`：`Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()...)`
   - `TicketListScreen`：`Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()...)`（内部 LazyColumn 的 `imePadding` 会看到已消费后的 insets）。
3. 版本：App **2.0.4 / versionCode 27**；README 版本行 + changelog 已更新。未改数据库/API/包名/签名/服务端。

## 修复后实测（同状态：粘贴报修页、草稿 1 条、键盘打开）

- `保存 1 条工单` 底部栏节点消失（键盘可见时隐藏）；
- 草稿卡片内容继续延伸到键盘顶边附近（节点到 y≈1517，键盘顶 1580；差值主要是卡片/列表自身底部间距，不再有 104dp 的空白带；截图像素检查：卡片背景到 ~1535，随后是键盘顶边 ~1570）；
- 解析按钮旁的保存图标仍启用/可用；
- 键盘收起（返回一次）→ 底部「保存 1 条工单」栏重新出现；
- 首页搜索框聚焦 + 键盘打开时同上：`by Lee0.0` 不显示，列表内容延伸至键盘顶边，无大块空白。

## 自动化测试

- `TicketImportBackTest.saveIconButton_nextToParse_isDisabledUntilParsed_thenSavesTicket` 增加：
  - 解析出 1 条且软键盘可见（`isImeVisible()`）时：`保存 1 条工单` 底部栏节点数为 0（隐藏）、保存图标按钮仍可用；
  - 用返回键收起键盘后：底部保存栏重新出现；随后点保存图标 → 正常写库并回调 `onSaved`（原断言保持）。
- 结果（最终 2.0.4/27）：
  - `:app:testDebugUnitTest`：**130 / 130 通过**
  - `:app:connectedDebugAndroidTest`（API 36 模拟器）：**25 / 25 通过**
  - `:app:assembleDebug` / `:app:assembleRelease`：成功（release 2.0.4 / 27）
  - `:app:lintDebug`：**0 errors / 13 warnings**
- 备注：在模拟器长时间运行状态下，其中一次全量 instrumented 跑出现过 TicketListScreenTest 的 `waitForIdle`/10s 超时（单个用例偶发、非功能断言）；该测试类单独重跑 7/7 通过、随后全量重跑 25/25 通过。若后续 CI 仍偶发，可考虑把该类的 `waitUntil` 超时调大或拆开跑。

## 说明

- 本次未发布：生产更新中心仍为 2.0.1 / versionCode 24；本地构建/模拟器安装为 2.0.4 / 27（数据仍 102 工单 / 249 历史，未动）。
- 键盘收起后底部栏恢复显示属正常行为；键盘打开时隐藏的是「带文案的底部保存栏」，解析旁的保存图标仍可用。
- 图标按钮在 2.0.3 已加入（`ic_save.xml`，见 [import-save-icon-button.md](import-save-icon-button.md)）。
