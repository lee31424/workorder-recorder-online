# 原生交互与返回逻辑优化（2.0.1 / versionCode 24）

日期：2026-12-20（基于 `1be1335` 之后；本次未部署 NAS、未发布 APK）
包名 / 签名 / 数据库结构 / API 均未改动；服务端未改动（仍 1.6.0）。

## 版本

- App `versionName`：2.0.0 → **2.0.1**
- App `versionCode`：22 → **24**（跳过 23：`versionCode 23` 已被上一阶段发布到生产更新中心、随后撤回的 `2.0.1` 测试包占用；更新中心要求新上传的 versionCode 严格大于历史最大值，因此本次正式版本用 24，避免下一阶段发布时冲突）
- README 版本行与 changelog 已同步更新。

## 一、返回键 / 返回手势统一

### 1. 统一入口（AppNavHost.kt）

- `handleBack()`：所有二级页面标题栏返回箭头、未保存确认里的「放弃」统一走它。
  - 键盘打开 → 只调用 `keyboardController.hide()`，不返回；
  - 转场中（当前 NavBackStackEntry 不是 RESUMED）不响应；
  - 350ms 内重复调用只生效一次（连点返回箭头不会把下面一页也弹掉）；
  - 否则 `navController.popBackStack()`。
- 用 `remember(navController)` + `rememberUpdatedState` 固定 `handleBack` / `navigateOnce` 的引用，避免每次重组新建 lambda 导致 NavHost 导航图重建或页面重组。
- `navigateOnce(route)`：所有入栈导航（列表→详情/导入/设置/删除/统计、设置→小区/同步、统计→详情、分享/剪贴板→导入）统一防重复（500ms 内重复调用只入栈一次），避免双击卡片/连点按钮产生重复页面。
- 系统返回 / 全面屏返回手势：由 NavHost 自己的返回回调处理（返回一层，与标题栏箭头结果一致）；各页面自己的 BackHandler 负责页面级优先逻辑。

### 2. 键盘优先收起（整个 App）

- `AppNavHost` 在 NavHost 之后注册 `BackHandler(enabled = imeVisible) { keyboardController?.hide() }`：
  - 键盘可见时，系统返回键 / 全面屏边缘返回手势先收起键盘，不返回上一页；键盘收起后下一次返回才执行页面逻辑。
  - 放在 NavHost 之后注册，优先级高于 NavHost 自己的返回回调；页面各自的 BackHandler 在 `imeVisible` 时禁用（`enabled = !imeVisible`）。
- 标题栏返回箭头：`handleBack()` 也先判断 `imeVisible` → 收起键盘并 return；因此「标题栏箭头」与「系统返回 / 返回手势」行为一致（有键盘时都先收键盘）。
- 覆盖页面：列表（搜索框）、详情（编辑字段）、粘贴导入（报修文本）、同步设置（NAS 地址）、小区名单（新增小区输入）等所有有输入框的页面。
- 详情/导入页各自也计算 `imeVisible` 并 `enabled = !imeVisible`，形成双层保险；键盘收起后它们恢复处理。

### 3. 弹窗 / 菜单优先关闭

- 所有 `AlertDialog` / `DatePickerDialog` / `DropdownMenu`（含列表页：更多、排序、小区、楼栋、状态菜单；详情：删除/放弃/处理结果/上门时间；导入：重复工单/放弃；统计：多选/日期；回收站：恢复/永久删除确认；应用更新 UpdateDialog 等）都使用 Compose 的 Dialog/Popup 窗口；系统返回会先交给这些窗口的 `onDismissRequest`，不会触发底层页面的返回或主页面退出逻辑。
- 实测：小区菜单、更多菜单打开时按返回 → 只关闭菜单，页面不变；放弃未保存弹窗打开时按返回 → 只关闭弹窗，仍留在导入页且文本保留；`DropdownMenu` 的 `dismissOnBackPress` 为默认 true。

### 4. 主页面退出（TicketListScreen.kt）

- 新增主页面 `BackHandler(enabled = !imeVisible)`：
  1. 多选状态 → 先退出多选（清空选中），不离开；
  2. 左滑「上膛」状态 → 先取消上膛，不离开；
  3. 否则：2 秒内第二次返回才退出；第一次只弹 Snackbar「**再按一次退出**」，不退出。
- 超过 2 秒后再按 → 重新提示，不会退出（避免隔很久误触）。
- 真正退出：`context.findActivity()?.finish()`；测试可通过可选参数 `onExitConfirmed` 注入（默认 null → finish）。
- 弹窗/菜单打开时先由它们消费返回（见上），不会误触退出。

### 5. 新增 / 编辑工单未保存确认

