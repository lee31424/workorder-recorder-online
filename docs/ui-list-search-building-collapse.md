# 首页 UI 改造：单行搜索框 + 滚动折叠顶部筛选 + 小区/楼栋二级联动

日期：2026-12-20（基于 `8c33fb1` 之后的最新代码；本次未部署 NAS、未发布新 APK，版本仍为 App 2.0.0/22、服务端 1.6.0）
包名 / 签名 / 数据库结构 / API 协议均未改动。

## 一、改动内容

### 1. 搜索框单行
文件：`app/src/main/java/com/heating/repair/ui/list/TicketListScreen.kt`、`TicketListViewModel.kt`

- 提示文字由「搜索小区 / 房号 / 姓名 / 电话 / 描述」改为 **「搜索小区/房号/姓名/电话」**（`TICKET_SEARCH_PLACEHOLDER` 常量，去掉空格和「描述」）。
- `OutlinedTextField`：`singleLine = true`、`maxLines = 1`；placeholder `Text` 再限制 `maxLines = 1`、`softWrap = false`、`overflow = Ellipsis`。输入的文字也是单行横向滚动，不再换行。
- 高度：`heightIn(min = 52.dp)`；Material 3 默认最小高度 56dp，因此默认字体下实测 **56dp**（在 52~56dp 范围内）。大字体时不硬性截断，而是按字体自然增高（见第四节），避免文字被裁切。
- **搜索能力没有减少**：`ticketMatchesQuery` 仍匹配社区/楼栋/单元/房号/姓名/电话/电话2/**报修内容 content**/联系备注/处理人；只是提示词去掉了「描述」。JVM 测试专门覆盖「提示词无描述，但按 content 搜索仍有效」。

### 2. 顶部筛选区随列表滚动折叠
文件：`app/src/main/java/com/heating/repair/ui/list/TicketListScreen.kt`

方案：**统一滚动容器** —— 搜索框、状态页签、小区/楼栋筛选、排序、数量统计（以及同步冲突提示条）整体作为 `LazyColumn` 的第一个 `item(key = "list_header")`；工单卡片是同一个 `LazyColumn` 的 `items`；空状态是列表内的一个 `item`。

- 不再保留「顶部 Column + 独立 LazyColumn」的结构，不存在两个纵向滚动容器，不会滚动冲突。
- 初始：header 完整显示（搜索/页签/小区/楼栋/排序/数量统计）。
- 上滑：header 随列表像素级滚出屏幕（逐渐隐藏），顶端只留下固定的 `CenterAlignedTopAppBar`（「工单助手」）和列表。下滑：header 自然重新出现。
- `PullToRefreshBox` 仍然包住这个 `LazyColumn`，下拉刷新不受影响；空状态也放进列表内，可滚动、可下拉刷新。
- `Scaffold` 仍负责状态栏/底部栏 Insets；`bottomBar` 的 "by Lee0.0" 保留 `navigationBarsPadding()`；`LazyColumn` 加 `imePadding()`（键盘弹出时列表底部可滚到键盘上方）。搜索框在 header 内，获得焦点时键盘正常弹出（实测 `mInputShown=true`，输入后高度不变）。
- 右下角 `DraggableFab` 仍在 `Scaffold.floatingActionButton` 中，不随列表滚动；实测折叠前后 bounds 完全一致（`[933,2132][996,2195]` @1080×2400/420dpi）。
- 筛选状态（搜索词、页签、小区、楼栋、排序）在 `TicketListViewModel` 的 `TicketListFilterState` 中，与滚动位置完全无关；折叠、展开、条目被回收、进入详情再返回都不会丢（`TicketListScreen` 在 NavBackStackEntry 的 ViewModel 中）。

### 3. 小区 → 楼栋二级联动
文件：`TicketListViewModel.kt`、`TicketListScreen.kt`

