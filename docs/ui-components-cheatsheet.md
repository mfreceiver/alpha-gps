# UI 组件速查（0.3.0 起，给页面迁移批次用；v0.11.0 起为彩带色系）

所有组件在 `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/components/glass/`（包 `com.sasch.cameragps.sharednew.ui.components.glass`），主题 token 在同模块 `ui/theme/`。材质参数与取值依据见 `docs/glass-material-notes.md`；规范来源 `docs/ui-audit-2026-11.md` §3–§4。

## 0. 硬规则

1. **字号只用 `AlphaType` 6 档**（+ Mono），颜色只用 `AlphaTheme.colors` 的角色色。UI 代码里不得出现 `fontSize =`、`MaterialTheme.typography`、`Color.White` / `Color.Black`、`Color(0x`、`.sp`、`letterSpacing`、`lineHeight`，不用 M3 原生控件，不读 M3 颜色别名（token 目录 `ui/theme/` 除外）——`scripts/ui_style_guard.sh` 守卫，见 §6。
2. **不开系统窗口**：不用 `Popup` / `Dialog` / `DropdownMenu` / `ModalBottomSheet` / `AlertDialog` / M3 `TooltipBox` / `Snackbar`。一律用本库页内叠层组件（通过 `GlassBackground` 内置的 `GlassOverlayHost` 渲染）。因此窗口根使用 `GlassBackground { … }`，否则 `GlassPopover`/`GlassMenu`/`GlassSnackbarHost`/`GlassBottomSheet` 不渲染（`CapsuleDialog` 也不例外：没有叠层宿主时只写一条 `MISSING_DIALOG_HOST` 运行日志，不渲染，也不再回退系统 `Dialog`）。
   允许没有顶栏的只有两个**全屏引导**：欢迎页（`SharedWelcomeScreen`）与权限引导（`SharedPermissionContent`）。它们没有 `GlassTopBar`、没有返回键，标题居中（Title + `heading()`），权限页复用窗口背景并把内容限宽 560 dp（`PermissionPage`）——这是有意的形态（引导不该有返回），不是漏用 `GlassPageScaffold`；其它二级页面不得照此省略顶栏。
3. 触控目标 ≥ 48 dp（密集行 ≥ 40 dp）；纯图标必须有 `contentDescription`；行级开关/单选把交互放在整行（`Modifier.toggleable` / `selectable`），控件本身传 `onXxx = null` 只做显示。
4. 不用分隔线；卡片间距 `AlphaDimens.cardGap`，屏边距 `AlphaDimens.screenMargin`。
5. 新文案只追加到 `values/` 与 `values-zh-rCN/` 末尾。

## 1. 文字：`AlphaType`

| 档 | 规格 | 用途 |
|---|---|---|
| `AlphaType.Title` | 22/28 SemiBold | 顶栏标题、页面大标题（唯一的 WCAG"大字"） |
| `AlphaType.Heading` | 18/24 SemiBold | 卡片标题、对话框标题、分组标题 |
| `AlphaType.Body` | 15/22 Normal | 正文、行主文字、对话框正文、输入框文字 |
| `AlphaType.Label` | 15/20 SemiBold | 按钮文字、数值、分段控件、徽章 |
| `AlphaType.Caption` | 13/18 Normal | 次要说明、行副文字、输入框 label、时间 |
| `AlphaType.Tag` | 11/14 SemiBold | InfoTag / 角标 |
| `AlphaType.Mono` | 12/16 Monospace | 日志、许可证全文 |

- letterSpacing 全部 0。`MaterialTheme.typography` 的槽已映射到同 6 档（display*/headline*/titleLarge→Title，titleMedium→Heading，titleSmall/labelLarge→Label，bodyLarge/bodyMedium→Body，bodySmall/labelMedium→Caption，labelSmall→Tag），所以未迁移/第三方组件不会"长回"M3 默认大小——但**新代码不要再写 `MaterialTheme.typography`**。
- 过渡别名 `AlphaTextStyles` 已删除（0.3.0）；旧调用对应关系：topBarTitle→Title、dialogTitle→Heading、dialogBody→Body、button*→Label、statusValue→Label、statusLabel→Caption、tag→Tag。
- 旧 → 新对照：`headlineSmall/titleLarge` → Title；`titleMedium` → Heading；`bodyLarge/bodyMedium` → Body；`labelLarge` → Label；`bodySmall/labelMedium` → Caption；`labelSmall` → Tag；`fontSize = 12.sp, fontFamily = Monospace` → Mono。

## 2. 颜色角色：`AlphaTheme.colors`