- **编辑工单（TicketDetailScreen）**：
  - 已有 `editableChanged` 草稿检测（小区/楼栋/单元/房号/业主/电话/电话2/内容/联系备注/维修人 10 个可编辑字段）保留；
  - `requestBack()`：键盘打开 → 先收键盘；有草稿 → 弹「放弃未保存的修改？」（继续编辑 / 放弃）；否则 `onBack()`；
  - 标题栏返回箭头与系统返回 / 返回手势都走 `requestBack()`（`BackHandler(enabled = !imeVisible)`）；
  - 状态、上门时间、处理结果仍是即时生效操作（原有设计，不算草稿）；
  - 保存成功后仍直接返回列表（不弹确认）。
- **新增工单（TicketImportScreen，粘贴报修 / 从微信分享导入）**：
  - 新增 `hasUnsavedChanges = inputText.isNotBlank() || drafts.isNotEmpty()`（只粘贴了文本未解析、或已解析出草稿都算未保存）；
  - 标题栏返回箭头 + 系统返回都走 `requestBack()`：保存中忽略返回；键盘打开 → 先收键盘；有未保存内容 → 弹「放弃未保存的修改？」（继续编辑 / 放弃）；否则 `onBack()`；
  - 重复工单提醒弹窗、保存成功 `onSaved` 路径保持原样；「放弃」不会触发保存。

### 6. 回收站多选（TrashScreen.kt）

- 新增 `BackHandler(enabled = selectionMode)`：多选时系统返回 / 返回手势先退出多选（与标题栏的关闭按钮一致），再按一次才离开页面。

### 7. 详情返回列表状态保留

- 列表的搜索词 / 页签 / 小区 / 楼栋 / 排序保存在 `TicketListViewModel`（作用域为 LIST 这个 NavBackStackEntry，进入详情/导入/设置再返回不销毁）。
- 列表滚动位置由 `LazyColumn` 内部 `rememberLazyListState()`（`rememberSaveable`）随 NavBackStackEntry 的 SaveableState 恢复。
- 实测（见下）：筛选 + 搜索 + 排序后滚动，进详情（编辑、放弃）再返回，顶部仍是同一张工单，搜索框「1」、金色外滩 / 4号楼 / 排序：上门时间 / 找到 15 条 全部保留。

## 二、导航与动效

- 统一层级：列表（根）→ 详情 / 粘贴导入 / 设置 / 最近删除 / 统计；设置 → 小区名单 / 同步设置；统计 → 详情。全部由 AppNavHost 的 NavController 管理，返回统一 pop 一层。
- **页面切换动画**（NavHost 参数，Navigation Compose 2.9.8）：
  - 进入：淡入 220ms + 从右侧 1/12 宽度滑入 220ms；
  - 返回：淡出 160ms + 向右 1/12 宽度滑出 220ms；
  - 退出时轻微向左 1/24 + 淡出；pop 进入时从左侧 1/24 轻微滑入 + 淡入。
  - 短时长、小幅位移，避免夸张动画；预测性返回（Android 15+/16 默认）由系统与 NavHost 共同处理。
- 横向滑动与返回手势：
  - 没有新增任何自定义「左右滑返回」手势；系统边缘返回手势仍由系统拥有；
  - 原有列表页签行横向滚动、工单卡片左滑上膛删除保持原样；未发现与系统返回手势冲突（在 gesture navigation 模式下实测边缘返回正常）。
- 主页面与二级页面标题栏：主页面 `CenterAlignedTopAppBar`（无返回箭头）；二级页面 `TopAppBar` + 返回箭头；所有二级返回箭头都调用同一 `handleBack()` / 页面 `requestBack()`。

## 三、工单卡片行距收紧（TicketListScreen.kt → TicketCard）

- 卡片外层上下间距：5dp → **3dp**（相邻卡片总间距 10dp → 6dp；左滑删除背景同步调整保持对齐）；
- 卡片内边距：14dp → **12dp**；
- 内容/备注/上门时间与上一行之间的 Spacer：6dp → **4dp**（三处）；
- 底部时间/业主/电话行前 Spacer：8dp → **6dp**。
- 未改卡片内文字、状态角标、电话完整显示、左滑/多选/长按等交互。

## 四、文件改动