- 新增 `TicketListUiState.building`（当前生效楼栋，null = 全部楼栋）与 `buildings`（选项）。
- `buildingsOf(all, community)`：只取**当前所选小区**的未删除工单中的 `building`，`trim()` 后去重、忽略空串，按自然数字排序 → 数据变了菜单自动变，不写死楼栋。
- 比较器 `BuildingNameOrder`：连续数字按数值比较（1号楼 < 2号楼 < 3号楼 < 10号楼；全角数字先转半角）；非数字/混合格式（`3`、`3号楼`、`A栋`、`3单元`、`1、2号楼`、`无`、`01号楼`、`１２栋`）按字符顺序稳定排列，不抛异常。
- 楼栋菜单 UI：`BuildingFilter` 与 `CommunityFilter` 同一行、各自 `Modifier.weight(1f)` 等宽，不换行；文字 `maxLines = 1 + Ellipsis`，带下拉箭头；未选择具体小区时 `enabled = false`，菜单不可点（`expanded && enabled`），默认显示「全部楼栋」。
- 选择规则（`TicketListFilterState`，纯 Kotlin 状态持有者）：
  - `setCommunity(value)`：与当前不同才更新，并**把 building 重置为 null**（全部楼栋）；重复点同一小区不重置已选楼栋。
  - `setBuilding(value)`：只有已选具体小区时才生效；未选小区时忽略，避免不同小区的同名楼栋混在一起。
  - 搜索、页签、排序与小区/楼栋互不覆盖。
- 过滤：`(community == null || ticket.community == community) && (building == null || ticket.building.trim() == building)`；空白楼栋在「全部楼栋」时仍显示，不被丢弃；选择具体楼栋时只匹配 trim 后相同的工单。
- 若数据刷新后所选楼栋已不存在，则 `building` 生效值回退为 null（按全部楼栋显示），不会出现永远空列表的筛选。
- 页签 & 搜索逻辑保持原样：搜索仍跨页签（搜索时页签不表示范围），搜索时 `filter` 不生效的既有行为保留；楼栋/小区过滤在搜索时同样生效。
- 列表页其它结构（卡片左滑删除、多选、长按、状态菜单、处理结果弹窗、拖动 FAB、下拉刷新）保持不变。

### 4. 文件清单

| 文件 | 说明 |
|---|---|
| `app/src/main/java/com/heating/repair/ui/list/TicketListViewModel.kt` | 新增 `TicketListCriteria`、`TicketListFilterState`、`buildingsOf`、`BuildingNameOrder`、`filterAndSortTickets`、`ticketMatchesQuery`、`TICKET_SEARCH_PLACEHOLDER`；`TicketListUiState` 增加 `building`/`buildings`；`TicketListViewModel` 改为单 criteria 流 + 纯函数过滤 |
| `app/src/main/java/com/heating/repair/ui/list/TicketListScreen.kt` | header 移入 LazyColumn；单行搜索框；小区+楼栋同一行联动；页签行支持横滑；菜单项/控件 testTag；`viewModelOverride` 参数（默认 null，仅 instrumented 测试注入内存数据库用） |
| `app/src/test/java/com/heating/repair/ui/list/TicketListFilterTest.kt`（新） | 16 个 JVM 单测 |
| `app/src/androidTest/java/com/heating/repair/ui/list/TicketListScreenTest.kt`（新） | 3 个 Compose UI instrumented 测试（内存 Room + 注入 ViewModel） |
| `app/build.gradle.kts`、`gradle/libs.versions.toml` | 仅测试依赖：`androidx.compose.ui:ui-test-junit4`（androidTest）、`ui-test-manifest`（debugImplementation，ComponentActivity 供 Compose 测试宿主）；未引入第三方库，不影响 release |

## 二、自动化测试结果

| 测试 | 结果 |
|---|---|
| App JVM 全量 `:app:testDebugUnitTest` | **130 / 130 通过**（原 114 + 新增 16） |
| App instrumented `:app:connectedDebugAndroidTest`（API 36 模拟器） | **18 / 18 通过**（原 15 + 新增 3 个 Compose UI 测试） |
| `:app:assembleDebug` | 成功 |
| `:app:assembleRelease` | 成功 |
| `:app:lintDebug` | **0 errors / 13 warnings**（与改动前相同，无新增） |