| 角色 | 字段 | 用于 | 对比要求 |
|---|---|---|---|
| 主文字 | `textPrimary`（= onSurface） | 标题、正文、数值 | 4.5 |
| 次文字 | `textSecondary`（= onSurfaceVariant） | 说明、标签、未强调图标 | 4.5 |
| 弱文字 | `textMuted`（亮 #686377 / 暗 #B4AEC4，不透明） | 占位符、禁用说明、次要时间戳、Subtle 图标 | 3 |
| 强调 | `accent`（= primary） | 链接、选中、主操作图标 | 4.5 |
| 成功 | `success` | 已连接、已写入 | 4.5 |
| 警告 | `warningText`（文字）/ `warningIcon`（图标/圆点/边条） | 警告 | 4.5 / 3 |
| 危险 | `danger`（= error） | 错误、删除 | 4.5 |
| 照片上 | `onPhoto` / `onPhotoSecondary`(.85) / `onPhotoMuted`(.72) | Viewer 与照片上的文字/图标 | 4.5 / 4.5 / 3 |
| 照片上警示/错误 | `onPhotoWarning`(#FFE08A) / `onPhotoDanger`(#FFDAD6)，亮暗主题同值 | Viewer 与照片上的警示、错误文字与图标（如"仅 RAW"、下载失败提示、Viewer 上 Danger 图标按钮）；Viewer 上**不用** `warningText`/`danger`/`success` | 4.5（文字）/ 3（图标） |
| 强调按钮底 | Primary 按钮的纵向渐变：亮 `#6D42AF → #5533AB` + 白字；暗 `#D7C8FF → #C8B9FF` + `#28164D`（sRGB 插值，`interpolateCapsuleSrgb`） | 只用于 `CapsuleRole.Primary`；链接、选中态、进度用实色 `accent` | 渐变逐点 ≥ 4.5（`PaletteContrastTest`） |
| 蓝牙识别色 | `bluetoothBlue`（亮 #006BC6 / 暗 #73C5FF，在彩带主题的卡片玻璃上 ≥3:1） | **仅**设备页状态卡的蓝牙图标（信号环中心）；是识别色不是状态色，信号强弱由环的颜色/弧长表达 | 3（图标，`PaletteContrastTest.bluetoothBlueIconReadableOnCardGlass`） |

- 面板底色（非文字角色）：`viewerSheet`（#20202B，不透明，亮暗同值）——预览页竖屏详情抽屉的面板底。抽屉不用玻璃/模糊：面板不透明盖住下层，只做遮罩淡入 + 面板 `graphicsLayer` 位移；面板上文字只用 `onPhoto*` 角色，`PaletteContrastTest` 把它与其上的 Viewer 玻璃按钮一起列入 Viewer 底色矩阵。`viewerSheet` 保持不透明。
- 照片专用材质（同样不是文字角色，不进 8 角色，也不作正文状态色）：`viewerBackground`（#000000，Viewer 舞台底）、`thumbnailFrame`（#0E0E10，照片格的不透明衬底）、`thumbnailBadgeStroke`（#FFFFFF，照片格角标描边）；亮暗主题同值，只用于照片网格、缩略图与 Viewer。`PaletteContrastTest` 守 `viewerSheet` / `viewerBackground` 的对比，`WifiBrowserModelTest` 守 `thumbnailFrame` 的不透明度。
- `warning` 只作装饰（亮 #EFAE42 / 暗 #FFD387），不能当文字或图标色；文字用 `warningText`（亮 #794900 / 暗 #FFD387），图标用 `warningIcon`（亮 #915800 / 暗 #FFC369）。
- Container 类颜色（primaryContainer、errorContainer…）不作为文字底色；需要色块用玻璃 tint（`GlassSurface(tint = …)`）。
- 状态 → 颜色统一走 `statusToneColor(tone, colors, forText)` / `statusIconColor(tone, colors)`（`StatusTone { Neutral, Active, Success, Warning, Error, Accent }`）。

## 3. 容器与材质

```kotlin
GlassBackground { /* 窗口根：G0 背景光斑 + 取样源 + 叠层宿主 */ }
GlassCard(modifier, onClick = null, onClickLabel = null, contentPadding, verticalArrangement) { … }         // G1
GlassSurface(modifier, level = GlassLevel.Card, shape = AlphaShapes.card, onClick = null, enabled, onClickLabel,
             contentPadding, contentAlignment, tint = Color.Transparent) { … }
GlassFloatingBar(modifier, level = GlassLevel.Float, shape = AlphaShapes.capsule, contentPadding, horizontalArrangement) { … }
GlassInsetBlock(modifier, contentPadding, contentAlignment) { … }   // 卡片内的平面凹块
Modifier.glass(level, shape, shadow = true, tint = Color.Transparent)  // 自定义形状的玻璃
```

- `GlassLevel`：`Card`(G1) / `Float`(G2) / `Modal`(G3) / `Viewer`(GV)。
- 卡片自身的玻璃按**父级**深度解析：页面上的 `GlassCard` / `GlassSurface` 是顶层玻璃（真实模糊 + 双层阴影）；只有卡片**里面**的玻璃才自动降级为"不模糊的半透明亮片"（`LocalGlassDepth` + 1）。叠层组件始终是顶层玻璃。自定义玻璃要模糊就直接用 `Modifier.glass(…)`，不要放进 `GlassSurface` 的内容里。
- 照片网格不作取样源：`GlassBackground(contentIsBackdropSource = false)`。
- 手工交接外壳只有一处：`WifiConnectionOverlay` 的 `ConnectionCard`（整页内联状态，不是页内叠层，也不经 `GlassOverlayHost`）。它用一个 `matchParentSize` 的空 `GlassSurface(GlassLevel.Modal)` 先画卡片自身的材质（外壳正被场景接管时不画），再给内容 `LocalGlassDepth provides LocalGlassDepth.current + 1`，让卡内的玻璃按「卡片内」深度解析；外壳 key 挂在这个空面上供场景接管（§8）。这是外壳交接的既有写法，不授权其它页面自建深度——需要同样效果先改组件库。

## 4. 组件清单

### 按钮
```kotlin
CapsuleButton(text, onClick, modifier = Modifier, role = CapsuleRole.Primary, size = CapsuleSize.Regular,
              icon: Painter? = null, enabled = true, loading = false, glass = false,
              glassLevel = GlassLevel.Float, maxLines = Int.MAX_VALUE)  // 文字默认折行，不省略
// CapsuleRole { Primary, Secondary, Tonal, Danger, DangerOutlined, GlassPrimary }
// CapsuleSize { Small(32), Regular(48), Medium(52), Large(56), Hero(68) } —— 只定最小高度/圆角/内边距，文字永远 AlphaType.Label
CapsuleButton("下载", onClick, role = CapsuleRole.GlassPrimary, glassLevel = GlassLevel.Viewer) // 照片上（onPhoto 文字）
CapsuleButton("连接", onClick, role = CapsuleRole.Tonal, glass = true)                            // N12 玻璃变体

GlassIconButton(icon: Painter, contentDescription: String?, onClick, modifier = Modifier, enabled = true,
                emphasis = IconEmphasis.Standard, touchTarget = 48.dp, container: GlassLevel? = null, tint = Unspecified,
                tooltipLabel: String? = contentDescription)
// IconEmphasis { Standard, Primary, Subtle, Danger }；长按显示页内 tooltip（不开窗口）
```
- `GlassIconButton` 长按默认显示动作名。若提示还包含操作范围，用 `tooltipLabel` 指定，并通过按钮的 `stateDescription` 向读屏用户提供相同信息。例如预览页只重新下载已保存的 JPG 时，提示为「重新下载 JPG」。
- `CapsuleButton` 的文字默认**折行**（`maxLines = Int.MAX_VALUE`，逐行居中）：窄屏或 200% 字号下按钮随文字长高，不出现省略号；`CapsuleSize` 只定最小高度 / 圆角 / 内边距，折行后仍 ≥ 48 dp 可点。只有明确要求单行或限高的调用方才显式传 `maxLines`（`CapsuleDialog` 横排按钮传 1、竖排折行）。`MotionControlComposeTest.defaultCapsuleGrowsToFitTranslatedLabelAtDoubleScale` 守住 150 dp / 2× 字号下中英文都不截断。

```kotlin
GlassShutterButton(onClick, contentDescription: String /* 必传 */, modifier = Modifier, enabled = true,
                   pressing = false, onPhoto = false, diameter = ShutterButtonSize /* 72dp，最小夹到 48dp */)
```
- 遥控拍摄快门：圆形双环（外环 + 内圆盘）。`enabled = false` 整体变暗且不响应；`pressing = true` 是一次按下尚未结束的抑制态（内圆盘收缩、后续点击被忽略，防连点），语义上两者都读作禁用。
- `onPhoto = true` 用于 R2 取景画面上（`onPhoto` / `onPhotoSecondary` / `onPhotoMuted`）；`false` 用于玻璃页（`accent` / `textMuted`）。只用 `AlphaTheme.colors` 角色，不带文字。
- 用法：R1 `BleShutterScreen`（`enabled = state.canTrigger`、`pressing = Pressing/Releasing`）、R2 `WifiRemoteControlScreen`（`enabled = isControlReady && canCaptureStill`、`pressing = capture == Shooting`）。

### 选择控件（N1–N3、N7）
```kotlin
GlassSwitch(checked, onCheckedChange: ((Boolean) -> Unit)?, modifier = Modifier, enabled = true)          // 52×32 轨道
GlassRadio(selected, onClick: (() -> Unit)?, modifier = Modifier, enabled = true)                         // 20 dp
GlassCheckbox(checked, onCheckedChange: ((Boolean) -> Unit)?, modifier = Modifier, enabled = true, onPhoto = false)
GlassCheckbox(state: ToggleableState, onStateChange: ((ToggleableState) -> Unit)?, modifier, enabled, onPhoto) // 三态
GlassTileAction(icon, contentDescription, onClick, modifier = Modifier)   // 照片格角上的放大镜等 22 dp 小操作
GlassSegmented(options: List<String>, selectedIndex, onSelect: (Int) -> Unit, modifier = Modifier, enabled = true, height = 48.dp)

// 整行可点的设置行
Row(Modifier.fillMaxWidth().heightIn(min = AlphaDimens.rowMinHeight)
        .toggleable(value = on, role = Role.Switch, onValueChange = { on = it })) {
    Text(label, style = AlphaType.Body, color = AlphaTheme.colors.textPrimary, modifier = Modifier.weight(1f))
    GlassSwitch(on, onCheckedChange = null)
}
```

### 输入（N4）
```kotlin
GlassTextField(value, onValueChange, modifier = Modifier, label: String? = null, placeholder: String? = null,
               supportingText: String? = null, isError = false, enabled = true, readOnly = false, singleLine = true,
               keyboardOptions, keyboardActions, visualTransformation, trailing: (@Composable () -> Unit)? = null)
```
- 无障碍：编辑框节点本身带名称（contentDescription = `label`，无 label 时用 `placeholder`）、描述（空值时 placeholder 提示 + 非错误的 supportingText）与错误（`isError` 时 supportingText，缺省"输入无效"）；可见的 label/placeholder/supportingText 不再单独朗读，trailing 保持独立节点。**必须给 `label` 或 `placeholder`**，否则读屏得到无名编辑框。映射见 `glassTextFieldA11y`。

### 顶栏（N5）
```kotlin
val listState = rememberLazyListState()
GlassTopBar(title, modifier = Modifier, subtitle: String? = null,
            navigationIcon = { GlassIconButton(painterResource(Res.drawable.arrow_back_24px), back, onBack) },
            actions = { GlassIconButton(…) },
            collapsedState = rememberTopBarCollapsed(listState),   // 或 rememberTopBarCollapsed(scrollState)；scrolled: Boolean 仍兼容
            windowInsets = WindowInsets.statusBars)
```
页首是透明的大标题（左对齐，Title 22/28，可带 Caption 副标题）。滚动后（v0.13.0 起）标题沿首基线收拢成**居中的标题岛**（一枚 G2 胶囊，Label 字号），返回 / 动作各自成为独立的圆形玻璃按钮，顶缘有一道 `background` 渐隐护边；不再有整宽玻璃条。形变 200 ms，4 / 16 dp 滞回；形变与玻璃只随前景动效策略（`LocalMotionPolicy`），不随背景帧率档位变化（背景降到 12 帧或定格时顶栏照常收拢）；岛的宽度、居中和窄屏两行规则见 `docs/design/motion/README.md` §11。`titleModifier` / `titleOnTextLayout` / `subtitleModifier` 原样透传给标题与副标题（跨页标题飞行用，见 §8）；`scrollEdge = false` 关掉顶缘护边。让列表内容"真的经过"顶栏玻璃需要把顶栏放到内容取样区之外（见 glass-material-notes §5.1），属页面结构改动。

顶栏动作超过两个时改用数据驱动的 `TopBarActions`（v0.14.x）：它最多在栏上留两个圆钮，其余收进行尾的「更多」`GlassMenu`（每项用动作自己的 `contentDescription` 作标签）。`actions = { … }` 槽无法枚举，所以不要靠往里加按钮来实现溢出。
```kotlin
TopBarActions(listOf(TopBarAction(label, painterResource(Res.drawable.refresh_24px)) { refresh() }, …))   // maxVisible = 2
```

二级页面（设置/帮助/关于/许可证/隐私/日志）直接用页面骨架 `GlassPageScaffold`（`ui/components/page/`）：在窗口的 `GlassBackground` 内使用带返回键的 `GlassTopBar` 和 `ScreenContent` 限宽。
```kotlin
GlassPageScaffold(title, onBackClick, modifier = Modifier, actions = { … },
                  scrolled = scrollState.isScrolledUnderTopBar,
                  collapsedState = rememberTopBarCollapsed(listState),   // 或只给 scrolled；两者都可选
                  titleEndpoint = endpoint,
                  snackbar = snackbarState) { padding -> … }
```

### 弹出菜单 / 气泡（N6）
```kotlin
val anchor = rememberGlassAnchor()
GlassIconButton(icon, "更多", onClick = { open = true }, modifier = Modifier.glassAnchor(anchor))
GlassMenu(expanded = open, onDismissRequest = { open = false }, anchor = anchor,
          items = listOf(GlassMenuItem("网格", onClick = { … }, selected = true),
                         GlassMenuItem("删除全部", onClick = { … }, destructive = true)),
          placement = PopoverPlacement.BelowEnd, paneTitle = "视图选项" /* 可选，读屏窗格名 */)
GlassPopover(expanded, onDismissRequest, anchor, modifier, placement = PopoverPlacement.BelowEnd, paneTitle: String? = null) { /* ColumnScope */ }
// GlassMenuItem(label, onClick, icon: Painter? = null, enabled = true, destructive = false, selected: Boolean? = null)
// PopoverPlacement { BelowEnd, BelowStart, AboveEnd, AboveStart }；放不下自动翻转并夹在屏内
```
- 选择用哪种：**即时生效的单选**用 `GlassMenu`（`selected` 打勾，点选即关）；**需要确认或逐项解释**的用 `CapsuleDialog` + `SharedRadioOption` 列表（取消左 / 确认右）；要把**几个显示设置放在一起**调节用 `GlassPopover`（自定义内容，改动即时生效，如照片页的视图选项）。不要拿对话框做即时单选，也不要往菜单项里塞多段说明。
- 焦点（替代 `Popup(focusable = true)`，`GlassOverlayFocus.kt`）：Popover/Menu/`CapsuleDialog`/`GlassBottomSheet` 打开时键盘/方向键焦点移入面板容器（Tab/方向键再到条目）。**modal 叠层仅最顶层可获焦**：底页和被上层模态盖住的下层弹层是同一种层门控（焦点组拒绝进入 + 对读屏隐藏）；Snackbar/tooltip 等非模态叠层在最顶层模态之上时不受影响。关闭**逐层恢复**：关上层回到下层打开它的锚点（或下层打开前焦点路径末端的原按钮/输入框，路径经面板、对话框/底部面板内容、`ScrollbarLazyColumn` 逐级保存；都不可用才落到面板容器），关最后一层回到 `glassAnchor`（锚点不可用则回到打开前底页的焦点项）；菜单条目同帧打开对话框时，对话框关闭后回到菜单的锚点；先关下层也不会丢失返回目标。打开前该层没有焦点（触屏使用）则关闭后不强加焦点。`glassAnchor` 同时登记焦点返回目标，放在打开弹层的按钮上。弹层或页面内的可聚焦列表用 `ScrollbarLazyColumn`（自带焦点层）；调用方自建的 `verticalScroll`/`LazyColumn` 是叠层系统看不到的焦点组，其内条目关闭上层后只回到最近一级（对话框面板容器），见 todo #27。已关闭的弹层（打开后首帧前即关闭）不入栈、不抢焦点。无 `GlassBackground` 时 `CapsuleDialog` 的平台 `Dialog` 回退已退役（无宿主时 `CapsuleDialog` 只记 `MISSING_DIALOG_HOST` 日志、不渲染），没有需要豁免的窗口路径。

### 进度（N8）
```kotlin
GlassProgressCircle(modifier = Modifier, progress: Float? = null /* null = 不确定 */, color = Unspecified,
                    onPhoto = false, size = GlassProgressSize.Medium /* Small 16 / Medium 24 / Large 36 */, strokeWidth = 2.5.dp)
GlassProgressLinear(modifier = Modifier, progress: Float? = null, onPhoto = false)   // 4 dp 胶囊
```

### Snackbar（N9）
```kotlin
val snackbar = rememberGlassSnackbarHostState()
val buttonsTop = remember { WindowTopEdge() }   // 要避开的元素顶边（放置阶段写入，同帧生效）
GlassBackground {
    …页面…
    Column(Modifier.windowTopEdge(buttonsTop)) { …按钮组… }
    GlassSnackbarHost(snackbar, above = buttonsTop, gap = 24.dp)  // 条底钉在该顶边上方 gap，随它逐帧移动
    GlassSnackbarHost(snackbar)                                   // 不锚定：贴底（导航栏上方）
    GlassSnackbarHost(snackbar, bottomPadding = 120.dp)           // 或按固定高度抬升
}
snackbar.show(message, actionLabel = null, onAction = null, duration = GlassSnackbarDuration.Short)
// Short 3 s（带操作 5 s）/ Long 6 s / Indefinite；同文案排队去重；snackbar.dismiss(data) / clear()
snackbar.replace(message, actionLabel = null, onAction = null, duration = GlassSnackbarDuration.Short, dismissLabel = null)
// 立即顶替当前消息（原位换字），等待中的保持顺序
snackbar.replace(message, dismissLabel = "关闭提示", duration = GlassSnackbarDuration.Indefinite)
// dismissLabel = 右端的 ✕，只把条收起（不给动作回调）；常驻状态用 Indefinite + dismissLabel
// actionLabel = 文字动作胶囊，点了先撤条再执行 onAction；两者互斥，dismissLabel 优先
```
文字随外框一起离场：换提示时旧消息带字淡出，关闭时整条带字淡下，不出现空外框；退场中的按钮不可点、不可聚焦，触摸落到后面的页面（v0.14.2）。锚定的条最高只升到所在区域顶部留 160 dp 处，不会升出屏幕。

### 状态（N10、N11、N15–N17）
```kotlin
StatusLine(title, tone, modifier = Modifier, supportingText: String? = null, compact = false)
// compact = 单行 Caption，自带文字色，不合并语义：外层可点击的卡片把这句并进自己的读屏节点
StatusRow(items: List<StatusItem>, modifier = Modifier)
StatusItem(label, value, icon: Painter? = null, tone = StatusTone.Neutral,
           iconTone: StatusTone? = null,   // 只给图标着色（null = 跟随 tone）
           valueTone: StatusTone? = null)  // N11：只给数值着色（null = 跟随 tone；Neutral → textPrimary）
// 例："信号 强"——图标绿、数值保持主文字色：StatusItem("信号", "强", icon, iconTone = StatusTone.Success)
StatusBadge(text, tone, modifier = Modifier, showCheck = tone == StatusTone.Success)   // 只读胶囊徽章
StatusDot(tone, modifier = Modifier)
GlassWarningCard(title, message: String?, modifier = Modifier, tone = StatusTone.Warning,
                 icon: Painter? = null, actionLabel: String? = null, actionModifier = Modifier,
                 onAction: (() -> Unit)? = null, actionRole = CapsuleRole.Tonal)  // 仅 actionLabel 与 onAction 同时提供时显示动作
GlassIconTile(icon, modifier = Modifier, tone = StatusTone.Active, size = 44.dp, contentDescription: String? = null)
RevealValueRow(label, value, revealed, onRevealedChange: (Boolean) -> Unit, modifier = Modifier,
               masked = maskValue(value))   // maskValue("AA:BB:CC:DD:EE:FF", visibleSuffix = 2) == "••:••:••:••:••:FF"
InfoTag(text, modifier = Modifier, style = InfoTagStyle.OnSurface /* OnPhoto */, contentColor = Unspecified, icon = null,
         maxLines = 1)  // OnPhoto 也可显式传 onPhoto 系颜色，如 onPhotoMuted
```

### 对话框 / 面板（N18、N20）
```kotlin
CapsuleDialog(onDismissRequest, title, message, confirm = DialogAction("删除", onDelete), dismiss = DialogAction("取消", onDismiss),
              destructive = true, icon = painterResource(…))
CapsuleDialog(onDismissRequest, confirm, dismiss, title = "…", onClose = { … } /* ✕ 与标题同一行 */,
              anchor = null /* 可选：GlassAnchorState */) { /* 自定义内容 */ }
// anchor：触发按钮先加 Modifier.glassAnchor(anchor)，对话框就从按钮那一侧 0.96 → 1 落位；菜单 / 气泡同理，从触发按钮朝向面板的一边展开。destructive = true 的危险确认仍中心落位。
GlassBottomSheet(visible, onDismissRequest, modifier = Modifier, title: String? = null, opaque: Boolean = false, anchor: GlassAnchorState? = null) { /* ColumnScope */ }
// 下拉超过 35% 高度或快速下滑关闭；点遮罩 / 返回键关闭
```

### 设置页（sharednew `ui/settings/`）
```kotlin
SharedSettingsGroup(title) { /* ColumnScope：组内各行 */ }  // 设置总览的分组：Caption + textSecondary 组标题（heading 语义）+ 一张 GlassCard，无分隔线
SharedSettingsCard(title) { … }                              // 子页里的带 Heading 标题卡片
SharedSettingsNavRow(title, onClick, description = null, value = null)
SharedToggleRow(title, description, checked, onCheckedChange)
SharedRadioOption(label, selected, onClick, description = null, enabled = true)  // 行级 selectable；外层 selectableGroup；enabled=false 置灰不可选
```
- `SharedToggleRow` 的读屏：交互放在整行（`Modifier.toggleable(role = Role.Switch)` 自动合并子节点），读屏把标题、描述、开关各读**一次**；不要再给整行拼接 `contentDescription`（标题和描述会被读两遍）。控件本身仍传 `onCheckedChange = null` 只做显示。
- 页内单选弹层范例：`WifiFormatChooserDialog`（`ui/remote/WifiFormatChooser.kt`，`CapsuleDialog` + `SharedRadioOption` 列表，取消左/确认右，无可选项时确认禁用）。
- 页内下拉范例：运行日志页的日志级别行（`SharedLogViewerScreen.kt` `LogLevelSelector`：`glassAnchor` + `GlassMenu`，`selected` 打勾，行语义 `Role.DropdownList` + `stateDescription`）。

### 未提供
- N14 `GlassFilmstrip`（可选）B0 未做：Viewer 胶片条继续用现有 `ViewerFilmstrip`，迁移 Viewer 的批次如需要再按 audit N14 规格（`GlassFloatingBar(level = Viewer)`、格 40 dp 圆角 8、当前项 2 dp onPhoto 环、其余 alpha .7）实现。

## 5. 旧原生控件 → 新组件

| 旧（M3 / 自写） | 新 |
|---|---|
| `Switch` | `GlassSwitch`（行级 `toggleable` + `onCheckedChange = null`） |
| `RadioButton`、`SharedRadioOption` 里的 RadioButton | `GlassRadio`（行级 `selectable`，外层 `selectableGroup`） |
| `Checkbox`、`TriStateCheckbox`、照片格选择圆点 | `GlassCheckbox`（照片上 `onPhoto = true`） |
| `TextField` / `OutlinedTextField` | `GlassTextField` |
| `TopAppBar` / `CenterAlignedTopAppBar` / 自写顶栏 Row | `GlassTopBar` |
| `DropdownMenu` / `DropdownMenuItem` | `GlassMenu`（或 `GlassPopover` 放自定义内容） |
| `SegmentedButton`、`TabRow`、`FilterChip` 组 | `GlassSegmented` |
| `CircularProgressIndicator` / `LinearProgressIndicator` | `GlassProgressCircle` / `GlassProgressLinear` |
| `Snackbar` / `SnackbarHost` / `Toast` | `GlassSnackbarHost` + `show()` |
| `AlertDialog` / `Dialog` | `CapsuleDialog` |
| `ModalBottomSheet` | `GlassBottomSheet` |
| `Button` / `FilledTonalButton` / `OutlinedButton` / `TextButton` | `CapsuleButton`（role Primary / Tonal / Secondary / DangerOutlined…） |
| `IconButton`、`TooltipBox` | `GlassIconButton`（自带页内 tooltip） |
| `AssistChip` / `Badge` / 自写彩色小标签 | `InfoTag`（信息）/ `StatusBadge`（状态） |
| `Card` / `ElevatedCard` / `Surface` | `GlassCard` / `GlassSurface` |
| 带色底的警告块（errorContainer 底） | `GlassWarningCard` |
| 圆形图标底座 | `GlassIconTile` |
| 自写"显示/隐藏"地址行 | `RevealValueRow` |
| `HorizontalDivider` | 删除（用间距） |

## 6. 样式守卫

- `scripts/ui_style_guard.sh`：扫描 `sharednew/…/ui/`、`app/src/main/java/com/saschl/cameragps/ui/` 与 `app/src/debug` 的 UI 下 `*.kt`（豁免 `sharednew/…/ui/theme/`），并把生产源码树中其它带 `@Composable` 的 Kotlin 文件一并纳入。违规：`fontSize =`、`MaterialTheme.typography`、`Color.White` / `Color.Black`、`Color(0x`、`.sp`、`letterSpacing`、`lineHeight`；M3 原生控件（`Button` / `TextButton` / `AlertDialog` / `Dialog` / `Popup` / `DropdownMenu` / `ModalBottomSheet` / `HorizontalDivider`，`Scaffold` 与 `Role.Button` 除外）；`ui/components/glass/` 之外读取 M3 颜色别名（`colors.*` / `colorScheme.*` 的 `primary` / `onSurface` / `error` / `background` 等）。注释与字符串不计；与动效守卫共用同一个 Kotlin 词法分析器。
- 基线 `docs/ui-style-guard-baseline.txt`（`<违规行数> <路径>`）：不在基线的文件必须 0；基线文件只能下降。**迁移完一个页面后运行 `scripts/ui_style_guard.sh --update-baseline`**（只接受下降）并提交基线变化。`--strict` 要求基线与当前计数一致：修掉的条目要同步下调或移除。`scripts/verify_ui.sh` 顺序运行 `ui_style_guard.sh --strict`、`ui_motion_guard.sh --strict` 与两个自测。
- 扫描必须真实发生：仓库根或任一扫描目录缺失、受管 `*.kt` 为 0 个、grep 出错（如文件不可读）均 rc=2 失败，不当作"无违规"；成功输出报告"扫描了 N 个文件"。
- 自测：`scripts/ui_style_guard_test.sh`。

## 7. 错误呈现层级

| 层级 | 触发场景 | 组件 / 样式 | 说明 |
|---|---|---|---|
| 1. 主动取消 / 拒绝 | 用户主动关闭弹窗、取消授权或拒绝对话框 | 不提示，或仅弱化灰色 `AlphaType.Caption`（`textMuted`） | 不使用 `danger` / 红色，不打断操作 |
| 2. 可自恢复 / 状态说明 | 相机关闭位置联动、弱信号、临时超限等状态提示 | 状态卡 / 行内 `AlphaType.Caption`（Amber `warningText` 或 `statusToneColor(StatusTone.Warning, colors)`） | 可选附带小胶囊引导按钮，不弹框 |
| 3. 需要用户动作 | 缺少权限、蓝牙/定位关闭、配对失效、CDM 超时等需用户处理 | `GlassWarningCard`（`StatusTone.Warning` 或 `StatusTone.Error` + 明确动作按钮） | 给出可执行的下一步（去设置、重试、排障深链）；权限页的「打开应用设置」是出口，用 `Secondary`。受阻工具流程的连接卡或页内警示卡中，该动作负责修复，用 `Primary` |
| 4. 不可恢复 / 需阻断确认 | 删除相机、断开连接、清空选区等高风险或无法自动继续的异常 | `CapsuleDialog`（页内模态，取消左、确认右，危险操作 `destructive = true`） | 不开系统 `AlertDialog` |
| 5. 瞬时结果 | 复制日志、单张下载失败/取消、权限缺失等即时反馈；外链没有可打开的应用 | `GlassSnackbarHost` + `snackbar.show(...)` | 页内底部叠层，live region 播报，不占常规布局；外链打不开只提示一次（`rememberOpenExternalLink`），不记 URL、不重试 |

- **局部播报**：需要读屏用户知道的结果变化只给**变化的那一个节点**加 `semantics { liveRegion = LiveRegionMode.Polite }`（授权结果的 `StatusBadge(modifier = …)`、权限缺失那一句 `Text`），不给整卡 / 整页加，避免重复朗读；结果换了就只播新的那一个（旧的动作按钮随状态消失，不另播报）。

### 跨页规则（同一反馈在各页的呈现）

| 反馈 | 规则 | 保留的差异 |
| --- | --- | --- |
| Wi-Fi 连接失败 | 修复动作用 `Primary`，与它并列的重试用 `Secondary` | 全屏连接卡和页内警示卡各自保留 |
| 蓝牙侧失败 | `danger` 只用于图标或短标题，说明文字用次要文字色；相机暂停了定位的说明用警示文字色 | 设备页持续状态、受阻工具、配对步骤和一次性对话框各用原容器；清单卡的「未配对」「暂停定位」两句与设备页同色 |
| 权限被拒后的入口 | 权限页的「去设置」是出口，用 `Secondary`。受阻工具的修复动作用 `Primary` | 保留 Snackbar 入口与逐项「授予」 |
| 成功 | 持续状态用 `StatusLine`（标题行或行内 `compact`），一次性确认用对勾或 `StatusBadge` | 配对对话框保留居中成功句，连接步骤保留 `StepRing` |
| 进行中 | 整页加载用居中大转圈加一行说明，局部用槽内小转圈，确定进度用线性条 | 入口胶囊用自己的 `loading` 槽 |
| 危险确认 | 会断开连接或丢弃内容的确认框标 `destructive` | 录像属于快门操作，按钮恒为 `Danger`，直接执行 |
| 展开说明 | 200 ms、4 dp，在绘制层位移并淡入，链接热区固定在最终位置 | 含控件的整块内容仍用 `MotionEnter` |
| 状态文字变化 | 120 ms 内上移 4 dp 原位替换 | 只有权限授予徽章瞬时切换 |
| 蓝牙关闭 | 按条件分别呈现提示 | 保留清单的手机蓝牙开关提示、工具的链路前置提示、快门的入口兼容性检查 |
| 忙碌时 Back | 按各自任务处理返回 | 照片下载中与设备连接中各保留原提示，遥控实时流返回时取消连接并离开 |

## 8. 动效助手（v0.12.0 / v0.13.0 起，规格 `docs/design/motion/README.md`）

| 场景 | 用法 |
| --- | --- |
| 页内内容出现 | 在拥有 `when` / `if` 的父组合里调一次 `rememberCompositionSettled()`，把新内容包进 `MotionEnter(settled) { … }`（200 ms、8 dp；页面内路由切换用 `shiftY = MotionTokens.PanelShift` 或 `shiftX = MotionTokens.AnchorShift`）。消失不做动画：直接停止组合。app 侧封装位于 `AlphaPageMotion.kt`，入口为 `rememberHostedPageSettled()` / `HostedPageEnter`；原位替换用 `Modifier.hostedContentReplacement(key)`。 |
| 展开说明文字 | `Modifier.motionTextReveal(settled)`（200 ms、4 dp，仅移动绘制像素并淡入，链接热区在最终位置）。含控件的整块内容用 `MotionEnter`。 |
| 同一位置换内容 | `Box(Modifier.motionReplacement(key)) { 新内容 }`（120 ms、4 dp；旧内容当帧移除；首次组合不起动画，再次变化立即到位）。可中断：动效策略中途变为「不动画」时 `rememberReplacementProgress` 回到 null、旧协程随组合取消，位移当帧归零；恢复后同一个 key 不补播。 |
| 原语可中断性 | 八个原语都遵守同一条契约：策略变为「不动画」→ 当帧到位、不多出第二个实例、焦点不变（`MotionPolicyComposeTest`、`MotionOverlayInterruptionTest`）。原语内部用 `Animatable.animateTo` / 挂起 `animate`，由键控重组与效果取消兜住，不改写；页面代码不得自己调用它们——新的装饰动效只用本表的原语，或带 `animationSpec` 的 `animate*AsState`（规格 `docs/design/motion/README.md` §3）。 |
| 按压 | `Modifier.motionPress(interaction, enabled)`（120 ms，1 ↔ 0.97）。 |
| 选中块 / 滑块 / 高亮移动 | `rememberMotionFloat(target, Pace.Medium, "label")`，只在 `graphicsLayer` / Canvas 里读。 |
| 不确定进度 | `ActivityIndicator(Modifier, active = busy) { modifier, phase -> … }`（不可见或移除动画时不订帧）。 |
| 时长 | `MotionTokens.spec(Pace.Short / Medium / Long, easing = MotionTokens.Regular / Leaving)`，不要写字面量毫秒。 |
| 页面切换 | 导航栈用 app 层 `AlphaNavDisplay(edgeSpec = …)`（`rootEdgeSpec` / `settingsEdgeSpec` / `helpEdgeSpec`，`app/.../ui/nav/AppTransitions.kt`），不要直接用 `NavDisplay`；非导航栈的全屏页面状态（设备清单 ↔ 设备页、设备页 ↔ 照片传输 / 遥控模式 / 蓝牙快门 / Wi-Fi 遥控）统一用 `NavigationSlideBox`（`sharednew/.../ui/components/motion/NavigationSlide.kt`）。**所有完整页面之间的 push / pop 统一播放侧边滑动**（推进 280 ms、弹出 200 ms `Leaving`），由 `navigationSlide` 移动上层、`clipNavigationUnderlay` 逐帧裁剪下层；仅冷启动栈替换（欢迎页 → 清单）与受限/中断状态瞬时切换。 |
| 叠层 | 组件自带进退场，并以触发按钮为枢轴（菜单 / 气泡 0.92 → 1、对话框 0.96 → 1）；进入用 `Regular`、退出用 `Leaving`（面板与遮罩同一进度），点外部 / 返回键 / 选中一项关闭都是同一条退场；不透明高面板用 `GlassBottomSheet(opaque = true, anchor)`。 |
| 跨页同名标题 / 外壳 | 导航回调**之前**采集：有边表时 `host.capture(spec)`，否则 `LocalSceneTransitionHost.current?.captureTitle(key)` / `captureShell(key)`（返回加 `returning = true`；app 层返回用 `captureNavigationTitleOnBack`）。返回的 `CaptureResult` 当场说明失败原因（源不可用走该边声明的回退；叠层阻断或动效关闭立即落位）。目标端：`rememberSceneTitleEndpoint(key, text)` → 标题 `Modifier.sceneTitleEndpoint(endpoint)` 且把 `endpoint?.onTextLayout` 接到同一个 `Text`；外壳 `Modifier.sceneShellEndpoint(key, shape)` + 内容 `sceneShellContent(key)`；正文 `Modifier.sceneBodySettle(key, entering)`；提交后的目的页根部挂 `Modifier.sceneFallbackMotion(key, returning)`（`StateTransitionBox` 自带）。等待期间目标保持隐藏，目标失配或超时走该边声明的回退（`AlphaScene` 的 `phase=fallback`），不补画、不为动画滚动寻找原项；页面里不用 `SharedTransitionLayout` / `sharedElement` / `animateBounds` / `LookaheadScope`。 |
| 顶栏收拢 | `rememberTopBarCollapsed(listState)` / `(scrollState)` 交给 `GlassTopBar(collapsedState = …)`；只拿得到布尔值时仍传 `scrolled`。 |
| 背景暂停 | 常驻页首行 `BackdropPause(BackdropPauseReason.Viewer)`；转场 / 飞行期间 `LocalBackdropClock.current?.lockPhase()`。 |
| 测试 | `mainClock.autoAdvance = false` + `ProvideAlphaMotion(visible = true, platformScale = 1f)`；必测：移除动画同帧到终态、中途移除同帧到终态、不可见无动画、几何不随进度变。「中途移除」用 `createComposeRule(effectContext = durationScale)` 注入的 `MotionDurationScale` 状态翻转倍率并提交后当帧断言——只改 `platformScale` 验证不到真实路径；零倍率与中途归零分别各有用例。 |