| 文件 | 改动 |
|---|---|
| `app/src/main/java/com/heating/repair/ui/nav/AppNavHost.kt` | handleBack（键盘优先、转场中不响应、350ms 防重复）、navigateOnce（500ms 防重复）、NavHost 进入/退出/返回动画、全局 `BackHandler(imeVisible)`、各页面 onBack 统一 |
| `app/src/main/java/com/heating/repair/ui/list/TicketListScreen.kt` | 主页面 BackHandler（多选→取消上膛→2 秒双击退出 + Snackbar）、`onExitConfirmed` 测试钩子、`findActivity()`；卡片行距收紧 |
| `app/src/main/java/com/heating/repair/ui/detail/TicketDetailScreen.kt` | `requestBack()`（键盘优先 / 草稿确认）、`BackHandler(enabled = !imeVisible)`、`viewModelOverride` 测试钩子、小区输入框 testTag |
| `app/src/main/java/com/heating/repair/ui/imports/TicketImportScreen.kt` | 未保存检测、`requestBack()`、`BackHandler(enabled = !imeVisible)`、放弃确认弹窗、`viewModelOverride` 测试钩子、报修文本框 testTag |
| `app/src/main/java/com/heating/repair/ui/trash/TrashScreen.kt` | 多选时 BackHandler 先退出多选 |
| `app/build.gradle.kts` | versionCode 24 / versionName 2.0.1 |
| `README.md` | 版本行 + 2.0.1 changelog |
| `app/src/androidTest/.../ui/list/TicketListScreenTest.kt` | 新增 3 个返回测试（双击退出、多选优先、菜单优先） |
| `app/src/androidTest/.../ui/detail/TicketDetailScreenTest.kt`（新） | 详情未保存编辑：系统返回/箭头同一确认框、继续编辑保留、放弃只返回一次 |
| `app/src/androidTest/.../ui/imports/TicketImportBackTest.kt`（新） | 粘贴导入未保存：系统返回/箭头同一确认框、继续编辑保留、放弃不保存、清空后直接返回 |

未改数据库结构 / API / 包名 / 签名 / 服务端；未新增第三方依赖（仅使用已有 Compose UI 测试依赖）。

## 五、自动化测试结果

| 测试 | 结果 |
|---|---|
| App JVM 全量 `:app:testDebugUnitTest` | **130 / 130 通过**（与上一阶段相同：原 114 + 上阶段新增 16；本次交互逻辑主要由 Compose UI 测试覆盖） |
| App instrumented `:app:connectedDebugAndroidTest`（API 36 模拟器） | **23 / 23 通过**（上阶段 18 + 新增 5：列表返回 3 + 详情 1 + 导入 1） |
| `:app:assembleDebug` | 成功（2.0.1-debug / 24） |
| `:app:assembleRelease` | 成功（2.0.1 / 24） |
| `:app:lintDebug` | **0 errors / 13 warnings**（与上一阶段相同，无新增） |

新增 instrumented 测试（均用内存 Room + 注入 ViewModel，不接触真实数据/服务器）：
1. `back_atRoot_firstPressShowsHint_secondPressExits`：第一次系统返回（注入 KEYCODE_BACK）→ Snackbar「再按一次退出」且未退出；2 秒内第二次 → 注入的 `onExitConfirmed` 被调用一次。
2. `back_inSelectionMode_exitsSelectionFirst`：长按卡片进入多选「已选 1 项」→ 返回只退出多选（页面仍在、无退出）→ 再返回才出现退出提示。
3. `back_withDropdownMenuOpen_closesMenuFirst`：打开小区下拉菜单 → 返回只关闭菜单（选项节点消失、仍显示列表与「全部小区」）→ 再返回才出现退出提示。
4. `TicketDetailScreenTest`：无修改时系统返回直接 onBack；修改小区字段后系统返回 → 「放弃未保存的修改？」；「继续编辑」保留内容；标题栏返回箭头 → 同一确认框；「放弃」→ onBack 恰好一次。
5. `TicketImportBackTest`：无输入时返回直接 onBack；输入报修文本后系统返回 → 放弃确认；「继续编辑」保留文本；标题栏返回箭头 → 同一确认框；「放弃」→ onBack 一次且未触发保存；清空输入后返回不再弹确认。
- 测试用 `Instrumentation.sendKeyDownUpSync(KEYCODE_BACK)` 注入真实返回键（走焦点窗口输入链路，弹窗/菜单也能收到）；文本输入后通过 `InputMethodManager.hideSoftInputFromWindow` 收起软键盘再验证（键盘优先由下面的模拟器实测覆盖）。

## 六、模拟器手工验证（emulator-5554 / API 36 / gesture navigation `navigation_mode=2`）

新构建 release 2.0.1（24）本地覆盖安装到原 2.0.0（同签名），数据保留（102 工单 / 249 历史 / user_version 6），未发布/未部署。