新增 JVM 测试（`TicketListFilterTest`）覆盖：
- 不同小区楼栋列表互不混合；未选小区/无工单小区为空；
- 楼栋自然排序 1、2、3、10（并断言不同于字符串字典序）；混合命名 `A栋/B栋/3单元/1、2号楼/无/01号楼/１２栋` 的顺序与比较器自洽；
- 空楼栋、纯空格不进选项；带空格的 ` 1号楼 ` trim 后去重并能匹配；空白楼栋在「全部楼栋」仍显示；
- 特殊楼栋名称 `A栋 / 无 / 3单元 / 1、2号楼` 均可选且只返回对应工单；
- 切换小区重置楼栋、搜索/页签/排序不受影响；未选小区不能选楼栋；清空小区清空楼栋；重复选同一小区不重置；反复读取条件保持不变；
- 楼栋 × 未完成/已完成/全部/更早工单；
- 楼栋 × 搜索（跨页签、匹配 content）、楼栋 × 上门时间/最近更新排序；
- 不存在的楼栋回退到全部楼栋；
- 搜索提示词 == 「搜索小区/房号/姓名/电话」且不含「描述」；`content` 搜索仍然有效（含内容里带「描述」二字的工单）。

新增 Compose UI 测试（`TicketListScreenTest`，用内存 Room + `viewModelOverride`，不碰真实数据）：
1. `searchField_singleLine_newHint_compactHeight`：新提示词存在、旧「描述」提示不存在；默认字体搜索框高度 56dp（51.5~56.5 断言区间）；输入超长文本后高度不增（不换行）；清空后输入「漏水」按报修内容搜索生效。
2. `listScroll_collapsesHeaderAndRestoresIt_keepingFilterState`：初始四类筛选+计数都显示；上滑后搜索框 bounds.bottom<=0（完全滚出）而标题「工单助手」& FAB 仍显示且 FAB bounds 前后完全相同；下滑后搜索框完全回来；设置页签=全部、小区=测试小区A、楼栋=1号楼、排序=上门时间、搜索=漏水报修后再次上滑/下滑，搜索文字/找到 24 条/小区/楼栋/排序/页签状态全部保留；清空搜索后「全部」页签仍选中。
3. `buildingFilter_dynamicOptions_naturalOrder_filteringAndResetOnCommunitySwitch`：未选小区楼栋禁用；选小区甲后菜单有 1号楼/2号楼/10号楼/A栋/无（无小区乙的 5号楼，` 1号楼 ` 去重成一个）；用菜单项 bounds.top 断言 1<2<10<A栋<无 的自然顺序；选 10号楼只剩该小区该楼栋；切到小区乙楼栋自动变「全部楼栋」且菜单只有乙的楼栋；切回甲再次重置；选「无」「A栋」只显示对应特殊楼栋工单；切回全部小区楼栋禁用并回「全部楼栋」；最后小区甲 + 搜索「甲」得到 7 条（与跨页签搜索/小区过滤组合正确）。

## 三、模拟器手工验证（真实 release 2.0.0 数据，emulator-5554 / API 36）

安装本次新构建的 release APK 覆盖原 2.0.0（同签名、同 versionCode，未清数据：安装后实测 102 工单 / 249 历史 / user_version 6，较 2.0.0 发布时的 101/242 是期间其它设备正常同步新增；未发布/未部署）。