1. **主页面退出**：返回一次 → Snackbar「再按一次退出」，仍在前台；等 3 秒再返回 → 再次提示（不退出）；随后两次快速返回（间隔 350ms）→ 回到系统桌面（Launcher 获得焦点）。重新打开 App 正常。
2. **键盘优先**：点搜索框 → `mInputShown=true`；输入 `15` 后按返回 → `mInputShown=false`，仍在列表、搜索词/结果（找到 21 条）保留，没有退出提示；再按返回 → 「再按一次退出」。
3. **菜单优先**：打开小区菜单（全部小区/新苑小区/金色外滩/龙惠春天）→ 返回 → 菜单关闭、仍在列表、小区仍「全部小区」；打开右上「更多」菜单（统计/最近删除/设置）→ 返回 → 菜单关闭、仍在列表。
4. **详情未保存**：筛选（全部/金色外滩/4号楼/排序：上门时间）+ 搜索「1」（找到 15 条）→ 上滑两次，顶部工单「金色外滩 4号楼 703」→ 进入详情 → 修改小区为「金色外滩X」（键盘 `mInputShown=true`）→ 返回：键盘收起、仍在详情、无弹窗；再返回 → 「放弃未保存的修改？」（继续编辑 / 放弃）→「继续编辑」→ 内容仍为「金色外滩X」→ 再返回 → 确认框 →「放弃」→ 回到列表：顶部仍是「金色外滩 4号楼 703」，滚动位置保持；上滑回顶后搜索框仍是「1」，金色外滩 / 4号楼 / 排序：上门时间 / 找到 15 条 全部保留。
5. **新增（粘贴导入）未保存**：FAB → 粘贴报修 → 输入 `123`（键盘显示）→ 返回：键盘收起、仍在本页；再返回 → 确认框 →「继续编辑」→ 文本仍 `123`；标题栏返回箭头 → 同一个确认框 →「放弃」→ 回到列表，搜索/筛选状态保持（搜索框「1」等）。
6. **弹窗优先**：导入页有未保存文本，返回 → 确认框；此时再按返回 → 只关闭确认框，仍在导入页且文本仍是 `9`（键盘已收起）；再次返回 → 确认框 →「放弃」→ 列表状态保留。
7. **回收站多选**：更多 → 最近删除 → 长按一张工单 → 「已选 1 项」；返回 → 退出多选，页面仍为「最近删除」；再返回 → 回到列表（搜索框「1」仍保留）。
8. **设置 / 同步设置 / 应用更新**：更多 → 设置 → 同步设置 → 点 NAS 地址输入框（键盘显示）→ 返回 → 键盘收起、仍在同步设置；点标题栏返回箭头（键盘打开时）→ 同样只收起键盘，仍在同步设置；再点箭头 → 回到设置；返回 → 回到列表（搜索/筛选保持）。设置页「应用更新」显示「当前版本 2.0.1（24）」，点「检查更新」→「当前已是最新版本（2.0.1）」。
9. **全面屏边缘返回手势**（gesture navigation 模式）：设置页从屏幕左边缘右滑 → 返回列表且列表搜索/筛选保持；列表根页面左边缘右滑 → Snackbar「再按一次退出」（未退出）。
10. **动画**：进入详情/导入/设置与返回均正常完成，无重复页面、无白屏/错乱；标题栏返回箭头、系统返回键、边缘返回手势到达同一目标页面。

## 七、遗留 / 说明

1. 本次未部署 NAS、未发布 APK；服务端未改动。App 版本为 2.0.1 / versionCode **24**（跳过 23 的原因见上）；下一阶段发布时请确认更新中心允许该 versionCode（24 > 已存在的最大 23）。
2. 未修改 `1be1335` 及之前提交，新增独立提交。
3. 主页面退出采用「2 秒内再按一次」惯例（首次提示 Snackbar）；如产品希望用其它模式（如 Toast / 底部弹层确认）可再调。
4. 「底部菜单」当前 App 中没有 BottomSheet 类界面（只有底部按钮栏和下拉菜单）；下拉菜单/对话框已按返回优先关闭验证。
5. 保存中（`saving=true`）的导入页会忽略返回键，防止保存流程被中途打断（保存通常很快完成）。
6. 详情页草稿检测只覆盖可编辑文本字段；状态、上门时间、处理结果仍为即时生效（原有设计）。
7. 未新增自定义左右滑返回；系统边缘返回手势优先于页面内横向手势（Android 标准行为）。列表页签横向滚动、工单卡片左滑删除仅在非边缘区域生效，未改动其逻辑。
8. 页面切换动画为短时淡入淡出 + 小幅滑动；未使用共享元素转场（避免大改）。
9. 仅模拟器（API 36）验证，无物理真机连接；未测其他 Android 版本/厂商 ROM 的预测性返回差异。
10. 版本号变更后，`UpdateManager` 会认为本机 24 比生产已发布的 22 更新（显示当前已是最新版本）；生产更新中心仍为 2.0.0/22，未改动。