- 初始：搜索框 EditText bounds `[42,300][1038,447]` @420dpi = **56dp** 高；提示文字「搜索小区/房号/姓名/电话」；未完成/已完成/全部/更早工单、全部小区、全部楼栋（禁用）、排序：最近更新、共 75 条 · 未完成 6 条 · 更早 0 条 全部显示。
- 上滑（慢）：搜索框节点消失（完全滚出），只剩标题栏（bounds 不变 `[22,175][932,257]`）、FAB（`[933,2132][996,2195]` 不变）和列表卡片。
- 快速 fling 上滑：无崩溃、标题/FAB 仍在。
- 下滑：搜索框/筛选区完整回来。
- 搜索框点按：`dumpsys input_method` → `mImeWindowVis=3, mInputShown=true`，软键盘弹出，EditText 仍 `[42,300][1038,447]`（56dp）。`input text 15` 后「找到 21 条（搜索范围：全部工单，含更早工单）」；Delete 两次清空后恢复「共 75 条…」，返回键收起键盘（mInputShown=false）。
- 小区联动：打开小区菜单有 新苑小区/金色外滩/龙惠春天；选金色外滩后打开楼栋菜单，动态得到 `全部楼栋 / 3 / 3号楼 / 4 / 4号楼 / 5 / 5号楼 / 6 / 6号楼 / 7号楼 / 8号楼`（按 bounds 顺序自然数字排序，混合命名正常）；选 3号楼后列表只剩 `金色外滩 3号楼 2802`、`金色外滩 3号楼 1503` 等；切换小区到 龙惠春天，楼栋按钮立即显示「全部楼栋」，楼栋菜单变为 `全部楼栋 / 1号楼 / 2号楼 / 4号楼 / 7号楼`（无金色外滩的楼栋）。
- 组合：龙惠春天 + 2号楼 + 已完成 + 上门时间 → 显示「还没有已完成的工单」空状态，header 仍在；输入 15 → 「找到 1 条」显示该小区该楼栋仅有的 `龙惠春天 2号楼 1单元 13-02`（content 含 15）；收起键盘后 swipe；进入该工单详情再返回 → 搜索框仍是「15」、小区「龙惠春天」、楼栋「2号楼」、排序「上门时间」、「找到 1 条」、列表项一致（筛选/搜索状态保留）。
- FAB：进入页面、上滑、快速 fling、下滑、键盘弹出等场景 bounds 始终 `[933,2132][996,2195]`（或键盘弹出时上下移动由 ime 决定；未随列表变化）。
- 大字体：`font_scale=1.3` → 搜索框高 62.5dp（自动增大不裁切，hint 节点完整在框内）；`font_scale=2.0` → 74.3dp，hint 仍完整显示；页签行可横滑（2.0 时「更早工单」部分可见，可横向滑动），小区/楼栋按钮仍在同一行不换行、同高（99px）。之后已恢复 font_scale=1.0。
- 窄屏：`wm density 480`（1080×2400 → 360dp 宽）→ 搜索框 56dp 高，hint 完整在框内；未完成/已完成/全部/更早工单 四 chip 均在屏内；全部小区/全部楼栋 等宽同一行不重叠，排序按钮/计数正常，FAB 仍在右下。之后已 `wm density reset`（420dpi）并恢复。
- 模拟器现安装的是**本次新构建的 release 2.0.0**（versionCode 22；未发布到 NAS）；服务端仍是生产 1.6.0 / latest 2.0.0 (22)，未改动。

## 四、设计取舍 / 已知说明

1. 折叠采用「header 作为 LazyColumn 第一个 item」的单一滚动方案（也是需求建议的选项之一），没有引入 `TopAppBarScrollBehavior` / 新增依赖；标题栏保持固定不隐藏，只有搜索+筛选+统计区域折叠。
2. 大字体下搜索框会高于 56dp（1.3→62.5dp，2.0→74.3dp）：这是为了不把提示/输入文字裁掉；默认字体严格 56dp。若必须在大字体也强制 56dp，需要接受裁字，不采用。
3. 页签行新增横向滚动（原为固定 Row），大字体/窄屏时不会换行或溢出，可横滑选择。
4. 楼栋选项只取当前小区**未删除**工单（含更早工单）的楼栋；空楼栋不出现在菜单中，但「全部楼栋」仍包含这些工单。
5. 已选楼栋若因数据刷新消失，会自动按「全部楼栋」显示；控制器保留原选择，若同名楼栋重新出现会恢复（避免刷新瞬间丢失选择）。
6. 切换小区用「值真的变了」判断是否重置楼栋；重复选择同一小区不会重置已选楼栋。
7. 搜索时页签不选中、点击页签会清空搜索并按该页签过滤，这是改动前已有的交互，保持不变。
8. `TicketListScreen` 新增 `viewModelOverride: TicketListViewModel? = null` 仅供 UI 测试注入内存数据库，默认为 null，生产路径不变。
9. 仅新增 AndroidX Compose UI 测试依赖（`ui-test-junit4` / `ui-test-manifest`）；未引入第三方库；`ui-test-manifest` 只在 debug 变体。
10. 本次**没有**改 App 版本号、服务端版本、数据库 schema、API、NAS、签名；**没有**部署或发布新 APK。
