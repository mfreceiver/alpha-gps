# AlphaGPS 前端设计 / 动效 / 交互评审（2026-12 · MiniMax M4）

- 范围：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/`（下称 `SN/ui/`，102 个 kt / 24119 行）与 `app/src/main/java/com/saschl/cameragps/ui/`（下称 `APP/ui/`，43 个 kt / 7010 行），只评 Compose UI/UX；BLE / Wi-Fi / 业务逻辑仅在其影响界面状态与反馈时提及。
- 方法：只读评审。机械采集（页面与导航清单、守卫扫描、领域摘要、动效清单、令牌统计、测试覆盖图）派给 7 个 GLM 子代理（`zhipu/glm-5.3-flash` ×4、`zhipu/glm-5.4` ×3，见 §9）；核心令牌、动效原语、导航、叠层宿主、顶栏、背景、玻璃容器、按钮、对话框与 8 个代表页面由我亲自读原文。**未运行 gradle、未启动模拟器、无截图**：所有「视觉是否错位 / 模糊是否生效」类判断只能给出代码依据，需真机复核。
- 归类口径：**新发现** = 本轮首次定位；**已知未做** = `docs/ui-audit-2026-11.md` 或 `docs/design/ui-v5/README.md` §12 / `ui-v4` §10 已记录；**既有决定** = 所有者明确决定（不当作缺陷）。
- 守卫现状（本轮实跑，原样输出）：`ok ui-style: 扫描了 140 个文件；0 个基线文件共 0 处待迁移，无新增违规 exit=0`；`ok ui-motion: 扫描了 139 个文件；0 个基线文件共 0 处待迁移，无新增违规；隐式 spring 0 处 exit=0`。两个基线文件均只剩注释头 → 实质 strict。

---

## 1. 摘要

总体结论：这是一套**纪律性明显高于同类项目**的 Compose UI 体系——6 档字阶 + 8 颜色角色 + G1/G2/G3/GV 四级玻璃 + 3 档时长/3 条曲线 + 8 个动效原语，且「移除动画即时呈现」在 7 处独立测试里被守住，导航的四级返回所有权与背景相位锁都有测试。**本轮没有发现违反硬规范的样式或动效写法**（两个守卫全绿、零基线），发现的问题集中在**守卫与规范都看不见的地方**：跨层耦合（背景帧率档位决定顶栏材质与前景动效）、反馈体系不成体系（触感只有 3 类操作）、读屏语义边界（live region 覆盖过多）、以及一批「文档已声明但实现未落地 / 实现已改但文档未跟上」的漂移。

最值得做的 5 件事：

1. **解开顶栏与背景帧率的耦合**（`SN/ui/components/glass/GlassTopBar.kt:204-208`）：`frameCap <= 12` 时顶栏玻璃不再模糊、`frameCap == 0` 时顶栏形变变瞬时。低内存设备（永久 12 fps）与运行时降级会突然把标题岛与圆形按钮从「模糊玻璃」变成「近不透明实底」，而页面卡片仍模糊——材质层级在同一屏内自相矛盾。
2. **把触感做成体系**（`SN/ui/remote/WifiPhotoBrowser.kt:342` 是缺陷）：全仓只有快门/对焦/录像、蓝牙快门、参数拨盘 3 类操作有触感，其中网格长按**没有**受「触感反馈」开关门控；破坏性确认、下载完成、连接/配对成功、选择切换全无触感；`SharedDeviceList.kt:101-102` 把 `hapticsEnabled` 传进 `DeviceCard` 却从未使用。
3. **收窄设备页状态卡的 live region**（`SN/ui/device/DeviceHeroContent.kt:213` + `SN/ui/device/DeviceDetailScreen.kt:447`）：整个多行状态列是 polite live region，而其中的相对时间每 30 秒刷新一次 → TalkBack 很可能每 30 秒播报一次「上次确认写入 · N 分钟前」。live region 应只覆盖结果句标题。
4. **补守卫的两个盲区**：样式守卫只有 4 个模式（`scripts/ui_style_guard.sh`），不查 M3 原生控件、分隔线、角色色别名、硬编码 dp；动效守卫（`scripts/ui_motion_guard.sh`）不查 `Animatable.animateTo` / 挂起 `animate(...)`——而生产代码里唯一违反「中途移除动画须走 `animate*AsState`」的两处（`AlphaMotion.kt:186`、`AlphaOverlayMotion.kt:81-105`）恰好都是协程动画。规范与守卫在同一个点上同时失明。
5. **决定相机电量的去留**：`freshBatteryPercent` 在 `SharedDeviceList.kt:295` 只用来启用分钟时钟，全仓没有任何 UI 渲染电量；设备页已在 v0.15.0 移除电量，v4/v5 文档却写「电量只在清单磁贴上」。用户现在任何地方都看不到电量——要么补清单磁贴，要么改文档并删死代码。

另有五条**影响面大、改动很小**的发现未进前 5：S18（照片日期/网格把「失败」置于「已有内容」之上，一次后台失败会清空已加载的列表）、S19（嵌套 `GlassBackground` 让全屏动态背景每帧画两遍，且同一屏出现两个互不知情的叠层宿主）、§5.4 第 3 条（连接向导里系统 Back 不记「用户主动取消」）、§5.9.2 第 1 条（参数面板的 `BackdropPause` 写在 `if (!visible) return` 之后，退场期间背景已恢复运行）、§5.9.2 第 5 条（同一张失败覆层在遥控与浏览两条路径上的「关闭」结果不同）。

本轮**数量最多的一簇 P2 是「状态反馈缺口」**（共 16 条，集中出现在设备清单 / 设备详情 / 连接向导三处）：首帧把「尚未读出」渲染成「未连接」；清单与设备页的「已连接」口径不同；工具入口失败后按钮外观不变；权限 / 蓝牙关闭类失败只给「连接」而没有「打开系统设置」；机身缺席时连接中没有任何进度指示；连接卡 `Closing` 时无取消无超时；手动路径失败后只能退回设备页而不能原地重试。它们都改动很小、但都直接影响「用户能不能自己把事做成」，是本轮最值得排进下一批的内容。

---

## 2. 整体性评估

| 维度 | 分 | 依据（最强项） | 最关键差距 |
|---|---|---|---|
| 信息架构与导航 | **4 / 5** | 单一 `AlphaNavDisplay`（`APP/ui/nav/AlphaNavDisplay.kt:52-58/72/145-162`）：push 280 ms Regular、pop 200 ms Leaving、栈替换与标题飞行边瞬时；转场期间锁背景相位、离场页 `navigationInputGate` 拒绝触摸/焦点/读屏；返回所有权四级（模态叠层 → 页内处理器 → 子栈 → 根栈 → 根页退出）有测试（`AlphaNavDisplayTest.kt:84-113`）。设备详情页的 `isBackEnabled = overlayHost?.hasOverlay != true`（`APP/ui/device/DeviceDetailScreen.kt:212-216`）是「叠层先吃 Back」的标准实现。 | ①设置总览 6 条导航行里只有 3 条登记标题飞行（`SettingsScreen.kt:214-218` vs `:181-191`）——同类操作两种转场；②两处嵌套 `NavDisplay` 的 `else -> NavEntry(destination) {}` 是 fail-open 空页（`SettingsScreen.kt:114-116`、`HelpScreen.kt:196`），`SettingsDestination.Language`（`:234`）已定义但无分支；③**三个最常用的「页面」不是栈条目而是状态机**：照片传输（`MainActivity.kt:470-475` 的 `route`）、设备详情（`CameraDeviceManager.kt:506-620` 的 `selectedDeviceAddress` 分支）、遥控工具（`APP/ui/device/DeviceDetailScreen.kt:90/140-184` 的 `remoteRoute`）→「所有 push/pop 边都滑动」对它们不成立（走标题/外壳飞行 + 瞬时换页，或页内 `MotionEnter(shiftY = PanelShift)`），motion 规格没写这个例外；④双入口页面（后台条件、排障）转场不对称（S15）。 |
| 视觉体系 | **4 / 5** | 6 档字阶 + Mono、8 颜色角色 + `PaletteContrastTest`（八角色×全部容器配对、主按钮渐变逐点、G0 低对比、`bluetoothBlue` 在卡片玻璃可读）、G1/G2/G3/GV 参数化在 `theme/Glass.kt`、背景母版有黄金图（`BackdropMasterComposeTest.kt:106-145`）；「不用分隔线」已彻底落地（全仓 `Divider` 0 命中）。 | 同一 `GlassCard` 组件三套内边距（默认 20；设备状态卡 12/10；指标条 10）；`AlphaColors` 同时暴露 13 个 M3 别名与 3 个未文档化照片角色，页面层有 8 处用别名（S11），「8 角色」目前只是命名约定；间距体系有 3 个高频裸值无令牌、6 个私有常量与 `AlphaDimens` 重复（S13）；`CapsuleButton` 默认 `maxLines = 1` + 固定高度，与 v5 §8「200% 字号保留完整动作」冲突。 |
| 动效体系 | **4 / 5** | 只有 3 档时长 + 3 条曲线（`theme/MotionTokens.kt:61-62`），8 个原语覆盖出现/替换/按压/滑块/进度/叠层/照片飞行/场景交接；`animate*AsState` 全仓仅 1 处且带 spec；`AnimatedVisibility`/`animateContentSize`/`SharedTransition*`/`LookaheadScope` 全 0；背景 20→12→0 fps 有窗口分类、120 s 冷却试播与运行日志（`BackdropPerfPolicy.kt`、`BackdropFrameMetrics.kt`）；**没有任何业务回调等待动画**（0 处 `awaitCompletion`），离页/断开/取消不被动画延迟。 | ①顶栏前景动效与材质被背景帧率档位驱动（见 §4 S1）；②`motionReplacement`、`OverlayMotion.Run`、照片飞行、预览页缩放与**详情抽屉**用协程动画，「中途移除动画」不生效且无守卫无直接测试；③语义分工有漂移：「离开」有 3 种曲线（标题/外壳飞行 Regular、导航弹出/叠层/照片 Leaving、`MotionEnter` 瞬时），「同槽换内容」有 3 种视觉（4 dp 位移 / Snackbar 滑入+淡出 / 下载槽交叉淡入），入场位移靠调用点挑常量而非组件角色；④「保持瞬时」门控不统一：6 处 `animateScrollTo*` 只有 1 处分支，蓝牙信号弧对状态值做 200 ms 插值（`DeviceStatusVisuals.kt:74-81`）；⑤长标题在顶栏展开/收拢之间退化为瞬时跳变（`GlassTopBar.kt:357-358`）；⑥嵌套 `GlassBackground` 使全屏背景每帧画两遍（`GlassBackground.kt:56-105` 无嵌套守卫，见 S19）。 |
| 交互模式 | **3 / 5** | 错误呈现有 5 级文档化层级（cheatsheet §7）并在设备页落地（状态句 + 恢复动作 + 等待期提示条 + 结果提示原位替换）；破坏性操作全部走 `CapsuleDialog(destructive = true)`（`DeviceInfoDialogs.kt:233/249`、`WifiRemoteScreen.kt:890`）；行级开关把交互放在整行、控件只显示（`SharedSettingsCard.kt:102-113`）；叠层焦点逐层归还（`GlassOverlayHost.kt:177-200`）。 | **状态反馈缺口成簇（16 条 P2：§5.1 第 6–8 条、§5.2 第 8–13 条、§5.4 第 4–11 条）**——加载态与空态不分、跨页状态口径不一致、失败后入口外观不变、失败原因写进文案却不给对应动作、进行中状态在某些布局下无指示、失败后无法原地重试；触感不成体系（3 类操作 + 1 处未门控）；设备清单 `StatusDot` 与相邻文字重复朗读（`SharedDeviceList.kt:313-316`）；设备页状态卡 live region 噪音；`DeviceListLayout.kt:51` 仍用 M3 `TextButton`；相机电量在 UI 中消失；大字号下顶栏折叠瞬时且标题岛下移（`GlassTopBar.kt:302-303/327`）；预览页把「已保存」做成禁用按钮（`WifiPhotoViewer.kt:1745-1750`）、参数面板把实时读数叠在按钮行上（`WifiRemoteParametersSheet.kt:598-604`）、遥控顶行不用 `GlassTopBar`（`WifiRemoteControlScreen.kt:571-656`）。 |

---

## 3. 做得好的、应保持的（具体到组件 / 文件）

- **导航**：`APP/ui/nav/AlphaNavDisplay.kt` 把「转场期间锁背景相位 + 离场页拒绝触摸/焦点/读屏 + 离场 entry 吞返回」做成一个 `NavigationEntry` 契约（`:186-222`），并用 `key(generation)` + `rememberSaveableStateHolderNavEntryDecorator` 解决 snap 重建的状态保存。这是全项目最值得保持的工程决定。
- **叠层宿主**：`SN/ui/components/glass/GlassOverlayHost.kt` 的 `show/beginClose/finishClose` + `guardAction`（lease + `actionClaimed`）让「关闭时业务内容当帧移除、空壳退场」「同一动作不重复触发」「被盖住的下层拒绝输入」成为宿主保证而不是页面责任；`ExitingOverlayShell`（`:456-493`）用 `hideFromAccessibility` 避免空壳被读屏。
- **玻璃深度规则**：`GlassSurface.kt:76-88/198-240` 的「外框按父级深度解析、只向内容提供 depth+1」+ `GlassSurfaceComposeTest` 守住了「顶层真实模糊、卡片内降级为不模糊半透明片」，避免运行时自动降级带来的材质漂移。
- **背景**：`GlassBackground.kt:174-213` 的 G0 绘制与 `backdropColorAt(colors, x, y, w, h)` 共用几何，加上 65×65 网格的 <1.5:1 / 峰值 >1.1:1 约束与黄金图，让「低对比背景」成为可验证属性而不是审美判断。
- **动效原语**：`AlphaMotion.kt` / `AlphaPageMotion.kt` / `AlphaOverlayMotion.kt` 把「离开永不动画」「帧值只在 graphicsLayer/draw 读」「不可见不订帧」写进原语（`ActivityIndicator` 的 `onVisibilityChanged(minFractionVisible = 0.01f)`），页面无法绕过。
- **设备页状态模型**：`devicePagePresentation(...)` 一次只给一个主状态、并发问题作为附加行（v4 §状态表 10 行 + 7 种链路失败短语），并由 `DeviceStatusCardLogicTest` / `DevicePageTest` / `DeviceHeroComposeTest` 守边界值；`DeviceResultCard` 的 `actionBesideText`（`DeviceHeroContent.kt:166`）与指标条的 340/304 dp 阈值（`:413`）都带 `fontScale` 判断。
- **等待期提示条**：`DeviceDetailScreen.kt:164-183/283-310` 的「常驻等待条 + ✕ 只收起 + 原位替换结果提示 + 不排队」把一个极易闪烁的交互做成了可推理的状态机，并配了 `GlassSnackbarHost(above = entriesTop, gap = 24.dp)` 的锚定几何（`:267`）。
- **测试**：动效与叠层的测试密度（`MotionOverlayInterruptionTest`、`OverlayFocusComposeTest`(11)、`OverlayFocusMemoryTest`(25)、`SceneTransitionComposeTest`(27 场景)、`PhotoFlightComposeTest` 像素级、`ViewerDetailsDrawerComposeTest` 重组计数）是本项目最被低估的资产——多数「同类项目」连一条「移除动画同帧到终态」都没有。

---

## 4. 系统性问题（跨页面，按 影响 × 成本 排序）

### S1 顶栏材质与前景动效被背景帧率档位驱动（P1 · 新发现）

现象：背景动画的 fps 档位同时决定顶栏玻璃是否模糊、顶栏形变是否动画。

证据 `SN/ui/components/glass/GlassTopBar.kt:204-208`：

```kotlin
val frameCap = remember(clock) { ... }
val animate = frameCap > 0 && LocalMotionPolicy.current.animate
val backdrop = if (frameCap <= 12) null else LocalTopBarBackdrop.current ?: LocalGlassBackdrop.current
```

`:330` / `:408` 把 `backdrop` 交给 `TopBarGlass`，`:460` `CompositionLocalProvider(LocalGlassBackdrop provides backdrop)`。后果：
- 低内存设备（`BackdropClock.kt:117` `fps = if (lowRam) minOf(cap, 12) else cap`）**永久**拿不到顶栏模糊：标题岛与圆形返回/动作按钮退化为 `solidFill`（G2 95–97% 不透明），而页面上的 `GlassCard` 仍然模糊 → 同一屏内 G2 比 G1 更不透明，材质层级倒挂。
- 运行时降级（`BackdropPerfPolicy`：Full→Reduced 需 2 个 bad 窗口）会在没有任何过渡的情况下改变顶栏材质；Frozen(0) 时顶栏形变直接瞬时。
- 语义上，前景动效不该由背景性能档位决定：「移除动画」已经由 `LocalMotionPolicy` 表达，`frameCap` 是第二个、语义不同的开关。

建议：把顶栏的 `animate` 只绑定 `LocalMotionPolicy`；`backdrop` 只按「本页是否有取样源」判断（`LocalTopBarBackdrop ?: LocalGlassBackdrop`），与 `frameCap` 解耦。若确实要在 12 fps 档省开销，应降 `hazeBlur` 的模糊半径或关闭背景动画，而不是把顶栏换成实底。涉及：`GlassTopBar.kt`、`BackdropClock.kt`（低内存档）、`BackdropPerfPolicy.kt`（降级策略说明）、`docs/design/motion/README.md`（补一句「帧率档位不得改变前景材质与动效」）。

### S2 触感反馈不成体系，且有一处未门控（P1 · 新发现，其中 `WifiPhotoBrowser.kt:342` 是缺陷）

现象：全仓只有 3 类操作有触感，1 处不受设置门控，破坏性/完成类操作全无。

证据：
- 有触感且受 `hapticsEnabled` 门控：`WifiRemoteControlScreen.kt:780/794/807`（快门/对焦/录像）、`BleShutterScreen.kt:223`、`WifiRemoteParametersSheet.kt:472/651`（拨盘 detent，`TextHandleMove`）。
- **未门控**：`SN/ui/remote/WifiPhotoBrowser.kt:342` 网格长按进入范围选择时 `haptics.performHapticFeedback(HapticFeedbackType.LongPress)`，而设置项文案是 `haptic_feedback_description` = "Vibrate for key actions in the app" /「应用执行操作时提供振动反馈」（`sharednew/src/commonMain/composeResources/values/strings.xml:94`、`values-zh-rCN/strings.xml:244`），开关实现在 `APP/ui/settings/AppControlsRows.kt:55-67`（默认 true，`PreferencesManager.kt:84-86`）→ 用户关掉触感后网格长按仍震动。
- 死参数：`SN/ui/devicelist/SharedDeviceList.kt:101-102/149/171/243` 把 `hapticsEnabled` 一路传进 `DeviceCard`，`DeviceCard` 体内从未使用（注释仍写着「shutter press/completion haptics」）。
- 无触感：破坏性确认、下载完成/失败、连接/配对成功、选择切换、`CapsuleButton` / `GlassSurface` 按压（只有 0.97 缩放 + ripple）。

建议：①给 `WifiPhotoBrowser.kt:342` 加 `hapticsEnabled` 门控（与另 3 处一致）；②在 `CapsuleDialog` 的 `destructive` 确认与 `CapsuleButton(loading = true)` 结束处加受门控的轻触感，或明确写进文档「触感只用于拍摄与拨盘」；③删掉 `DeviceCard` 的死参数。涉及：`WifiPhotoBrowser.kt`、`SharedDeviceList.kt`、`CapsuleDialog.kt`、`docs/design/ui-v5/README.md`（补触感范围）。

### S3 设备页状态卡 live region 覆盖多行 + 30 秒时钟 → 读屏周期播报（P2 · 新发现）

现象：polite live region 挂在包含全部状态行的 `Column` 上，而其中的相对时间由 30 秒时钟驱动。

证据 `SN/ui/device/DeviceHeroContent.kt:211-224`：

```kotlin
Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
    Column(
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val result = deviceResultText(model)
        Text(result, Modifier.motionReplacement(result), ...)
```

该 Column 内还有回执行（`device_hero_written_ago` + `ageText`）、上次写入行、校时行（`device_hero_time_applied_age`）。`SN/ui/device/DeviceDetailScreen.kt:447` `private const val TICK_MILLIS = 30_000L`（`:416-445` 的 `runDeviceDisplayClock` 每 30 秒 `update(nowMillis())`）→ 这些行的文案会周期性变化。设计者已经意识到动画问题（`:222` 注释「Relative age changes while the receipt still describes the same write, so the key is its kind」），但 live region 的播报边界没有跟着收窄。v4 只要求「结果句区域是 polite live region」。

建议：把 `liveRegion` 从 `Column` 移到结果句 `Text`（或只包含结果句 + 指令行的最小 Column），相对时间行不进 live region。涉及：`DeviceHeroContent.kt`、`docs/design/ui-v4/README.md`（把「结果句区域」明确为「结果句标题行」）。

### S4 守卫的两个盲区：规范写了但没有机器检查（P2 · 新发现）

现象：AGENTS.md 的硬规范里，只有一小部分被守卫覆盖；本轮唯一的真实偏离与唯一的动效规范违反都落在盲区里。

证据：
- `scripts/ui_style_guard.sh` 的 PATTERN 只有 4 个：`fontSize=`、`MaterialTheme.typography`、`Color.White`、`Color(0x`（豁免 `ui/theme/`）。不检查：M3 原生控件（`Button`/`TextButton`/`IconButton`/`Switch`/`Checkbox`/`RadioButton`/`TextField`/`Slider`/`ProgressIndicator`/`TopAppBar`/`Scaffold`）、分隔线、命名颜色（`Color.Black`/`Red`/`Gray`）、`Color.hsl/rgb`、硬编码 dp/圆角、`contentDescription = null` 的纯图标按钮、系统窗口、手动 `LocalGlassDepth`。
  - 结果：`SN/ui/devicelist/DeviceListLayout.kt:51` 的 M3 `TextButton`（「需要帮助？」）能长期存活；页面级 M3 `Scaffold` ×6（`SharedWelcomeScreen.kt:119`、`SharedDevicesScreen.kt:26`、`BleShutterScreen.kt:182`、`RemoteControlChooserScreen.kt:72`、`WifiRemoteScreen.kt:946`、`WifiRemoteControlScreen.kt:847`，均 `containerColor = Color.Transparent`）无人复核。
  - 目前无害的盲区：UI 目录内命名颜色只有 `Color.Transparent`；全仓 `Divider` 0 命中。
- `scripts/ui_motion_guard.sh` 的 SPEC_CALLS = {`tween`,`spring`,`CubicBezierEasing`,`keyframes`,`snap`} + LAYOUT_MOTION = {`animateContentSize`,`expandVertically`,`shrinkVertically`} + 隐式 spring 的 `animate\w+AsState`，豁免 `theme/MotionTokens.kt` 与整个 `components/motion/`。**不检查 `Animatable.animateTo` 与挂起 `animate(...)`** —— 而生产代码里仅有的两处协程动画正是 §4 S5 的两处违规。

建议：样式守卫加 3 个模式（`\bTextButton\b|\bButton\(|\bIconButton\b|\bSwitch\(|\bCheckbox\(|\bRadioButton\b|\bOutlinedTextField\b|\bTextField\(|\bSlider\(|\bCircularProgressIndicator\b|\bLinearProgressIndicator\b|\bTopAppBar\b`、分隔线、`colors\.(primary|error|onSurface)\b`）；动效守卫加 `Animatable` + `\.animateTo\(` + `\banimate\(`（豁免 `components/motion/`，改为对该目录单独跑一份「协程动画白名单」断言）。守卫改动后必须跑 `scripts/ui_style_guard_test.sh` / `ui_motion_guard_test.sh`。涉及：`scripts/ui_style_guard.sh`、`scripts/ui_motion_guard.sh`、`docs/ui-components-cheatsheet.md` §6。

### S5 协程动画不响应「中途移除动画」（P2 · 新发现）

现象：`motion/README.md` 规定「需要响应『中途移除动画』的动画走 `animate*AsState` 路线（`Animatable.animateTo` 在开始时就固定了倍率）」，但两个原语用的都是协程动画。

证据：
- `SN/ui/components/motion/AlphaMotion.kt:161-189`：`rememberReplacementProgress` 用 `Animatable.animateTo(1f, MotionTokens.spec(Pace.Short))`（`:186`），注释写「第二次变化落在动画中时立即生效」——这是**内容二次变化**的即时性，与**动画被中途移除**是两件事，后者不生效。
- `SN/ui/components/motion/AlphaOverlayMotion.kt:81-105`：`Run` 用挂起 `animate(start, end, animationSpec = MotionTokens.spec(pace, easing, abs(end-start)))`，影响所有 `CapsuleDialog` / `GlassPopover` / `GlassMenu` / `GlassBottomSheet` 的进退场。
- 测试：`motionReplacement` 无直接用例（F：仅经 `HostedPageEnter` / `DeviceMotionComposeTest.kt:234` 间接）；`OverlayMotion` 有 `MotionOverlayInterruptionTest`(6) 但不覆盖「动画进行中系统移除动画」。
- 文档冲突：cheatsheet §8 把 `motionReplacement` 写成「再次变化立即到位」并作为期望行为，而 `motion/README.md` 要求 `animate*AsState`。两份文档对同一原语给出不同约束。

建议：二选一并写进 `motion/README.md`：①把两处改成 `animate*AsState`（放弃「二次变化立即到位」，或在 `motionReplacement` 里额外用 `snapshotFlow` 监听 `MotionDurationScale` 归零时 `snapTo`）；②明确把这两个原语列为「不响应中途移除动画」的例外，并补一条测试（`mainClock.autoAdvance = false` + 中途把 scale 置 0，断言同帧到终态）。涉及：`AlphaMotion.kt`、`AlphaOverlayMotion.kt`、`docs/design/motion/README.md`、`docs/ui-components-cheatsheet.md` §8。

### S6 文本截断与 200% 字号（P2 · 新发现）

现象：`CapsuleButton` 默认单行 + 固定高度，长文案或大字号下文字被截断且按钮不增高；v5 §8 要求「200% 字号保留完整动作与原因」。

证据 `SN/ui/components/glass/CapsuleButton.kt:315-316`（`maxLines` 默认 1 + `TextOverflow.Ellipsis`），高度由 `defaultMinSize(minHeight = size.height)` 固定（`:88-94`）。只有少数调用点显式放宽：`DeviceDetailScreen.kt:356/382`（`maxLines = 2`）、`DeviceHeroContent.kt:459`（`maxLines = 2`）、`CapsuleDialog.kt:122`（竖排时 `Int.MAX_VALUE`）。

建议：把「窄屏/大字号可折行」从调用点责任改成组件默认（例如 `maxLines` 默认 2 且 `heightIn(min = size.height)` 允许增高），或在 cheatsheet §4 明确「所有可能超过 1 行的按钮必须显式传 `maxLines`」并加守卫。涉及：`CapsuleButton.kt`、`docs/ui-components-cheatsheet.md` §4、`docs/design/ui-v5/README.md` §8。

### S7 转场语言不统一 + 嵌套 NavDisplay 空页（P2 · 新发现）

证据：
- 设置总览 6 条导航行中，只有 EventSounds / BatteryOptimization / BackgroundConditions 登记 `settingsTitleSceneKey`（`APP/ui/settings/SettingsScreen.kt:214-218`），帮助 / 运行日志 / 更新说明三行没有（`:181-191`）→ 同一组内「有标题飞行」与「整页滑动」两种转场。全仓 `sceneTitleEndpoint` 生产位点只有 6 个（`SharedSettingsCard.kt:167`、`SharedDeviceList.kt:280`、`DeviceDetailTopBar.kt:65`、`SettingsSectionScreen.kt:31`、`TroubleshootingScreen.kt:40`、`AboutScreen.kt:91`），`sceneShellEndpoint` 只有 2 个（`DeviceDetailScreen.kt:402`、`WifiConnectionOverlay.kt:359`）。
- `HelpScreen.kt:126-135` 的 Faq↔About `titleSceneKey` 是唯一无测试的转场边（F）。
- 两处嵌套 `NavDisplay` 的 `else -> NavEntry(destination) {}`：`SettingsScreen.kt:114-116`（`SettingsDestination.Language` 在 `:234` 已定义但无分支）、`HelpScreen.kt:196` → 未处理的 destination 渲染成空页面而不是报错。

建议：①决定「设置/帮助的每一行是否都应有标题飞行」，统一后补齐 `sceneKey` 或明确写进 motion 规格「跨模块跳转（帮助/日志/更新说明）不做标题飞行」；②把两处 `else` 改成 `error("unhandled destination")`（fail-fast，测试期即暴露）。涉及：`SettingsScreen.kt`、`HelpScreen.kt`、`docs/design/motion/README.md` §10/§11。

### S8 相机电量在 UI 中完全消失（P2 · 新发现；与 v4/v5 文档冲突）

证据：`SN/ui/devicelist/SharedDeviceList.kt:295` 用 `item?.freshBatteryPercent != null` 只为启用 `rememberMinuteClock`；全仓 grep `freshBatteryPercent` 只有 `DeviceListViewModel.kt:57/64/72/89/133` 与测试，**没有任何 UI 渲染电量**。`DeviceHeroContent.kt:384` 注释「The camera battery is not shown here (v0.15.0): the owner found it meaningless on this page」，而 v4 §指标条 与 v5 §8 都写「电量只在清单磁贴上」。

建议：所有者二选一：①在清单磁贴补一行电量（并同步 v4/v5 文档）；②改文档为「电量不显示」，删掉 `freshBatteryPercent` 相关的时钟门控与 ViewModel 字段。涉及：`SharedDeviceList.kt`、`DeviceListViewModel.kt`、`docs/design/ui-v4/README.md`、`docs/design/ui-v5/README.md`。

### S9 同一玻璃组件三套内边距（P3 · 新发现）

证据：`GlassCard` 默认 `contentPadding = 20.dp`（`GlassSurface.kt:243-262`）；设备状态卡覆盖为 `PaddingValues(horizontal = 12.dp, vertical = 10.dp)`（`DeviceHeroContent.kt:162`）；指标条 `GlassSurface(contentPadding = PaddingValues(10.dp))`（`:408`）；`SharedSettingsNavRow` 用 `horizontal = AlphaDimens.cardPadding(20), vertical = 12.dp`（`SharedSettingsCard.kt:197`）。设备页因此比其余页面明显更紧，而 v5 §11 声称「间距节奏保持不变」。

建议：在 `AlphaDimens` 加 `cardPaddingDense`（12/10）并在 cheatsheet §3 写明「设备页用密集变体」，或统一回 20。涉及：`theme/Dimens.kt`、`GlassSurface.kt`、`DeviceHeroContent.kt`、`docs/ui-components-cheatsheet.md` §3。

### S10 双 API：`GlassPrimary` 与 `Primary + glass = true`（P3 · 新发现）

证据：`CapsuleButton.kt:73` 注释自认两者等价；生产调用点两种都在用（`GlassPrimary`：`WifiRemoteControlScreen.kt:701/810`、`WifiPhotoViewer.kt:1771/1780`、`WifiRemoteParametersSheet.kt:593`、`WifiPhotoBrowser.kt:572`；`glass = true`：`SharedWelcomeScreen.kt:140`、`WifiRemoteControlScreen.kt:785`、`WifiPhotoViewer.kt:1749/1761/1804`、`WifiRemoteParametersSheet.kt:583/780/841`）。

建议：删掉 `glass` 参数或删掉 `GlassPrimary` 角色，留一个。涉及：`CapsuleButton.kt` + 12 个调用点。

### S11 颜色角色的 M3 别名与未文档化角色（P3 · 新发现）

证据：
- `theme/Color.kt:23-120` 的 `AlphaColors` 同时暴露 `primary`/`onPrimary`/`primaryContainer`/`onPrimaryContainer`/`background`/`surface`/`onSurface`/`onSurfaceVariant`/`outline`/`error`/`onError`/`errorContainer`/`scrim`；取值与 8 角色相同（`primary = 0xFF5533AB` = `accent`、`error = 0xFFA82930` = `danger`、`onSurface = 0xFF222032` = `textPrimary`，`:148/169/176/215/236/243`）。cheatsheet §2 把其中三个写成别名（`textPrimary（= onSurface）`、`accent（= primary）`、`danger（= error）`），所以**取值不违规**，但「颜色只用 8 角色」目前只是命名约定。
- 页面层有 **8 处**用 M3 别名（我逐处核对）：`APP/ui/device/DevicesScreen.kt:178`（`error`）、`:184`（`onSurface`）、`:191`（`onSurfaceVariant`）；`APP/ui/device/CameraDeviceManager.kt:681`（`error`）、`:700`、`:711`（`onSurfaceVariant`）；`SN/ui/TransmissionDot.kt:22`（`error`）；`SN/ui/devicelist/DeviceListLayout.kt:55`（`primary`）。组件库内部用得更多（`CapsuleButton.kt:139/143/157/158/165/167/172/173/176/177/180`、`GlassSurface.kt:301`、`CapsuleDialog.kt:332/333`、`theme/Glass.kt:176-196`）。样式守卫不查角色名。
- 另有 3 个**未文档化**的照片角色：`viewerBackground`（#000000，`Color.kt:107/198/265`）、`thumbnailFrame`（#0E0E10，`:116/205/272`）、`thumbnailBadgeStroke`（#FFFFFF，`:120/207/274`），生产位点 `SN/ui/remote/ViewerStage.kt:24`、`WifiPhotoBrowser.kt:667`、`WifiPhotoDates.kt:214`、`WifiPhotoViewer.kt:1991/1994/2032`。`viewerSheet`/`viewerBackground` 有对比度测试（`PaletteContrastTest.kt:239-269`）、`thumbnailFrame` 有不透明度测试（`WifiBrowserModelTest.kt:161-164`），但 `docs/` 全库 grep 这三个名字 **0 命中** → cheatsheet §2 与 v5 §3 的角色表缺它们。

建议：①把 M3 角色从 `AlphaColors` 移到 `Theme.kt` 的 `MaterialTheme.colorScheme` 映射（`AlphaColors` 只留 8 角色 + `background`/`scrim`/`viewerSheet`/`viewerBackground`/`thumbnailFrame`/`thumbnailBadgeStroke`/`bluetoothBlue`），让「8 角色」成为类型级约束；②把 3 个照片角色补进 cheatsheet §2 与 v5 §3 的角色表（含取值与对比要求）；③守卫加 `colors\.(primary|error|onSurface|onSurfaceVariant)\b` 模式。涉及：`theme/Color.kt`、`theme/Theme.kt`、上述 8 个调用点、`docs/ui-components-cheatsheet.md` §2、`docs/design/ui-v5/README.md` §3。

### S12 死参数 / 死代码（P3 · 新发现）

- `SharedDeviceList.kt:101-102/149/171/243`：`hapticsEnabled` 传而不用（见 S2）。
- `SharedDeviceList.kt:295` + `DeviceListViewModel.kt`：`freshBatteryPercent` 只驱动时钟（见 S8）。
- `APP/ui/settings/SettingsScreen.kt:234`：`SettingsDestination.Language` 无分支（见 S7）。
- `SN/ui/components/glass/CapsuleDialog.kt:219-222`：无叠层宿主时只写 `MISSING_DIALOG_HOST` 日志并 `return`（cheatsheet §0.2 已声明为决定，**不算缺陷**；但它与 S7 的两处空 `NavEntry` 同属「静默失败」模式，建议统一加一条 debug 断言）。

### S13 令牌重复与裸值：间距体系有 3 个高频值没有令牌，6 个私有常量与 `AlphaDimens` 重复（P3 · 新发现）

现象：E 子任务统计（范围 = 两个 UI 目录，排除 `theme/`、`components/motion/`、`components/glass/`，102 文件 / 22504 行）显示间距体系出现「高频裸值 + 已存在令牌却不用 + 私有常量重复定义」三重漂移。

证据（E 报告 `/tmp/opencode/alphagps-ui-review/E-token-stats.md`）：
- dp 直方图 51 个值 / 448 次：`8.dp`×89（最高频，**无对应令牌**）、`12.dp`×47、`16.dp`×45、`4.dp`×41（`AlphaShapes.tag` 半径同值）、`10.dp`×28（`AlphaDimens.dialogButtonGap = 10.dp` 已存在却 28 处裸用）、`20.dp`×14、`48.dp`×14、`560.dp`×9。
- 图标尺寸：`.size(N.dp)` 21 处，其中 24 dp 两处裸用，而 `AlphaDimens.iconSize = 24` 已存在未被引用。
- 圆角：`RoundedCornerShape` 裸 dp 仅 6 处（`WifiPhotoViewer.kt:277/278/281/1516/1941`、`WifiPhotoBrowser.kt:425`），其中 `WifiPhotoViewer.kt:277` 定义本地 `StripShape = RoundedCornerShape(20.dp)`、`:278` 手写 `28.dp`（= `AlphaShapes.sheet` 的值）却没用令牌；`shape =` 24 处中 21 处已用 `AlphaShapes.*`（这部分是好的）。
- 私有尺寸常量 25 处，其中 **6 处与已有 `AlphaDimens` 取值完全相同**：`DeviceDetailScreen.kt:272` `TOOL_NOTICE_GAP = 24.dp`（= `dialogPadding`）、`DeviceHeroLayout.kt:252` `RecoveryReflowDistance = 24.dp`（= `dialogPadding`）、`DeviceInfoDialogs.kt:469` `InfoRowHeight = 40.dp`（= `minDenseTouchTarget`）、`WifiConnectionOverlay.kt:136` `ActionSlot = 48.dp` 与 `WifiPhotoViewer.kt:280` `FilmstripTouchTarget = 48.dp`（= `minTouchTarget`）、`WifiPhotoViewer.kt:1366` `DetailsSpacing = 10.dp`（= `dialogButtonGap`）、`WifiPhotoViewer.kt:2014` `FilmstripPadding = 12.dp`（= `cardGap`）。
- alpha：10 个值 / 15 次（`0.45f`×3、`0.14f`×2、`0.28f`×2…），集中在 `WifiPhotoViewer` / `WifiPhotoBrowser` / `WifiRemoteParametersSheet`，无任何语义化 alpha 令牌。
- 一次性魔法值 23 个 dp（`5/15/18/26/36/42/44/46/56/68/76/96/112/120/144/280/304/336/340/420/600/640/720`），其中 `304`/`336`/`340` 正是设备页指标条阈值与机身最大宽（见 §5.2 第 5 条）。

建议：①在 `AlphaDimens` 补 `gapSmall = 8`、`gapTiny = 4`、`gapDense = 10`（或把 `dialogButtonGap` 改名 `gapDense` 供通用），`iconSize` 改为默认引用；②把 6 个与 `AlphaDimens` 重复的私有常量改为引用令牌（不改值，纯收敛）；③`WifiPhotoViewer.kt:277-281` 改用 `AlphaShapes.sheet` / 新增 `AlphaShapes.strip`；④alpha 收敛为 3–4 个语义令牌（`scrim`/`disabled`/`hairline`/`photoDim`）。涉及：`theme/Dimens.kt`、`theme/Glass.kt`、`DeviceDetailScreen.kt`、`DeviceHeroLayout.kt`、`DeviceInfoDialogs.kt`、`WifiConnectionOverlay.kt`、`WifiPhotoViewer.kt`、以及 E 报告 §7 列出的 23 个一次性 dp 位点。

> 统计口径提醒：E 的「颜色角色调用计数」只匹配了 `AlphaTheme.colors.<role>` 字面量，漏掉了 `val colors = AlphaTheme.colors` 后再 `colors.<role>` 的写法（例如 `DeviceHeroContent.kt:189/530` 的 `colors.warningIcon`、`:241/259/286/294` 的 `colors.warningText`），因此其 §6 的 144 次 / 20 角色**偏低**，本报告不使用该组数字；S11 的 8 处别名偏离是我用 `colors\.(…)` 模式重新核对的。

### S14 顶栏折叠有 4 种机制，其中 1 种绕过 4/16 dp 滞回（P3 · 新发现）

现象：motion 规格要求「有滚动源的页面传 `listState`/`scrollState` 或 `collapsedState`」，实际有 4 种并存实现。**注意**：我复核后确认其中两种其实是等价的（A 的原始判断「机制 2 无死区」不成立）。

证据（A 报告 §2 + 我的复核）：
1. `collapsedState = rememberTopBarCollapsed(listState)`：只有设备清单（`SN/ui/device/SharedDevicesScreen.kt:31-36`）。
2. `scrolled = isScrolledUnderTopBar`：`GlassPageScaffold` 全系（`GlassPageScaffold.kt:61` `toolbarState = collapsedState ?: rememberUpdatedState(scrolled)`）+ `DeviceDetailTopBar`（`APP/ui/device/DeviceDetailScreen.kt:202`）+ BLE 快门 / Chooser / Wi-Fi 连接回退页。**这一形态并不丢滞回**：`isScrolledUnderTopBar` 内部就是 `rememberTopBarCollapsed(this).value`（`GlassTopBar.kt:77-82`），4 dp / 16 dp 死区在 `:99-108`。
3. `derivedStateOf { scroll.value > 0 }`（**真正无死区**）：`SN/ui/remote/WifiRemoteControlScreen.kt:845-853`（`val scroll = rememberScrollState(); val scrolled by remember { derivedStateOf { scroll.value > 0 } }` → `GlassTopBar(scrolled = scrolled, scrollEdge = false)`）。
4. 自绘 Row 顶栏（非 `GlassTopBar`）：`ViewerTopBar`（`WifiPhotoViewer.kt:779-856`）、`RemoteLiveTopBar`（`WifiRemoteControlScreen.kt:559-654`）；固定不折叠的 `WifiPhotoBrowserTopBar`（`WifiPhotoTopBar.kt:120-178`）。

后果：①机制 3 在滚动临界点没有滞回，标题岛可能在展开/收拢之间抖动（该页内容很短，实际触发概率低，故 P3）；②机制 4 与 motion 规格「页面用 `GlassTopBar`…不得自绘整宽玻璃条」字面冲突——照片/取景面上是 GV 深色面，可能是合理例外，但规格没写这个例外；③`GlassTopBar.kt:72-74` 还留着一个标注为「Pure legacy test」的 `topBarScrolled(index, offset)`（任何偏移即 true），与 4/16 dp 版本并存，容易被误用。

建议：①`WifiRemoteControlScreen.kt:845-846` 换成 `rememberTopBarCollapsed(scroll)`；②在 motion 规格 §顶栏 写明「照片 / 取景面上的顶栏可自绘（GV 深色），不适用 `GlassTopBar`」；③删掉或标注 `topBarScrolled`（`:72-74`）为仅供测试。涉及：`WifiRemoteControlScreen.kt`、`docs/design/motion/README.md`、`GlassTopBar.kt`。

### S15 同一页面两个入口、两种转场；帮助子页无逐页返回处理器（P3 · 新发现）

证据（A 报告 §4.1）：
- 后台与运行条件：`BackgroundConditionsScreen.kt:66-70` 依赖 `LocalSettingsSectionSceneKey`（由设置子栈提供，`SettingsScreen.kt:94/108`），而根栈入口（`MainActivity.kt:401`）没有 key → 从设置进入有标题飞行、从根栈进入没有。
- 连接故障排查：`TroubleshootingScreen.kt:33` `sceneKey.takeIf { topic == null }`——从帮助进入（topic == null）有标题飞行，从设备页「排障步骤」进入（topic != null）没有。
- 帮助子页没有逐页 `NavigationBackHandler`（依赖栈级 `AlphaNavDisplay.kt:130-135`），而设置子页有（`SN/ui/settings/SharedSettingsScreen.kt:34-38`）→ 同一层级两套返回实现。
- 排障 pop 有静默守卫 `last == destination`（`MainActivity.kt:387-399`）：重复 pop 静默无操作。

建议：①给双入口页面统一 sceneKey（后台条件与排障各一个 key，两个入口都传）；②帮助子页与设置子页统一「是否逐页 handler」；③`MainActivity.kt:387-399` 的静默守卫改成记一条运行日志。涉及：`BackgroundConditionsScreen.kt`、`TroubleshootingScreen.kt`、`MainActivity.kt`、`HelpScreen.kt`。

### S16 「从若干选项选一个」有三种呈现（P3 · 新发现）

证据（A 报告 §5）：日志级别用 `GlassMenu`（`SharedLogViewerScreen.kt:230-243`）、照片网格视图选项用 `GlassPopover`（`WifiPhotoTopBar.kt:205`）、语言与下载格式用 `CapsuleDialog` + `SharedRadioOption`（`SharedLanguageSettingsCard.kt:60`、`WifiFormatChooser.kt:63`）。

建议：在 cheatsheet §4 写一条选择规则（例如「≤5 项且无需说明 → `GlassMenu` 打勾；需逐项说明或破坏性 → `CapsuleDialog` + `SharedRadioOption`；`GlassPopover` 只用于非选项型浮层」），并把语言/格式迁到规则指定的那一种。涉及：`SharedLanguageSettingsCard.kt`、`WifiFormatChooser.kt`、`docs/ui-components-cheatsheet.md` §4。

### S17 照片网格是自建 `LazyVerticalGrid`，无滚动条、无叠层焦点层（P3 · 新发现）

证据：`SN/ui/remote/WifiPhotoBrowser.kt:419-426` 用裸 `LazyVerticalGrid`；其余列表均用 `ScrollbarLazyColumn` / `verticalScrollbar`。cheatsheet §4 明确「弹层或页面内的可聚焦列表用 `ScrollbarLazyColumn`（自带焦点层）；调用方自建的 `verticalScroll`/`LazyColumn` 是叠层系统看不到的焦点组，其内条目关闭上层后只回到最近一级（对话框面板容器），见 todo #27」。

建议：给网格加 `verticalScrollbar`（或抽出带焦点层的网格变体），并核实从网格打开的叠层（视图选项 `GlassPopover`）关闭后焦点回到哪个节点。涉及：`WifiPhotoBrowser.kt`。

### S18 「失败」态优先级高于已有内容：一次后台失败会清空已加载的列表（P2 · 新发现）

现象：日期列表与照片网格都把 `browser.failed` 放在状态判定的第一位，而 `failed` 由控制器在**任何**照片工作异常/超时/取消时置位且不清空已加载数据。结果是：用户已经浏览到的日期列表 / 照片网格，会因为一次后台失败（分页读取、封面、缩略图任一环节）整屏变成只有「重新读取」的错误页，滚动位置与已选内容一起丢失。

证据：
- `SN/ui/remote/WifiPhotoDates.kt:120-125`：`when { browser.failed -> Failed; browser.dates.isNotEmpty() -> List; browser.loading -> Loading; else -> Empty }`。
- `SN/ui/remote/WifiPhotoBrowser.kt:236`：`val showGrid = !datesScreen && !browser.failed && captures.isNotEmpty()`；`:390-395` 的 message 优先级同样 `browser.failed` 第一。
- `sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/remote/wifi/WifiRemoteController.kt:1500`（超时）、`:1511`（取消，`failed = it.photoBrowser.loading`）、`:1524`（其它异常）→ `photoBrowser.copy(failed = true)`，**没有**清空 `dates`/`captures`；`:871`/`:922` 重新读取时只把 `failed` 复位为 `false`。

建议：把「失败」拆成两档——**首次加载失败**（无内容）才接管整屏；有内容时的失败改为非阻塞提示（顶部状态条或 `GlassSnackbarHost`）+ 保留列表 + 提供「重新读取」。涉及：`WifiPhotoDates.kt:120-125`、`WifiPhotoBrowser.kt:236/390-395`（UI 侧即可，不必改控制器）。

---

### S19 嵌套 `GlassBackground`：全屏动态背景每帧画两遍，且每层各自带一个叠层宿主（P2 · 新发现）

现象：根 `GlassBackground` 之下，多数页面又包了一层 `GlassBackground`。`GlassBackground` **没有嵌套短路**——每次调用都新建一个 Haze backdrop、一个 `GlassOverlayHost`、并全屏执行 `drawGlassBackdrop`（实底 + 四团光 + 三条贝塞尔彩带 + 渐变 brush）。结果是动态背景每帧画两遍（低内存 12 fps 设备上尤其浪费），并且同一屏出现两个互不知情的叠层宿主——这正是 §5.4 第 7 条「一页两个 snackbar 宿主」与 §5.9.1 末条「Viewer 依赖祖先的叠层宿主」的根因。

证据：
- `SN/ui/components/glass/GlassBackground.kt:56-105`：无 `parent != null` 之类的守卫；`:62` `rememberGlassBackdrop()`、`:63` `remember { GlassOverlayHost() }`、`:78-83` 无条件 `Box(Modifier.fillMaxSize().glassSource(backdrop, zIndex = 0f).then(backdropDrawing))`；只有 `SceneTransitionLayer` 做了 `if (parentScene == null)`（`:97`）。
- 根实例：`app/src/main/java/com/saschl/cameragps/MainActivity.kt:103`（`GlassBackground(contentIsBackdropSource = false)`）。
- 嵌套实例：`SN/ui/components/page/GlassPageScaffold.kt:62`（**所有**用 `GlassPageScaffold` 的二级页）、`SN/ui/permissions/SharedPermissionContent.kt:183`、`SN/ui/remote/WifiRemoteScreen.kt:877`、`SN/ui/remote/WifiRemoteControlScreen.kt:269`。
- 上一轮 audit §6.1 已把「GlassPageScaffold 嵌套 GlassBackground」列为风险，本轮定位到具体位置与两个可观察后果。

建议：二选一并写进 cheatsheet——①`GlassBackground` 增加嵌套守卫（`LocalGlassBackdrop.current != null` 时只提供 `LocalGlassOverlayHost`/`LocalSceneTransitionHost`、不再自绘背景与 backdrop）；②把根实例下移，由 `GlassPageScaffold` 承担唯一背景，根层只提供宿主。涉及：`GlassBackground.kt:56-105`、`GlassPageScaffold.kt:62`、`MainActivity.kt:103`、`SharedPermissionContent.kt:183`、`WifiRemoteScreen.kt:877`、`WifiRemoteControlScreen.kt:269`。

### S20 跨族一致性缺口：外链无保护、`liveRegion` 只在一个模块、无滚动条的 `verticalScroll`、库默认动画（P2 / P3 · 新发现）

现象（C2 跨族汇总 + 我的抽查）：
- `startActivity` / `openUri` 无 `try/catch` 共 4 处 → 目标应用缺失时点击毫无反应（与 §5.4 第 11 条的 `openVpnSettings` 同类）。
- `liveRegion` 只出现在 `remote/` 模块；设备、设置、权限、配对、许可等族的状态变化都不播报。
- 无滚动条的 `verticalScroll` 共 7 处（对话框正文、预览抽屉、连接卡、欢迎页等）——AGENTS 要求弹层/页面内列表用 `ScrollbarLazyColumn`。
- `animateScrollToItem/Page` 直接用库默认动画共 6 处（与 D 的发现一致），守卫不查；「移除动画」下这些滚动仍会动。

证据：`APP/ui/about/AboutComponents.kt:83`（外链）、`SN/ui/help/TroubleshootingGuideScreen.kt:376`（`openUri`）、`APP/ui/device/AndroidWifiRemoteScreen.kt:108-116`（已列 §5.4）、`SN/ui/components/glass/CapsuleDialog.kt:321`（正文 `verticalScroll`）、`SN/ui/remote/WifiPhotoViewer.kt:1326/1547`、`SN/ui/remote/WifiConnectionOverlay.kt:301-307`、`SN/ui/welcome/SharedWelcomeScreen.kt:206-209`、`SN/ui/remote/WifiRemoteParametersSheet.kt:499/649`、`SN/ui/remote/WifiPhotoViewer.kt:391/471`（`animateScrollTo*`）。

建议：①统一一个 `openExternal(uri)` 助手（`try/catch` + 失败 Snackbar）；②把 `liveRegion` 的使用规则写进 cheatsheet（状态句 / 错误卡 / 授权结果必须播报）；③7 处 `verticalScroll` 改 `ScrollbarLazyColumn`；④`animateScrollTo*` 全部按 `LocalMotionPolicy` 分支（并纳入动效守卫的检查项，见 B4/R9）。

---

## 5. 逐页面细节问题

### 5.1 设备清单（`SN/ui/devicelist/`）

| # | 问题 | 证据 | 建议 | 严重度 | 归类 |
|---|---|---|---|---|---|
| 1 | `StatusDot` 与相邻 `statusText` 重复朗读 | `SharedDeviceList.kt:313-316`（`semantics { contentDescription = transmissionStatusDescription }`）+ 同一信息的文字 | 图标改 `contentDescription = null`，或把文字并入图标节点 | P2 | 新发现 |
| 2 | 相对时间最多滞后 30 秒（「刚刚 → 1 分钟前」） | `SharedDeviceList.kt:366-380` `rememberMinuteClock` 每 30 s 刷新 | 与设备页一致（`DeviceDetailScreen.kt:416-445` 用 `writtenAt + JUST_NOW_MILLIS` 精确唤醒），清单也按「下一次跳变时刻」唤醒 | P3 | 新发现 |
| 3 | 「需要帮助？」仍是 M3 `TextButton` + `colors.primary` | `DeviceListLayout.kt:51/55` | 换 `CapsuleButton(role = Secondary)` 或 `GlassIconButton` + tooltip；颜色用 `accent` | P3 | 新发现 |
| 4 | 磁贴尾部的 ⓘ 与整卡点击的语义边界 | `SharedDeviceList.kt:354-361`（ⓘ 自带 48 dp 目标并吃掉点击） | 已正确；保持 | — | 做得好的 |
| 5 | 8 dp 宽度差（上一轮 audit §0.4） | `SharedDeviceList.kt:134-140/393-399`（`scrollbarGutter = 0.dp` + `withScreenMargin`） | 已修；保持 | — | 已修 |
| 6 | **首帧状态闪烁 / 加载态与空态混淆**：`items` 初值 `emptyMap()` → 已连接相机首帧显示「Not connected」；`associatedDevices` 为空既可能是「没有」也可能是「尚未读出」 | `DeviceListViewModel.kt:37-40/137`；`APP/ui/device/AssociatedDevicesList.kt:82` | 引入显式 `Loading` 态：读出前不渲染状态句与空态卡 | P2 | 新发现 |
| 7 | **清单与设备页的「已连接」口径不同**：清单 = 位置传输激活（`isLocationReady && transmissionActive`），设备页 = `phase == Transmitting` | `DeviceListViewModel.kt:127-128` vs `SN/ui/device/DeviceDetailLogic.kt:14-18` | 统一口径，或把清单文案改为「位置传输中」以免两页自相矛盾 | P2 | 新发现 |
| 8 | **同一操作（添加相机）失败反馈不一致**：`Timeout` 用 `GlassWarningCard`（卡片 + 动作），`Internal` / `Notice` 是裸 `danger` 文字（无卡片、无图标） | `APP/ui/device/ScanForDevicesMenu.kt:209-217` vs `:219-253` | 按 cheatsheet §7 的 5 级错误呈现统一：可自恢复 → 行内 Caption；需要动作 → `GlassWarningCard` | P2 | 新发现 |
| 9 | 扫描结果不会自动清除：用户取消（`Quiet`）后「The request was canceled」一直挂在「添加相机」下方 | `ScanForDevicesMenu.kt:85/137-139/143/201-207` | 取消后 3 s 自动清除，或下次点击即清除 | P3 | 新发现 |
| 10 | 空态信息重复：0 台时 header 已有 3 步「首次配对引导卡」，内容区再放一张无动作的空态卡 | `ScanForDevicesMenu.kt:257-259` + `AssociatedDevicesList.kt:85-89` | 只保留引导卡（空态卡在有引导卡时不渲染） | P3 | 新发现 |
| 11 | **死 UI 路径**（Android 永不列出未保存设备）：「Nearby Cameras」分区、首连配对提示 `CapsuleDialog`、`tap_to_connect` 文案、`deviceTileTone` 的未保存分支 | `SharedDeviceList.kt:114-126/159-178/303`；`AssociatedDevicesList.kt:114` | 与 S8（电量）同类：删除，或用 `expect/actual` 平台判断隔离 | P3 | 新发现 |
| 12 | 权限缺失卡在组合期同步计算权限、不观察变化；从系统设置返回后依赖任意重组才刷新 | `APP/ui/device/DevicesScreen.kt:95-97` | 用 `Lifecycle.Event.ON_RESUME` 或权限 `StateFlow` 重新读取 | P3 | 新发现 |
| 13 | 空清单时顶栏无折叠源（`takeIf { isNotEmpty() }`），N→0 台时 `collapsedState` 在 null / 非 null 间切换 | `DevicesScreen.kt:102` | 始终传 `collapsedState`（空列表不滚动即不折叠） | P3 | 新发现 |
| 14 | 分区头无 heading 语义；扫描结果 / 权限卡无 liveRegion | `SharedDeviceList.kt:230-237`；`ScanForDevicesMenu.kt:201-253` | 分区头加 `semantics { heading() }`；错误卡加 `liveRegion` | P3 | 新发现 |
| 15 | 间距：`16.dp` 裸用 7 处（应 `AlphaDimens.screenMargin`）；`SystemStateWarningCard` 自带 `padding(bottom = 8.dp)` 叠加在 `spacedBy(8.dp)` 上 → 蓝牙 / 定位卡与下一元素 16 dp、其它 8 dp | `ScanForDevicesMenu.kt:181/185/206/210/226/233/258`；`APP/ui/SystemStateWarnings.kt:60` | 见 S13；去掉重复 padding | P3 | 新发现 |
| 16 | 英文文案疑似残留标点：「Enable Location Info. Link in the camera settings…」 | `sharednew/src/commonMain/composeResources/values/strings.xml:6` | 核对是否断句残留 | P3 | 新发现（低） |

### 5.2 设备详情（`SN/ui/device/`）

| # | 问题 | 证据 | 建议 | 严重度 | 归类 |
|---|---|---|---|---|---|
| 1 | 状态卡 live region 覆盖多行 + 30 s 时钟 | `DeviceHeroContent.kt:213` + `DeviceDetailScreen.kt:447` | live region 只覆盖结果句标题（见 S3） | P2 | 新发现 |
| 2 | 两个入口按钮入场动效不一致 | `DeviceDetailScreen.kt:329`（照片传输包 `MotionEnter(settled)`）vs `:346`（遥控拍摄无） | 同组两个入口同进：`MotionEnter` 一起加，或一起不加 | P3 | 新发现 |
| 3 | 机身角标同时挂 `MotionEnter` 与 `motionReplacement` | `DeviceHeroContent.kt:507-525`（`badgeMotion` 同时给 `GlassProgressCircle` 与字形 `Box`；`Waiting` 时字形 `Box` 为空但仍带替换动画） | 空 `Box` 不挂 `badgeMotion`；或统一只用 `motionReplacement` | P3 | 新发现 |
| 4 | 机身去色瞬时、透明度 120 ms 渐变 | `DeviceHeroContent.kt:481/497`（`rememberMotionFloat(0.8f/1f, Pace.Short)` + `colorFilter` 直接切换） | 可接受；若要更稳，去色与透明度一起走 `rememberMotionFloat` | P3 | 新发现 |
| 5 | 指标条阈值是内联魔法值 | `DeviceHeroContent.kt:413`（`340.dp` / `304.dp`） | 移入 `AlphaDimens`（v4 §指标条 已写明 340 dp 语义） | P3 | 新发现 |
| 6 | 状态卡 / 指标条内边距与全局不一致 | `DeviceHeroContent.kt:162/408` vs `GlassSurface.kt:243-262` | 见 S9 | P3 | 新发现 |
| 7 | `DeviceResultRow` 里最多 8 个独立 `motionReplacement`（各带一个 `Animatable`） | `DeviceHeroContent.kt:196/217/222/238/247/255/265/272/290` | 状态切换时可能同时触发多个 120 ms 协程动画；考虑按「状态类别」合并成一个 key（与 `reflow.statusCategory` 一致） | P3 | 新发现 |
| 8 | **工具入口失败后按钮外观不变**：`Failed` / `NeedsConnect` 与 `Idle` 渲染相同，只有 Snackbar 文案 | 我已核实 `DeviceDetailScreen.kt:375-385`（`enabled = entry != Opening && entry != Disconnecting`；`loading = entry == ConnectingBluetooth`）与 `:346-360`（遥控入口同构） | 失败态给入口加 `StatusBadge` 或把原因写进按钮下方一行（v5 §7 只规定了提示条，没规定入口本身的状态） | P2 | 新发现 |
| 9 | 状态卡「取消」= 持久化断开且无二次确认，而 ⓘ → 断开需要 `CapsuleDialog(destructive)` | `DeviceDetailViewModel.kt:167-178` vs `DeviceInfoDialogs.kt:244-257` | 核实「连接中 → 取消」是否写入「用户主动断开」持久意图；若是，给一次确认或把文案改为「取消并断开」 | P2 | 新发现（需核实） |
| 10 | 链路失败（`AuthenticationFailed` 等）时没有「连接」按钮：`guide != null` 优先于 `Connect`，重试要绕到 ⓘ 面板 | `DevicePagePresentation.kt:275/280-286` | 链路失败一律给「重试连接」，排障降为次要动作 | P2 | 新发现 |
| 11 | **权限 / 蓝牙关闭类失败没有直达动作**：文案写「在手机设置里授予附近设备权限」「在手机设置里打开蓝牙」，恢复按钮只有「连接」 | `DevicePagePresentation.kt:243-244/280-286`；`DeviceHeroContent.kt:334-346` | 这两类给「打开系统设置」动作（权限页已有 `app_settings` 可复用） | P2 | 新发现 |
| 12 | **紧凑模式 / 机身 < 64 dp 时没有任何进行中指示**：转圈 / 暂停 / 失败只画在机身角标上，而紧凑布局不组合机身 | `DeviceHeroLayout.kt:153-166/206`；`DeviceHeroContent.kt:499-542` | 机身缺席时由状态卡左侧图标槽承担进度指示（`BluetoothSignalRing` 已有，缺转圈态） | P2 | 新发现 |
| 13 | **链路抖动时标题逐字翻转**：`deviceConnectionStatus` 无去抖 / 滞回，每次切换都触发 120 ms `motionReplacement` | `DeviceDetailLogic.kt:14-18`；`DeviceHeroContent.kt:217` | 与 S3 同源；给状态切换加最小停留（如 400 ms）或滞回 | P2 | 新发现 |
| 14 | 状态卡多行 Caption 堆叠：最多 5 行同时出现且都无 `maxLines`，英文更长，会把机身挤出视口 | `DeviceHeroContent.kt:221-296` | 并发问题按 v4「附加行」规则限制最多 2 行，其余折叠为「另有 N 个问题」 | P3 | 新发现 |
| 15 | Snackbar 位置依赖滚动：`above = entriesTop`（任务入口上沿 + 24 dp）；紧凑模式页脚随页面滚动 → Snackbar 跟着内容跑 | `DeviceDetailScreen.kt:227/267/272` | 紧凑模式用固定锚点（顶栏下沿或安全区底） | P3 | 新发现 |
| 16 | ⓘ 内可点元素 44 dp / 40 dp（≥ `minDenseTouchTarget` 合规，但低于 48 dp）；「保持活跃」行内嵌 40 dp 按钮（v5 §7 已定「吃掉点击不翻开关」= 既有决定，仍是嵌套可点目标） | `DeviceInfoDialogs.kt:320/419/469`；`:393-424` | 44 dp 提到 48 dp；嵌套目标保留，记为已知取舍 | P3 | 新发现 / 既有决定 |
| 17 | `InfoStatusValue` `maxLines = 1` 未设省略号（硬裁） | `DeviceInfoDialogs.kt:549` | 加 `overflow = TextOverflow.Ellipsis` 或允许折行 | P3 | 新发现 |
| 18 | 「不支持配对」只是一行灰字：无卡片、无动作、无标题 | `APP/ui/device/CameraDeviceManager.kt:301-306` | 用 `GlassWarningCard` 并说明为何无法配对 | P3 | 新发现 |
| 19 | 清单 → 详情无离场、详情入场为横向（`HostedPageEnter(shiftFromEnd = true, shiftY = 0.dp)`），与 `AlphaNavDisplay` 的推进 / 弹出并存两套换页表现 | `CameraDeviceManager.kt:523/572` | 见 S7：设备详情是状态机不是路由，转场语言与全站不同；至少统一位移方向与时长 | P2 | 新发现 |
| 20 | 配对失败对话框是顶层模态（盖在清单或详情之上），与页内叠层（Ⓘ、等待条）叠加时层级未验证 | `CameraDeviceManager.kt:670-716` | 真机验证，或改为页内 `GlassOverlayHost` 叠层 | P3 | 新发现（需真机） |
| 21 | 注释与主题不符 / 过期注释：`DeviceIndicators.kt:48/52` 仍写「accent blue」「teal accent」；`CameraDeviceManager.kt:439` 写「list's swipe-to-delete」 | 同左 | 清理（v0.11.0 换彩带色系后遗留） | P3 | 新发现（低） |

### 5.3 设置 / 帮助（`APP/ui/settings/`、`APP/ui/HelpScreen.kt`、`SN/ui/settings/`）

| # | 问题 | 证据 | 建议 | 严重度 | 归类 |
|---|---|---|---|---|---|
| 1 | `SettingsDestination.Language` 无分支 → 空页 | `SettingsScreen.kt:234` + `:114-116` | 删除该 destination 或补分支；`else` 改 `error(...)` | P2 | 新发现 |
| 2 | 帮助 / 日志 / 更新说明三行无标题飞行 | `SettingsScreen.kt:181-191` vs `:214-218` | 见 S7 | P2 | 新发现 |
| 3 | 两种分组标题样式并存 | `SharedSettingsCard.kt:49-63`（卡内 Heading）用于 `SharedBatteryOptimizationCard.kt:50`；`SharedSettingsCard.kt:71-85`（卡外 Caption）用于 `SettingsScreen.kt:146/153/156/180` 与 `BackgroundConditionsScreen.kt:99/120` | 同为设置子页，电池优化用「卡内标题」、后台条件用「卡外小标题」；统一一种 | P3 | 新发现 |
| 4 | 行级开关的语义标签用 `.` 拼接中英文 | `SharedSettingsCard.kt:101`（`"$title. $description"`） | 中文用「，」或直接依赖子节点文本合并（去掉 `contentDescription` 覆盖） | P3 | 新发现 |
| 5 | `SharedSettingsNavRow` 的 `value` 行用 `motionReplacement(value)` | `SharedSettingsCard.kt:217` | 值变更时 4 dp 位移；符合原语语义，保持（但受 S5 约束） | — | 做得好的 |
| 6 | 文案指向不存在的按钮：提示「Open Settings」但界面上没有对应动作 | `APP/ui/SystemStateWarnings.kt:34/46` + `sharednew/src/commonMain/composeResources/values/strings.xml:111` | 要么补动作（与 §5.2 第 11 条同批），要么改文案 | P2 | 新发现 |
| 7 | 英文子页标题在顶栏溢出，导致该边没有标题飞行（中文下正常） | `APP/ui/settings/SettingsScreen.kt:165/171`（C2 结论，标题飞行依赖标题不溢出，见 `GlassTopBar.kt:357-358`） | 顶栏标题区允许两行或缩短英文标题；否则该边应显式登记为「无飞行」 | P3 | 新发现（需真机确认） |
| 8 | 对话框正文滚动无滚动条；设置全族零触感 | `SN/ui/components/glass/CapsuleDialog.kt:321`（`verticalScroll`）；设置族无 `performHapticFeedback` 调用点 | 见 S20；触感按 B2 统一 | P3 | 新发现 |

### 5.4 Wi-Fi 连接向导（`SN/ui/remote/WifiConnectionOverlay.kt`）

| # | 问题 | 证据 | 建议 | 严重度 | 归类 |
|---|---|---|---|---|---|
| 1 | 命名为 Overlay，实际是整页内联状态替换（不经 `GlassOverlayHost`） | 调用点 `WifiRemoteScreen.kt:908`、`WifiRemoteControlScreen.kt:284`（`frame != null ->`）；文件内 `GlassOverlayHost`/`GlassOverlay(` 0 命中；自己 `CompositionLocalProvider(LocalGlassDepth provides …)`（`:368`）与 `sceneShellEndpoint`（`:359`） | 不是缺陷（整页状态不是页内叠层），但命名易误导；建议改名 `WifiConnectionStage` 或在 KDoc 写明「整页状态，非叠层」 | P3 | 新发现 |
| 2 | 该页是唯一同时提供 `LocalGlassDepth +1` 的页面级组件 | `WifiConnectionOverlay.kt:368` | 与 `GlassSurface` 的深度契约并列，需在 cheatsheet §3 记一笔（「整页状态可自建一层玻璃」） | P3 | 新发现 |
| 3 | **系统返回键在连接向导里不记「用户主动取消」** | `WifiRemoteScreen.kt:911-919` 注释「This button is the one way of leaving that is recorded as the user's own request」，`onCancel` 走 `viewModel.disconnectAndExit(userCancelledConnection = true)`；而系统 Back 走页面级 `back`（`:858-869`）→ `viewModel.navigateBack { … }`，**不**置 `userCancelledConnection` | 需核实 ViewModel：若「用户主动断开后不自动重连」（AGENTS / v4 §7）依赖该标记，则 Back 退出会被当成非主动离开，下次进入可能自动重连。建议 Back 在 `shownFrame != null` 时也走 `disconnectAndExit(userCancelledConnection = true)`，或明确记录 Back 与按钮等价 | P2 | 新发现（需核实业务语义） |
| 4 | **照片传输失败从不自动关闭、遥控失败自动关闭**：同一张卡两条路径的关闭规则不同（`!readsCatalog` 才自动关） | `WifiConnectionOverlay.kt:275-280` | 与 §5.9.2 第 5 条同源；统一为「失败后保留卡片直到用户关闭」或都自动关 | P2 | 新发现 |
| 5 | 进行中没有任何遮罩：连接卡后面就是设备页，卡外区域是否仍可操作取决于宿主 → 可能「连接中还能点连接 / ⓘ」 | `WifiConnectionOverlay.kt:281` | 连接中给 scrim 或 `navigationInputGate`；真机验证穿透是否真实发生 | P2 | 新发现（需真机） |
| 6 | `Closing` 状态无动作、无取消、无超时；回退页的断开按钮该帧 `enabled = false` → 关闭卡住时只能靠系统返回 | `WifiConnectionOverlay.kt:580`；`WifiConnectFallbackContent.kt` | 给超时（沿用 30 s 上限）与可点的「取消」 | P2 | 新发现 |
| 7 | **一页两个 snackbar 宿主互不知道对方**：`WifiEntry` 的进入结果挂在根叠层宿主，`WifiManualJoin` 的复制反馈挂在页面自己的宿主，可能同时贴底重叠；前者还画在页内模态对话框之上 | `APP/ui/device/WifiEntry.kt:167-168`；`SN/ui/remote/WifiManualJoin.kt:44/87`；`GlassBackground.kt:102` | 合并到页面级单一宿主，或让后者在根宿主有活动条时不出 | P2 | 新发现 |
| 8 | 手动路径失败后无法原地重试：`OpeningSession` / `JoiningNetwork` 一律映射为叠层，叠层的「取消」与点卡外都 `disconnectAndExit` 回设备页 | `WifiBrowserModel.kt:60-61`；`WifiRemoteScreen.kt:914-920` | 失败卡提供「重试」（不退出工具页） | P2 | 新发现 |
| 9 | 目录读取失败仍闪过约 400 ms 绿色「已连接」 | `WifiBrowserModel.kt:72-74`；`WifiRemoteScreen.kt:988-993` | 读取成功前不出「已连接」态 | P2 | 新发现 |
| 10 | 失败卡动作标签可能没有回调：`actionLabel = mw_connect_grant` 而 `onAppSettings == null`（或 VPN 回调为 null）时，`GlassWarningCard` 收到「标签非空 + 动作为空」 | `WifiConnectFallbackContent.kt:121-123/136-138` | 回调为空时不渲染动作标签 | P2 | 新发现 |
| 11 | `openVpnSettings()` 静默失败：`ActivityNotFoundException` / `SecurityException` 被吞，点「打开 VPN 设置」可能毫无反应 | `APP/ui/device/AndroidWifiRemoteScreen.kt:108-116` | 失败时 Snackbar 提示「此设备没有 VPN 设置页」 | P2 | 新发现 |
| 12 | 「断开」按钮实际是返回（`onDisconnect = onBack`，走返回阶梯：关闭查看器 / 清空选区确认等），文案与行为不完全一致 | `WifiRemoteScreen.kt:1061` | 改文案为「返回」，或改为真断开 + 确认 | P3 | 新发现 |
| 13 | 文案与播报类小问题：自动关闭延时依赖提示文字长度（中英文停留时间不同）；`Failed` 与 `Unsupported` 视觉相同（同图标 + `danger`，共用一个 `motionReplacement` 键）；权限分支与 Wi-Fi 关闭分支互斥（同时成立只给「授予」）；提示卡的 liveRegion 取决于是否同时有失败卡；中断提示在用户已回到本页时仍说「Return to this page and try again」 | `WifiConnectionOverlay.kt:273/418-429/534-543`；`WifiConnectFallbackContent.kt:113-115`；`WifiEntry.kt:183` | 延时按固定值或阅读速度；`Unsupported` 换图标 + 一行说明；两个问题并列显示；两张卡放进同一 live region；中断文案改为「连接被中断，请重试」 | P3 | 新发现 |
| 14 | 布局与动效类小问题：失败后背景可点任意处关闭但卡片无遮罩 / 调暗（只有透明点击区，`hasFallback` 时文案提示被移除但点击仍生效）；每换一种失败重播整组入场动画（`key(frame, …)`）；卡内滚动无滚动条、标题 / 提示无 `maxLines`；`Ready → Closing` 卡高可能跳变 48 dp；`busy` 时引导卡整块消失、进度卡无入场而断开按钮有入场；`manual` 展开状态用 `remember`（旋转后收起但 IP 文本仍在 ViewModel） | `WifiConnectionOverlay.kt:282-291/553-559/527/301-307/311-326/512-523/580`；`WifiConnectFallbackContent.kt:143/206-207/242-243`；`WifiRemoteScreen.kt:1025` | 失败态给 scrim + 明确关闭提示；失败帧之间只换内容不重播入场；用 `ScrollbarLazyColumn`；`Closing` 保留等高占位；引导卡与进度卡同槽 `motionReplacement`；`manual` 改 `rememberSaveable` | P3 | 新发现 |
| 15 | 页面 STOP 即判中断（等权限或启动中切后台 / 锁屏 → `EntryInterrupted`），随后到达的权限结果被丢弃；依赖「系统权限弹窗不触发 ON_STOP」的假设 | `WifiEntry.kt:113-121/140-146` | 真机验证该假设；不成立时改为只在超时 / `onCleared` 时判定中断 | P3 | 新发现（需真机） |
| 16 | IP 输入用 `KeyboardType.Decimal`（部分 IME / 语言区域的小数键是逗号）+ 无输入校验 | `WifiConnectFallbackContent.kt:291/287-298` | 见 §5.9.2 第 12 条；改 `KeyboardType.Ascii` 并即时校验 | P3 | 新发现 |

### 5.5 照片日期列表（`SN/ui/remote/WifiPhotoDates.kt`，282 行，全读）

| # | 问题 | 证据 | 建议 | 严重度 | 归类 |
|---|---|---|---|---|---|
| 1 | **失败态优先级高于已有内容**：任何一次后台照片工作失败/超时都会把已加载的日期列表整屏换成错误页 | 状态优先级 `browser.failed -> Failed` 排第一（`WifiPhotoDates.kt:120-125`）；而 `failed` 由 `WifiRemoteController.kt:1500/1511/1524` 在异常/超时/取消时直接 `photoBrowser.copy(failed = true)`，**不清空 `dates`** | `failed` 只在 `dates.isEmpty()` 时接管；有内容时保留列表，改用顶部非阻塞提示（`GlassSnackbarHost` 或状态条）+ 「重新读取」 | P2 | 新发现 |
| 2 | 状态切换用单槽 `motionReplacement(content)`（`:126`）——做得好，但同一槽里 Loading 与 Empty 的视觉差异只有图标+文案 | `:138-148` | 保持；建议给 Empty 加一句「相机里没有照片」以外的引导（例如检查相机是否处于回放模式），需产品确认 | P3 | 新发现 |
| 3 | 魔法值：`widthIn(max = 480.dp)`（`CenteredMessage`，`:254`）、`widthIn(max = 640.dp)`（近方形限宽，`:165`）、封面占位 `textMuted.copy(alpha = 0.14f)`（`:215`） | 同左；E 报告把 `640` 列入 23 个一次性 dp | 进 `AlphaDimens`（`messageMaxWidth`/`nearSquareMaxWidth`）与语义 alpha 令牌 | P3 | 新发现 |
| 4 | 计数文案 `maxLines = 1` + 省略号（`:238-242`），200% 字号下「N 张」可能被截断 | 同左 | 去掉 `maxLines` 或改为 `TextOverflow.Visible` + 允许换行 | P3 | 新发现 |
| 5 | 行点击没有 `onClickLabel`（`GlassSurface(onClick = { onOpen(group.key) })`，`:199`），而设备清单磁贴有（`SharedDeviceList.kt` 的 `q_list_open_device`） | 同左 | 补 `onClickLabel = stringResource(Res.string.wifi_remote_dates_open)`，与清单磁贴一致 | P3 | 新发现 |
| 6 | 副标题已按上一轮决定去掉「今天/昨天」，只留星期（`:94-99` 注释） | 同左 | 保持（对应 audit §2-5） | — | 既有决定 |

### 5.6 照片网格（`SN/ui/remote/WifiPhotoBrowser.kt`，992 行，分段读 `:211-236`、`:370-489`、`:884-931`）

| # | 问题 | 证据 | 建议 | 严重度 | 归类 |
|---|---|---|---|---|---|
| 1 | **同 5.5 第 1 条**：`showGrid = !datesScreen && !browser.failed && captures.isNotEmpty()`（`:236`）→ 刷新失败会隐藏已加载的网格 | `:236`、`:390-395`（message 优先级 `failed` 第一）、`WifiRemoteController.kt:1500/1524` | 同 5.5 第 1 条；有内容时保留网格 + 顶部提示 | P2 | 新发现 |
| 2 | 网格是自建 `LazyVerticalGrid`，无滚动条、无叠层焦点层 | `:426-438` | 见 S17 | P3 | 新发现 |
| 3 | 页脚遮罩用 `scrim.copy(alpha = 0.28f)`（`:479`），与 `AlphaColors.scrim`（32%/52%）形成第二套遮罩透明度 | `:478-480` | 收敛为令牌（`scrim` 或新增 `footerScrim`），不要在调用点改 alpha | P3 | 新发现 |
| 4 | 网格圆角与列数由 `gridSize.cornerDp` / `minTileDp` 动态给出（`:425/429`），`RoundedCornerShape(gridSize.cornerDp.dp)` 是裸 dp | `:425` | 把三档网格尺寸（含圆角）定义成 `AlphaDimens` 里的一组值，避免页面里出现裸 dp | P3 | 新发现 |
| 5 | 顶部进度线 `GlassProgressLinear` 覆盖顶栏下沿、不占位（`:465-467`）；日期 ↔ 网格用 `key(datesScreen)` + `MotionEnter(shiftX = AnchorShift * direction)`（`:373-378`），退场瞬时 | 同左 | 保持（符合「真实进度瞬时」「离开永不动画」） | — | 做得好的 |
| 6 | 「全部已保存」态给了「显示全部」动作（`:393/410/418`），空态无动作 | 同左 | 保持 | — | 做得好的 |

### 5.7 关于 / 日志（`APP/ui/about/AboutScreen.kt` 169 行、`SN/ui/logs/SharedLogViewerScreen.kt` 269 行，均全读）

| # | 问题 | 证据 | 建议 | 严重度 | 归类 |
|---|---|---|---|---|---|
| 1 | **「复制全部」名不副实，且截断提示是死分支**：页面只拿到最近 200 条日志，而复制上限是 2000 条 | `SN/ui/logs/SharedLogViewerScreen.kt:138-145`（`buildLogClipboardText(logs)` → `snackbar.show(if (payload.truncated) copiedLatest else copiedAll)`）；`LogClipboardText.kt:4/21`（`LOG_COPY_MAX_ENTRIES = 2000`，`truncated = displayedLogs.size > maxEntries`）；`database/logging/LogRepository.kt:40-41`（`getRecentLogs(limit: Int = 200)`）→ `200 > 2000` 恒为 false，`m9_logs_copied_latest` 永不显示 | 二选一：①把复制上限降到与显示一致（200）并把按钮文案改成「复制最近 200 条」；②复制时改为直接取 `getRecentLogs(limit = 2000)`，让「全部」与截断提示都成立。涉及：`SharedLogViewerScreen.kt`、`LogClipboardText.kt`、文案 `m9_logs_copy` / `m9_logs_copied_latest` | P3 | 新发现 |
| 2 | 关于页的入口分组不一致：「隐私」入口是卡片外的裸行，「GPL 全文」「开源许可」在卡片内 | `APP/ui/about/AboutScreen.kt:121-129`（两张 `SharedSettingsNavRow` 在 `GlassCard` 内）vs `:138-142`（隐私 `SharedSettingsNavRow` 独立于任何卡片） | 把隐私入口并入「许可」卡片，或把三张入口统一放到一张卡片里 | P3 | 新发现 |
| 3 | 日志级别选择器用 `keyboard_arrow_right` 旋转 ±90° 充当下拉箭头 | `SharedLogViewerScreen.kt:219-227`（`Icon(keyboard_arrow_right_24px)` + `.motionReplacement(expanded).rotate(if (expanded) -90f else 90f)`） | 换用向下/向上的 chevron 图标（或 `GlassSegmented` 直接平铺 5 档），避免「右箭头旋转」这种隐喻混用 | P3 | 新发现 |
| 4 | 日志页做得好：顶栏只有「复制全部」一个动作（符合 v5 §10）、`BackdropPause("logs")`、空态与日志共用一个槽 `motionReplacement(empty)`、复制反馈用页内 `GlassSnackbarHost` 并按 snackbar 高度留出滚动余量 | `SharedLogViewerScreen.kt:112/132-148/150/166/177-180` | 保持 | — | 做得好的 |
| 5 | 日志级别选择器语义完整：`role = Role.DropdownList` + `stateDescription = value`，值文本 `clearAndSetSemantics {}` 避免重复朗读 | `SharedLogViewerScreen.kt:198-201/217` | 保持（可作为其它「行内选择器」的模板） | — | 做得好的 |
| 6 | 关于页做得好：`rememberSceneTitleEndpoint(sceneKey, title, enabled = !scrolled)` + `sceneBodySettle` 参与标题飞行；赞助按钮 `CapsuleRole.Tonal` 且正文标明受益人为上游作者 | `AboutScreen.kt:84/91/93/147-152` | 保持 | — | 做得好的 |
| 7 | 产品名硬编码 `Text(text = "AlphaGPS")` | `AboutScreen.kt:98` | 可接受（品牌名不需本地化），但与全站 `stringResource` 风格不一致；若要统一可加 `app_name` 资源 | P3 | 新发现（低） |

### 5.8 权限 / 欢迎（`SN/ui/permissions/SharedPermissionContent.kt` 251 行、`SN/ui/welcome/SharedWelcomeScreen.kt` 249 行，均全读）

| # | 问题 | 证据 | 建议 | 严重度 | 归类 |
|---|---|---|---|---|---|
| 1 | **同一动作两种按钮角色**：「打开应用设置」在位置权限页是默认 Primary，在蓝牙权限页是 Secondary | `SharedPermissionContent.kt:127`（`CapsuleButton(text = app_settings, onClick = onOpenAppSettings)`，默认 Primary）vs `:170-174`（同文案 + `role = CapsuleRole.Secondary`） | 统一为 Secondary（它是次要出口，主操作是「授予」）；顺便把 `app_settings` 按钮抽成一个内部组件 | P3 | 新发现 |
| 2 | 权限页形态与其它页面不同：自建 `GlassBackground` + `widthIn(max = 560.dp)`，没有 `GlassPageScaffold` / `GlassTopBar` / 返回按钮，也没有 `BackdropPause` | `SharedPermissionContent.kt:182-204`（`PermissionPage`） | 形态本身合理（全屏引导、不该有返回），但应在 cheatsheet 里写明「权限/欢迎是允许的例外」，避免被当作漏用顶栏 | P3 | 新发现（文档） |
| 3 | 欢迎页底部主按钮在最后一页切换文案时是瞬时换字，而设备页/设置页的同槽内容替换都走 `motionReplacement` | `SharedWelcomeScreen.kt:168-171`（`text = stringResource(if (lastPage) … else …)`，无动效） | 给文案外包一层 `motionReplacement(lastPage)`，与全站「同槽原位过渡」一致 | P3 | 新发现 |
| 4 | 欢迎页页点 `WelcomeDot` 固定 `width(28.dp).height(8.dp)`，不随字号缩放；`Canvas` 无 `contentDescription` | `SharedWelcomeScreen.kt:191`（页码信息由 pager 的 `stateDescription` 提供，读屏可接受） | 保持；仅记录「大字号下页点不放大」为已知取舍 | P3 | 已知未做（低） |
| 5 | 做得好：权限步骤卡用 `Box(heightIn(min = minTouchTarget).motionReplacement(granted))` 在「授予按钮」与 `StatusBadge(Success)` 之间原位切换，状态变化不跳布局 | `SharedPermissionContent.kt:226-237` | 保持（可作为其它「按钮 ↔ 状态徽标」原位替换的模板） | — | 做得好的 |
| 6 | 做得好：欢迎页每页 `GlassCard` 配 `verticalScroll` + `Arrangement.Center`，大字号下内容超高仍可滚动；标题带 `semantics { heading() }` | `SharedWelcomeScreen.kt:206-209/234` | 保持 | — | 做得好的 |
| 7 | **「重新显示欢迎页」在下次回前台就触发并清栈**（不是下次冷启动）：每次 `RESUMED` 都检查 `isFirstLaunch` 并 `resetBackStackTo(Welcome)` | 我已核实 `APP/ui/MainActivity.kt:277-287`（`LaunchedEffect(lifecycleState) { … RESUMED -> if (PreferencesManager.isFirstLaunch(context)) resetBackStackTo(AppDestination.Welcome) }`）；标志在欢迎页完成时清除（`:340`） | 用户在设置里点完「重新显示欢迎页」后只要切一次后台再回来就会被清栈跳走；改为只在冷启动判定，或点完立即跳转 | P3 | 新发现 |
| 8 | `BluetoothConnectPermissionGate` 全仓无调用（死代码） | `APP/ui/PermissionBox.kt:227-264`（C2 结论） | 删除或接线 | P3 | 新发现 |
| 9 | 多条权限描述被拼进单数句；授权结果无 `liveRegion` | `SN/ui/permissions/SharedPermissionContent.kt:73-76`、`:243-251`（C2 结论） | 文案改为「需要以下权限：…」；授权结果用 `liveRegion` 播报（见 S20） | P3 | 新发现 |

### 5.9 预览 / 遥控（依据 C2 领域摘要 + 我对关键条目的逐条复核）

> 复核说明：下表标「已核实」的条目我读过原文；其余为 C2 摘要结论，未逐行核对，按 P2/P3 处理。

#### 5.9.1 照片预览 + 详情抽屉（`SN/ui/remote/WifiPhotoViewer.kt` 2068 行）

| # | 问题 | 证据 | 建议 | 严重度 | 归类 |
|---|---|---|---|---|---|
| 1 | 详情抽屉用 `Animatable.animateTo`，不响应「中途移除动画」（同文件缩放路径 `918-920` 做了处理，抽屉没做） | `WifiPhotoViewer.kt:1229-1236`（C2；与 D 的定位一致） | 与 S5 一并处理：抽屉改走 `animate*AsState` 或显式列为例外 | P2 | 新发现 |
| 2 | 抽屉是自绘面板而非 `GlassBottomSheet(opaque = true)`：缺 `dismiss(closeLabel)` 无障碍动作、缺 `modalPanelFocus`、无拖拽把手；关闭手势是 40 dp 阈值一次性播放 200 ms 退场，不跟手 | `WifiPhotoViewer.kt:1264-1336`、`:1348-1364`（C2）；对照 `GlassBottomSheet.kt:94-99/101/108-127` | 把手势改成 `draggable` + `dragBy` + `settleDrag`（motion 规格的「手势跟随」），并补 `dismiss` 动作与 `modalPanelFocus` | P2 | 新发现 |
| 3 | **「已保存」用禁用按钮表达状态**（`enabled = false, onClick = {}`），而同一状态在别处用 `InfoTag` | `WifiPhotoViewer.kt:1745-1750`（已核实）vs `:1791-1795`（C2） | 状态一律用 `StatusBadge` / `InfoTag`；「已保存」保留在原槽但换成状态徽标 | P2 | 新发现 |
| 4 | 下载进度 `(fraction * 100).toInt()` 截断：最后 1% 不可见，完成时直接切到「已保存」 | `WifiPhotoViewer.kt:1874`（已核实：`stringResource(Res.string.m7_viewer_downloading, "${(fraction * 100).toInt()}%")`） | 用 `roundToInt()`，或至少在 `fraction >= 1f` 时显示 100% | P3 | 新发现 |
| 5 | 整句原因塞进单行按钮文字（英文必被省略），读屏读全文而视觉读不到 | `WifiPhotoViewer.kt:1764-1774` + `wifi_remote_download_too_large`（C2） | 按 cheatsheet §7 层级 3：原因用 `GlassWarningCard` 或行内 Caption，按钮只留动作 | P2 | 新发现 |
| 6 | 抽屉时长双源：常量 `VIEWER_DETAILS_ENTER_MILLIS = 280` / `EXIT = 200` 与 `MotionTokens.spec(Pace.Long / Pace.Medium)` 各写一份 | `WifiPhotoViewer.kt:1214-1215` vs `:1233`/`:1235`（C2） | 常量改为从 `MotionTokens` 派生（`MotionTokens.LongMs`），避免两套数值漂移 | P3 | 新发现 |
| 7 | 抽屉与侧面板用 `verticalScroll(rememberScrollState())` 而非 `ScrollbarLazyColumn` | `WifiPhotoViewer.kt:1326`、`:1547`（C2；`GlassBottomSheet.kt:129` 同类） | 换成 `ScrollbarLazyColumn`（叠层系统能看到焦点组） | P3 | 新发现 |
| 8 | 详情行固定 `height(DetailRowHeight)` 24 dp 承载 `AlphaType.Label`（行高 20 sp）→ fontScale ≥ 1.25 裁字；标签 `maxLines = 1` 无 overflow | `WifiPhotoViewer.kt:1495` + `:1369`（C2） | 行高改 `heightIn(min = 24.dp)`，允许大字号换行 | P3 | 新发现 |
| 9 | 同一文件名被顶栏标题、照片节点 `contentDescription`、胶片条当前项三处朗读；胶片条当前项是「已禁用按钮」+ `selected = true` | `WifiPhotoViewer.kt:958-959`、`:811-815`、`:1979-1984`、`:1982`（C2） | 照片节点与胶片条当前项不再重复给文件名（顶栏已有）；当前项用 `selected` 语义而非禁用按钮 | P3 | 新发现 |
| 10 | 预览页全族无触感与声音：翻页、双击缩放、抽屉开合、下载完成、传输失败 | C2 §1.3 | 至少「下载完成 / 传输失败」给一次受 `hapticsEnabled` 门控的触感（见 S2 / I1） | P3 | 新发现 |
| 11 | 预览页依赖祖先 `WifiRemoteScreen.kt:877` 的叠层宿主（`ViewerStage.kt:22-26` 不提供，`WifiPhotoViewer.kt:573-575` 注释自认） | C2 第 15 条 | 记录为耦合（非缺陷）：预览页不能脱离 `WifiRemoteScreen` 复用；建议在注释里写明前置条件 | P3 | 记录 |

#### 5.9.2 遥控 + 参数面板（`SN/ui/remote/WifiRemoteControlScreen.kt` 888 行、`WifiRemoteParametersSheet.kt` 948 行）

| # | 问题 | 证据 | 建议 | 严重度 | 归类 |
|---|---|---|---|---|---|
| 1 | **`BackdropPause("more_settings")` 写在 `if (!visible) return` 之后**：面板不可见时整个 composable 直接返回，暂停随之解除；需确认面板退场动画期间背景是否已恢复运行（甚至退场动画是否被截断） | `WifiRemoteParametersSheet.kt:746-747`（已核实：`if (!visible) return` / `BackdropPause("more_settings")` / `GlassBottomSheet(visible = visible, …)`） | 把 `BackdropPause` 移到早退之前，或由 `GlassBottomSheet` 内部在退场期间持有暂停 | P2 | 新发现（需真机确认退场是否被截断） |
| 2 | 实时读数（`Heading`、`maxLines = 1`、无 overflow）居中叠在含 `CapsuleSize.Small` 按钮的标题行上，长值会压到「快速复位 / 完成」 | `WifiRemoteParametersSheet.kt:598-604`（已核实）+ `:594-596`（C2） | 读数与按钮分行，或给读数 `widthIn` + 省略号并让按钮优先 | P2 | 新发现 |
| 3 | 标尺项逐个可聚焦、无 `selected` / adjustable 语义；读数不是 liveRegion → 读屏用户拖动拨盘得不到播报 | `WifiRemoteParametersSheet.kt:616-656`（C2） | 拨盘整体给 `Role.Slider` + `stateDescription`，读数挂 `liveRegion = Polite` | P2 | 新发现 |
| 4 | 当前值不在选项列表时 `coerceAtLeast(0)` → 显示第 0 项而非真实值 | `WifiRemoteParametersSheet.kt:448`（C2） | 越界时显示原始值（并给「不支持」提示），不要静默落到第 0 项 | P2 | 新发现 |
| 5 | 失败覆层的关闭动作结果不同：遥控路径停在回退重试页（`failureDismissed = true`），浏览路径直接退出整页（`close`） | `WifiConnectionOverlay.kt:275-291` + `WifiRemoteControlScreen.kt:293-295` + `WifiRemoteScreen.kt:920`（C2） | 同一张覆层的「关闭」应有一致结果；若业务上必须不同，在覆层上用不同按钮文案区分 | P2 | 新发现 |
| 6 | 遥控顶行没有 `GlassTopBar`：两个胶囊 + 两个圆钮在 360 dp 下挤压相机名 | `WifiRemoteControlScreen.kt:571-656`（C2） | 顶行改用 `GlassTopBar`（动作收进动作槽），相机名走标题岛 | P2 | 新发现 |
| 7 | 快门触感在 `onClick`（抬起）触发且只有一种类型；拍摄成功 / 未确认 / 被拒无差异化反馈；全族无声音 | `WifiRemoteControlScreen.kt:794`、`BleShutterScreen.kt:223`（C2） | 触感移到按下瞬间（`interactionSource` 的 press），并按结果给不同强度/类型 | P3 | 新发现 |
| 8 | `GlassShutterButton` 按压期间按钮读作「已停用」，每次拍照语义状态抖动（启用→停用→启用） | `SN/ui/components/glass/GlassShutterButton.kt:95-102`（C2） | 按压期间保持 `Role.Button`，把「按下」放进 `stateDescription` 或用 `progressSemantics` | P3 | 新发现 |
| 9 | 拨盘与拍摄控件互换只有 4 dp 入场位移，快门瞬间消失无退场；「完成」后未读到焦点归还 | `WifiRemoteControlScreen.kt:432`、`:502`、`:441-444`、`:511-514`（C2） | 互换用 `motionReplacement` 成对进出；完成后把焦点还给触发控件 | P3 | 新发现 |
| 10 | 手动加入页把相机 Wi-Fi 密码明文显示在只读 `GlassTextField`（无遮罩、无 password 语义），带复制按钮 | `SN/ui/remote/WifiManualJoin.kt:91-106`（已核实：`GlassTextField(value, onValueChange = {}, readOnly = true, label, trailing = 复制按钮)`，无 `visualTransformation`） | 加「显示/隐藏」切换（默认遮罩）；若确为有意（用户需要照抄到系统设置），在注释与规格里写明 | P3 | 新发现（需所有者确认是否有意） |
| 11 | IP 输入无即时校验，非法地址要到连接失败后才提示 | `WifiConnectFallbackContent.kt:287-298`（C2） | 输入时做 IPv4 格式校验并给行内 Caption | P3 | 新发现 |
| 12 | EV 紧凑显示用 `removeSuffix(" EV")` 裁剪格式化字符串，依赖显示值的英文后缀 | `WifiRemoteParametersSheet.kt:198`（C2） | 从数值与单位分离的数据结构生成显示值，不依赖字符串后缀 | P3 | 新发现 |
| 13 | `rememberTextMeasurer()` 未 `remember`，且拨盘随 `centeredIndex` 每帧重组 → 拖动时逐帧测字（性能疑点）；预览页 `ViewerActionRow` 同类 | `WifiRemoteParametersSheet.kt:571`、`WifiPhotoViewer.kt:1576-1586`（C2） | `remember` 测量器并按 `parts` 缓存测量结果 | P3 | 新发现 |
| 14 | 不可写格无「只读」语义且不可聚焦；写入中以进度环替换数值，无 `stateDescription`；只读条只显示值不显示属性名 | `WifiRemoteParametersSheet.kt:365-379`、`:410-412`、`:268-316`（C2） | 只读格给 `contentDescription = "属性名 值（只读）"`，写入中给 `stateDescription` | P3 | 新发现 |
| 15 | 禁用原因重复出现在两张卡下，无 liveRegion，按钮自身不携带原因 | `RemoteControlChooserScreen.kt:143-158`（C2） | 原因只在按钮的 `stateDescription` 给一次 | P3 | 新发现 |

### 5.10 许可 / 隐私 / 帮助 / 排障 / 配对（依据 C2 族 4 / 5 / 7；这些文件我本人未读，均为 C2 结论）

| # | 问题 | 证据 | 建议 | 严重度 | 归类 |
|---|---|---|---|---|---|
| 1 | 许可全文读取中空白、未知 id 永久空白（无错误态、无重试） | `APP/ui/about/LicensesScreen.kt:60-63`、`:94` | 三态齐备：加载 / 成功 / 失败（失败给「重试」）；未知 id 给「未找到该许可」 | P2 | 新发现 |
| 2 | 关于 / 许可 / 隐私四页无进场动效（与其它二级页的 `MotionEnter` 不一致） | C2 族 4 | 与全站二级页统一（`MotionEnter(settled)`） | P3 | 新发现 |
| 3 | 外链失败静默（`openUri` / `startActivity` 无保护） | `APP/ui/about/AboutComponents.kt:83`、`SN/ui/help/TroubleshootingGuideScreen.kt:376` | 见 S20：统一 `openExternal(uri)` 助手 | P2 | 新发现 |
| 4 | `guide_intro`（「Tap here…」）被当成指南页自己的导语显示 | `SN/ui/help/TroubleshootingGuideScreen.kt:259-265` | 该文案只属于入口卡；指南页用独立导语或隐藏 | P2 | 新发现 |
| 5 | 帮助文案仍说日志在「顶部菜单」（已过期，实际在设置 → 帮助与诊断） | `sharednew/src/commonMain/composeResources/values/strings.xml:126` | 同步文案（en + zh-rCN） | P3 | 新发现 |
| 6 | 配对弹窗：同一 `CapsuleDialog` 承载 9 个视图，只靠 4 dp 位移切换、无播报 | `APP/ui/pairing/PairingDialog.kt:148`、`:169` | 视图切换用 `motionReplacement` + `liveRegion`（配对步骤变化必须播报） | P2 | 新发现 |
| 7 | 配对 `Unavailable` 视图的 Cancel 与 OK 同效（两个按钮做同一件事） | `APP/ui/pairing/PairingDialog.kt:142` | 只留一个动作，或让 Cancel 真正取消 | P2 | 新发现 |
| 8 | 60 s 配对转圈无倒计时、无超时提示；handoff 阶段完全模态且无超时 | `APP/ui/pairing/PairingManager.kt:257-269`、`:308` | 显示剩余时间；超时给明确失败态与重试 | P2 | 新发现 |
| 9 | 存在第二个同标题的「Pairing Failed」对话框（与 §5.2 第 20 条同一处） | `APP/ui/device/CameraDeviceManager.kt:670-712` | 合并为一个失败对话框，避免两个同标题模态 | P3 | 新发现 |
| 10 | 日志页把 200 条日志放进一个非懒加载 `Text` | `SN/ui/logs/SharedLogViewerScreen.kt:168-173` | **我判断不是问题**：`getRecentLogs(limit = 200)` 已封顶（`LogRepository.kt:40-41`），200 条单 `Text` 可接受；若将来提高上限再改懒加载 | P3 | 已评估（非缺陷） |

---

## 6. 动效专项与交互专项

### 6.1 动效专项

问题清单：

1. **跨层耦合**：背景 fps 档位 → 顶栏材质 + 顶栏形变（`GlassTopBar.kt:204-208/330/408/460`）——S1。
2. **协程动画不响应中途移除动画**（S5，D 已逐点定位）：`motionReplacement`（`AlphaMotion.kt:174-176`）、全部叠层（`AlphaOverlayMotion.kt:84-103`）、照片飞行（`PhotoFlight.kt:240-246`）、预览页缩放与交叉淡入（`WifiPhotoViewer.kt:899-920`、`:1685-1717`）都走 `Animatable.animateTo` / 挂起 `animate`；**详情抽屉完全不读 `LocalMotionPolicy`**（`WifiPhotoViewer.kt:1229-1242`）。全树只有 `SceneTransition`（`:269-273`）与 `BackdropClock` 每帧重读倍率。开始前移除动画全部瞬时（合规），中途不响应（不合规）。守卫不查、无直接测试。
3. **同类操作不同动效**：
   - 设备页两个入口按钮，一个 `MotionEnter` 一个无（`DeviceDetailScreen.kt:329` vs `:346`）。
   - 设置 6 条导航行，3 条标题飞行、3 条整页滑动（`SettingsScreen.kt:181-191` vs `:214-218`）。
   - 顶栏长标题在展开/收拢之间瞬时跳变（`GlassTopBar.kt:357-358`），短标题 200 ms 形变——同一控件两种行为，取决于文案长度。
   - 大字号下顶栏折叠完全瞬时且标题岛下移（`GlassTopBar.kt:302-303/327`），与 200 ms 形变并存。
4. **不同操作同动效**：所有「同一位置换内容」都是 120 ms / 4 dp（`motionReplacement`），包括设备状态卡的 8 条状态行、设置行的值、机身角标、连接向导步骤——语义上「状态变化」与「内容替换」共用一个原语，可接受，但值得在 motion 规格里写明「状态类替换也用 120 ms」。
5. **时长语义分工**（120 按压/替换、200 形变/页内出现/弹出、280 推进/高面板进入）实际执行一致；`MotionTokensTest.kt:11-13` 守住了数值。
6. **「移除动画」等效表达**：7 处测试守护；唯一缺口是 S5 的两个协程原语。
7. **性能降级对体验的影响**：20→12 需 2 个 bad 窗口（`BackdropPerfPolicy`）、12→0 再 2 个、120 s 冷却试播——策略完备；但 12 fps 档会连带改变顶栏材质（S1），这是降级体验里最突兀的一处。
8. **背景暂停点**：12 处 `BackdropPause`（照片、取景、快门、日志、帮助正文、排障正文、隐私、参数面板、照片浏览），隐私页由 `HelpScreen.kt:192-193` 包裹覆盖（已核实，非缺口）；设备页/清单/设置不暂停（符合规格）。
9. **「返回」有三种曲线**（D）：标题 / 外壳飞行用 `Regular`（`SceneTransition.kt:261`、`:278`），导航弹出 / 叠层 / 照片 / 抽屉用 `Leaving`，`MotionEnter` 与 FAQ 收起瞬时。语义上都是「离开」，曲线不统一。
10. **「替换」有三种视觉**（D）：`motionReplacement` = 4 dp 位移不淡入 120 ms；Snackbar 换新 = 滑入 200 ms + 淡出 120 ms（`GlassSnackbar.kt:263`、`:287-289`）；预览页下载槽 = 交叉淡入 120 ms（`WifiPhotoViewer.kt:899-920`、`:1685-1717`）。同一类「同槽换内容」有三种观感。
11. **入场位移没有命名角色**（D）：`AnchorShift` 8 dp ×32、`PanelShift` 12 dp ×4、0 dp ×2、横向 ×1、`shiftFromEnd` ×2，另有 1 处手写（`WifiRemoteControlScreen.kt:373-379`）。位移量靠「调用点传哪个常量」而不是「组件角色」决定。
12. **「保持瞬时」的门控不统一**（D）：6 处 `animateScrollTo*` 只有 1 处按策略分支（`TroubleshootingGuideScreen.kt:235-242` 有分支；`WifiPhotoViewer.kt:391`/`:471`、`WifiRemoteParametersSheet.kt:499`/`:649`、`SharedWelcomeScreen.kt:174` 无）；同文件混用 `.reduced` 与 `.animate`；**蓝牙信号弧对状态值做 200 ms 插值**（`DeviceStatusVisuals.kt:74-81`）——与「状态色 / 实时帧保持瞬时」冲突。
13. **危险对话框与非危险对话框动效完全相同**（D）：`destructive` 只改枢轴，时长 / 曲线 / 缩放 / 退场 / 遮罩都一样（`CapsuleDialog.kt:246-250`）。「危险」在视觉上没有被强调（图标颜色已区分）。
14. **离场页的 `onDispose` 时机随动画开关变化**（D）：没有业务回调等动画（0 处 `awaitCompletion`），但离场页会保持组合到转场结束，其 `onDispose` 在有 / 无动画两种模式下时机不同。属结构性风险，需在 `AlphaNavDisplay` 注释里写明「转场期间不保证 `onDispose` 时机」。
15. **帧值读取的灰区 4 处**（D）：两处在放置阶段读（顶栏岛 `GlassTopBar.kt:416-420`、叠层按压 `AlphaOverlayMotion.kt:262-275`），两处在组合路径读离散的 `fpsCap`（见 S1）。均未在 composable 函数体里读连续帧值。
16. **`BackdropClock.setLowRam` 生产未接线**（D）：只有测试调用（`BackdropClock.kt:101-104`），行为等价（`updatePlayback` 里已 `minOf(cap, 12)`），属冗余 API。
17. **原语覆盖度**（D）：`MotionEnter` 41 处、`motionReplacement` 61 处占绝大多数；`motionPress` 只被 3 个组件直接接；`captureShell` 仅 3 处；APP 层无裸原语调用——覆盖度本身没问题，问题是上面 9–13 的语义一致性。

建议统一规则（写进 `docs/design/motion/README.md`）：

- R1 帧率档位只影响背景动画本身，不得改变前景材质与前景动效（`frameCap` 不得进入 `GlassTopBar` / 其它前景组件）。
- R2 任何「需要响应中途移除动画」的动画必须能在运行中重新读取 `MotionDurationScale`；协程动画（`Animatable.animateTo` / `animate`）要么改为 `animate*AsState`，要么在规格里显式列为例外并配测试。详情抽屉必须读 `LocalMotionPolicy`。
- R3 同一组并列的入口/按钮入场动效必须一致（同组同进同退）。
- R4 顶栏形变不得因文案长度或字号退化为瞬时跳变；长标题应缩放或换行后仍走 200 ms 形变（若做不到，规格里写明「大字号/长标题不做形变」并给视觉等价物）。
- R5 跨页转场：同一层级（设置总览的每一行、帮助的每一行）必须同为标题飞行或同为整页滑动。
- R6 「离开」统一用 `Leaving` 曲线：标题 / 外壳飞行与导航弹出、叠层、照片、抽屉同一曲线；若要保留差异，必须在规格里按「跨页飞行 / 页内退出」写明分工。
- R7 「同槽换内容」只有两种允许的视觉：位移 4 dp（`motionReplacement`）或交叉淡入；Snackbar 的滑入 + 淡出要在规格里单列，不要让第三种无声出现。
- R8 入场位移按**组件角色**取值（卡片行 8 dp、面板 12 dp、整页 0 dp），在 `MotionTokens` 里给每个角色一个名字，调用点不再自己挑常量；手写位移一律禁止（守卫可查 `translationY =` 里的裸 dp）。
- R9 「保持瞬时」清单要落到守卫：`animateScrollTo*`、状态值插值（信号弧 / 状态色 / 进度）必须按 `LocalMotionPolicy` 分支；新增一条守卫规则禁止对 `DeviceStatusVisuals` 之类的状态派生值做 `animate*AsState`。
- R10 危险对话框的入场 / 退场应有可感知的差异（至少退场更快或带不同的锚点），否则「危险」只体现在颜色上。

### 6.2 交互专项

问题清单：

1. **触感**：3 类操作 + 1 处未门控 + 大量无触感——S2。
2. **读屏**：
   - 设备状态卡 live region 噪音（S3）。
   - 清单 `StatusDot` 与文字重复朗读（`SharedDeviceList.kt:313-316`）。
   - 顶栏 `titleHit` 是无语义的点击吞掉区（`GlassTopBar.kt:332-337`）——对读屏无害，但键盘/方向键用户会困惑「标题区为什么能聚焦却无角色」；建议加 `Role.Button` + label 或去掉。
3. **可达性（≥48 dp）**：B 扫描未发现违规；`CapsuleSize.Small` 用 `minimumInteractiveComponentSize()` 保住 48 dp；ⓘ/✕ 均为 48 dp。
4. **破坏性确认**：3 处 `destructive = true`（`DeviceInfoDialogs.kt:233/249`、`WifiRemoteScreen.kt:890`），符合 cheatsheet §7 第 4 级；`ResetWelcomeButton`（`AppControlsRows.kt:103`）无确认但风险低。
5. **输入与选择控件**：行级 `toggleable`/`selectable` + 控件只显示（`SharedSettingsCard.kt:102-113`、`SharedRadioOption`）；`GlassTextField` 强制 label/placeholder（cheatsheet §4）。
6. **加载 / 空 / 错误**：设备页（状态卡 + 指标条 + 等待条）、清单（未配对/写入被禁用两行 `MotionEnter`）、连接向导（步骤 + 失败原因）都有明确呈现；照片侧的加载/空/中断由 C1 覆盖。
7. **窗口类别**：A/B/C 三档由 `windowClassOf` 统一；**B（近方形）无页面级布局测试**（F），`AdaptiveLayoutTest` 只压 320↔1024 dp 不压 C 矮窗。
8. **大字体**：顶栏（瞬时折叠 + 岛下移）、`CapsuleButton`（单行截断）、设备页（`fontScale > 1.25` 逐行排列 + 恢复按钮换行）——只有设备页达标。

建议统一规则：

- I1 触感清单化：把「哪些操作有触感」写进 v5，并保证每一处 `performHapticFeedback` 都受同一个 `hapticsEnabled` 门控（加守卫或封装成 `rememberAppHaptics()`）。
- I2 live region 只覆盖「用户需要被告知的状态变化」那一个节点，不覆盖含时间戳/相对时间的整块区域。
- I3 语义去重：装饰性状态图标（点、环、徽标）不单独给 `contentDescription`，除非它是唯一信息源。
- I4 200% 字号验收清单：所有可点控件的文案在 200% 下要么完整显示、要么整页滚动可达，不允许截断（`CapsuleButton` 默认值需改）。

---

## 7. 挑战既有决定（需所有者确认）

无。

（本轮没有发现需要重议所有者决定的问题。两处曾被怀疑的项经核实属于文档已声明的决定：`CapsuleDialog` 无宿主时只记日志不渲染（cheatsheet §0.2）；`Scaffold` + `containerColor = Color.Transparent` 不在 AGENTS 禁止列表内。）

### 7.1 需要所有者确认的**事实问题**（不是决定，但结论取决于业务意图）

1. **手动加入页明文显示相机 Wi-Fi 密码**（`SN/ui/remote/WifiManualJoin.kt:91-106`，已核实无 `visualTransformation`）：若为有意（用户需要照抄到系统 Wi-Fi 设置），请写进规格；否则按 B15 加遮罩切换。
2. **连接向导里系统 Back 不置 `userCancelledConnection`**（`SN/ui/remote/WifiRemoteScreen.kt:870-874` vs `:914-919`）：注释称「取消」按钮是唯一被记为用户主动请求的离开方式——这是有意区分，还是 Back 路径漏记？
3. **「复制全部」实际只复制最近 200 条**（`LogRepository.kt:40-41` vs `LogClipboardText.kt:4`）：显示与复制都封顶 200 条是刻意的一致，还是复制本应取更多？
4. **参数面板 `BackdropPause` 写在 `if (!visible) return` 之后**（`WifiRemoteParametersSheet.kt:746-747`）：面板退场动画是否因此被截断（背景已恢复运行 / 面板无退场）？需真机确认后决定是改位置还是改宿主。
5. **遥控顶行不用 `GlassTopBar`**（`WifiRemoteControlScreen.kt:571-656`）：motion 规格允许照片/取景面自绘顶栏——遥控取景页是否在豁免范围内？

---

## 8. 建议落地顺序（分批，文件互不重叠；作为所有者写入 `docs/todo.md` 的候选）

| 批 | 内容 | 涉及文件 | 一句话验收标准 |
|---|---|---|---|
| B1 | 顶栏与背景帧率解耦 | `SN/ui/components/glass/GlassTopBar.kt`、`SN/ui/components/motion/BackdropClock.kt`（仅低内存档注释）、`docs/design/motion/README.md` | 在 12 fps 与 0 fps 档下，顶栏标题岛与圆形按钮的模糊状态与 20 fps 档一致，且顶栏形变时长只由 `LocalMotionPolicy` 决定（有 Compose 测试断言）。 |
| B2 | 触感门控与死参数 | `SN/ui/remote/WifiPhotoBrowser.kt`、`SN/ui/devicelist/SharedDeviceList.kt`、`SN/ui/components/glass/CapsuleDialog.kt`（可选）、`docs/design/ui-v5/README.md` | 关闭「触感反馈」后全仓 `performHapticFeedback` 调用点均不触发（grep 断言 + 1 条测试），`DeviceCard` 不再接收 `hapticsEnabled`。 |
| B3 | 读屏语义收窄 | `SN/ui/device/DeviceHeroContent.kt`、`SN/ui/devicelist/SharedDeviceList.kt`、`SN/ui/components/glass/GlassTopBar.kt`（`titleHit`） | 设备状态卡的 live region 只包含结果句标题；清单磁贴的图标不再重复朗读；顶栏标题区要么有角色要么不可聚焦。 |
| B4 | 守卫补盲 + 协程动画决策 | `scripts/ui_style_guard.sh`、`scripts/ui_motion_guard.sh`、`scripts/*_test.sh`、`SN/ui/components/motion/AlphaMotion.kt`、`AlphaOverlayMotion.kt`、`docs/design/motion/README.md`、`docs/ui-components-cheatsheet.md` | 样式守卫能拦下 M3 原生控件/分隔线/角色别名（自测覆盖），动效守卫能拦下 `Animatable.animateTo`/挂起 `animate`；`motionReplacement` 与 `OverlayMotion` 对「中途移除动画」要么同帧到终态（有测试），要么在规格里被显式列为例外。 |
| B5 | 设置 / 帮助导航一致性 | `APP/ui/settings/SettingsScreen.kt`、`APP/ui/HelpScreen.kt`、`docs/design/motion/README.md` | 设置总览 6 条导航行的转场形态一致；两处 `else -> NavEntry(destination) {}` 改为 fail-fast；`SettingsDestination.Language` 被删除或实现。 |
| B6 | 相机电量去留 | `SN/ui/devicelist/SharedDeviceList.kt`、`SN/ui/devicelist/DeviceListViewModel.kt`、`docs/design/ui-v4/README.md`、`docs/design/ui-v5/README.md` | 清单磁贴显示电量（或文档改为「不显示」且 `freshBatteryPercent` 相关死代码删除），文档与实现一致。 |
| B7 | 视觉节奏与别名收敛 | `SN/ui/theme/Dimens.kt`、`SN/ui/components/glass/GlassSurface.kt`、`SN/ui/device/DeviceHeroContent.kt`、`SN/ui/theme/Color.kt`、`SN/ui/theme/Theme.kt`、`SN/ui/devicelist/DeviceListLayout.kt`、`SN/ui/TransmissionDot.kt`、`APP/ui/device/{DevicesScreen,CameraDeviceManager}.kt`、`docs/ui-components-cheatsheet.md`、`docs/design/ui-v5/README.md` | 玻璃卡片只有「标准 / 密集」两套内边距且都来自 `AlphaDimens`；页面层不再出现 `colors.primary`/`error`/`onSurface`/`onSurfaceVariant`；3 个照片角色出现在 cheatsheet §2 与 v5 §3 的角色表里；`DeviceListLayout.kt` 不再使用 M3 `TextButton`。 |
| B8 | 大字号与按钮折行 | `SN/ui/components/glass/CapsuleButton.kt`、`SN/ui/components/glass/CapsuleDialog.kt`、`docs/ui-components-cheatsheet.md` | 200% 字号下所有 `CapsuleButton` 文案完整显示（不截断），按钮可增高；`DialogButtonRow` 的横/竖排判断仍成立。 |
| B9 | 顶栏折叠机制统一 | `SN/ui/remote/WifiRemoteControlScreen.kt`、`SN/ui/components/glass/GlassTopBar.kt`、`docs/design/motion/README.md` | `WifiRemoteControlScreen` 改用 `rememberTopBarCollapsed(scroll)`（不再用 `derivedStateOf { scroll.value > 0 }`）；motion 规格写明照片/取景面顶栏可自绘；`topBarScrolled`（`GlassTopBar.kt:72-74`）被删除或标注仅供测试。 |
| B10 | 双入口转场与连接向导返回语义 | `SN/ui/settings/BackgroundConditionsScreen.kt`、`APP/ui/TroubleshootingScreen.kt`、`APP/ui/MainActivity.kt`、`SN/ui/remote/WifiRemoteScreen.kt`、`APP/ui/HelpScreen.kt` | 后台条件与排障两个入口的标题飞行一致；连接向导里系统 Back 与「取消」按钮记录同一种「用户主动离开」（或文档写明差异）；帮助子页与设置子页的返回处理器形态一致。 |
| B11 | 令牌收敛（间距 / alpha / 形状） | `SN/ui/theme/Dimens.kt`、`SN/ui/theme/Glass.kt`、`SN/ui/device/{DeviceDetailScreen,DeviceHeroLayout,DeviceInfoDialogs}.kt`、`SN/ui/remote/{WifiConnectionOverlay,WifiPhotoViewer}.kt`、`SN/ui/components/AdaptiveContent.kt` | `8/4/10 dp` 与 4 个语义 alpha 有令牌；6 个与 `AlphaDimens` 重复的私有常量改为引用；`WifiPhotoViewer.kt:277-281` 改用 `AlphaShapes`；`AdaptiveContent.kt:17/37` 的 `720/600/360 dp` 进入 `AlphaDimens`。 |
| B12 | 测试补缺（可与 B1–B11 并行） | `sharednew/src/androidHostTest/.../ui/**`、`app/src/test/.../ui/**` | `motionReplacement` 与 `hostedContentReplacement` 各有直接用例；B（近方形）至少 1 个页面级布局测试；`HelpScreen` 的 Faq↔About 标题飞行边有测试。 |
| B13 | 动效语义统一（R6–R10） | `SN/ui/components/motion/{SceneTransition,AlphaOverlayMotion,AlphaMotion}.kt`、`SN/ui/theme/MotionTokens.kt`、`SN/ui/components/glass/{GlassSnackbar,CapsuleDialog}.kt`、`SN/ui/remote/{WifiPhotoViewer,WifiRemoteControlScreen,WifiRemoteParametersSheet}.kt`、`SN/ui/device/DeviceStatusVisuals.kt`、`SN/ui/help/TroubleshootingGuideScreen.kt`、`SN/ui/welcome/SharedWelcomeScreen.kt`、`docs/design/motion/README.md` | 「离开」只剩一种曲线；「同槽换内容」只剩规格里写明的两种视觉；入场位移全部来自按角色命名的常量（无手写位移）；6 处 `animateScrollTo*` 与信号弧插值都按 `LocalMotionPolicy` 分支；危险对话框的退场与普通对话框有可感知差异。 |
| B14 | 预览页状态与抽屉（与 B11、B13 同文件，需串行） | `SN/ui/remote/WifiPhotoViewer.kt`、`SN/ui/remote/WifiPhotoViewerModel.kt`、`SN/ui/components/glass/GlassBottomSheet.kt`（可选）、`docs/design/motion/README.md` | 抽屉关闭跟手（`draggable` + `dragBy` + `settleDrag`）并有 `dismiss` 动作与 `modalPanelFocus`；「已保存」改为 `StatusBadge`/`InfoTag`；进度用 `roundToInt` 且能显示 100%；超限原因从按钮文字移到 `GlassWarningCard`/Caption；详情行高度随字号；抽屉时长只从 `MotionTokens` 取；文件名只朗读一次。 |
| B15 | 遥控与参数面板 | `SN/ui/remote/{WifiRemoteParametersSheet,WifiRemoteControlScreen,WifiConnectionOverlay,WifiManualJoin,WifiConnectFallbackContent,RemoteControlChooserScreen}.kt`、`SN/ui/components/glass/GlassShutterButton.kt`、`SN/ui/remote/BleShutterScreen.kt` | `BackdropPause` 移到早退之前（退场期间背景仍暂停）；实时读数与按钮不再同行；拨盘有 `Role.Slider` + `stateDescription` + 读数 liveRegion；越界当前值显示真实值；失败覆层「关闭」在两条路径上结果一致；遥控顶行改用 `GlassTopBar`；手动加入页的密码有遮罩切换；IP 输入有即时校验。 |
| B16 | 设备清单 / 设备详情的状态反馈（§5.1 第 6–8 条、§5.2 第 8–13 条） | `SN/ui/devicelist/DeviceListViewModel.kt`、`APP/ui/device/{AssociatedDevicesList,ScanForDevicesMenu}.kt`、`SN/ui/device/{DevicePagePresentation,DeviceHeroLayout,DeviceDetailViewModel}.kt`、`SN/ui/device/DeviceHeroContent.kt` | 清单首帧不把「尚未读出」渲染成「未连接」；清单与设备页的「已连接」口径一致（或文案明确区分）；添加相机的三类失败呈现层级一致；工具入口失败态有可见状态；权限 / 蓝牙关闭类失败给「打开系统设置」；机身缺席时连接中仍有进度指示；状态切换有最小停留。 |
| B17 | 连接向导的状态反馈（§5.4 第 4–11 条；与 B10、B15 同文件，需串行） | `SN/ui/remote/{WifiConnectionOverlay,WifiBrowserModel,WifiRemoteScreen,WifiConnectFallbackContent,WifiManualJoin}.kt`、`APP/ui/device/{WifiEntry,AndroidWifiRemoteScreen}.kt` | 失败覆层在照片传输与遥控两条路径上的关闭规则一致；`Closing` 有超时与可点取消；一页只有一个 snackbar 宿主；手动路径失败后可原地重试；目录读取成功前不出「已连接」；失败卡的动作标签与回调同时存在；`openVpnSettings` 失败有提示。 |
| B18 | 背景单次绘制 + 叠层宿主唯一（S19） | `SN/ui/components/glass/GlassBackground.kt`、`SN/ui/components/page/GlassPageScaffold.kt`、`APP/ui/MainActivity.kt`、`SN/ui/permissions/SharedPermissionContent.kt`、`SN/ui/remote/{WifiRemoteScreen,WifiRemoteControlScreen}.kt`、`docs/ui-components-cheatsheet.md` | 任一页面内 `GlassBackground` 只实例化一次（嵌套时不再自绘背景与 backdrop），同一屏只有一个 `GlassOverlayHost`；有测试断言嵌套实例不产生第二个 backdrop。 |
| B19 | 跨族一致性（S20） | `APP/ui/about/AboutComponents.kt`、`SN/ui/help/TroubleshootingGuideScreen.kt`、`SN/ui/components/glass/CapsuleDialog.kt`、`SN/ui/remote/{WifiPhotoViewer,WifiConnectionOverlay,WifiRemoteParametersSheet}.kt`、`SN/ui/welcome/SharedWelcomeScreen.kt`、`SN/ui/permissions/SharedPermissionContent.kt`、`docs/ui-components-cheatsheet.md` | 4 处外链统一走带 `try/catch` 的助手并给出失败提示；7 处 `verticalScroll` 改 `ScrollbarLazyColumn`；状态句 / 错误卡 / 授权结果都有 `liveRegion`；6 处 `animateScrollTo*` 按 `LocalMotionPolicy` 分支。 |
| B20 | 许可 / 帮助 / 配对（§5.10） | `APP/ui/about/{LicensesScreen,AboutComponents}.kt`、`SN/ui/help/TroubleshootingGuideScreen.kt`、`APP/ui/pairing/{PairingDialog,PairingManager}.kt`、`APP/ui/device/CameraDeviceManager.kt`、`sharednew/.../composeResources/values{,-zh-rCN}/strings.xml` | 许可页有加载 / 失败 / 未知 id 三态；`guide_intro` 不再出现在指南页；配对视图切换有播报、`Unavailable` 只留一个有效动作、60 s 等待有倒计时与超时失败态；只有一个「Pairing Failed」对话框；帮助文案不再指向已不存在的入口。 |

---

## 9. 附录

### 9.1 GLM 子任务清单

| 代号 | 模型 | 任务 | 产物 | 一句话结果 |
|---|---|---|---|---|
| A | `zhipu/glm-5.3-flash` | 页面与导航清单（路由、入口、顶栏形态、返回所有权、叠层、窗口类别、`BackdropPause`） | `/tmp/opencode/alphagps-ui-review/A-pages-nav.md`（约 340 行） | 已完成；发现三个「伪页面」是状态机、顶栏 4 种折叠机制、6 条返回所有权不一致、双入口转场不对称、窗口类别仅 4 文件有分支 |
| B | `zhipu/glm-5.3-flash` | 机械一致性扫描 + 运行两个守卫 | `B-guard-scan.md`（+ 原始扫描文件） | 样式三禁 0 命中、动效纪律 0 命中、两个守卫 exit=0；唯一偏离 `DeviceListLayout.kt:51` |
| C1 | `zhipu/glm-5.4` | 领域摘要：设备清单 / 设备详情+Hero+信息弹窗 / Wi-Fi 连接叠层与回退 / 照片日期+网格 | `C1-parts/p1-devicelist.md`、`p2-devicedetail.md`、`p3a-wifi-overlay.md`、`p3b-wifi-hosts.md`（合计约 1200 行） | 部分完成（分片落盘，未合并成单个文件、也未返回最终摘要）；四片的「疑点」小节已全部读入并并入 §5.1 / §5.2 / §5.4（共 40 余条，其中 P2 16 条），我逐条核实了「工具入口失败后按钮外观不变」（`DeviceDetailScreen.kt:375-385` 原文），其余按 C1 结论引用并标注行号 |
| C2 | `zhipu/glm-5.4` | 领域摘要：预览+详情抽屉 / 遥控+参数面板 / 设置 / 关于+许可+隐私 / 帮助+排障+日志 / 权限+欢迎 / 配对 | `C2-domain-viewer-remote-settings.md`（2156 行） | 已完成；7 族共 130 条疑点（每条带路径:行号）+ 跨族模式 5 组。我逐条复核了 5 条原文（§5.9 标「已核实」者）+ 2 条（`MainActivity.kt:277-287` 欢迎页重置、`GlassBackground.kt:56-105` 嵌套双绘），其余按 C2 结论引用；跨族模式已升为 S20 |
| D | `zhipu/glm-5.4` | 动效清单（每个动画点：API、进退场配对、移除动画、帧值读取位置、与业务时序耦合、背景暂停/降级） | `D-motion-inventory.md`（362 行） | 已完成；确认无「动效延迟离页/断开/取消」类耦合（0 处等动画回调）；发现「返回」3 种曲线、「替换」3 种视觉、入场位移无命名角色、瞬时门控不统一（信号弧对状态值插值）、危险对话框与非危险同动效、`setLowRam` 未接线 |
| E | `zhipu/glm-5.3-flash` | 设计令牌使用统计（dp/圆角/alpha/字阶/颜色角色/魔法值） | `E-token-stats.md`（250 行） | 已完成（首次派发因速率限制失败后重派）；dp 直方图 51 值/448 次、25 处私有尺寸常量、6 处与 `AlphaDimens` 重复；其颜色角色计数偏低（口径问题，见 S13 提醒） |
| F | `zhipu/glm-5.3-flash` | UI 测试覆盖图 | `F-test-coverage.md`（300 行） | 已完成；指出 `motionReplacement` 无直接用例、B 档无页面级布局测试等缺口 |

### 9.2 我亲自读过的文件（判断依据）

`SN/ui/theme/{MotionTokens,Type,Dimens,WindowClass,Theme,Contrast,Glass,Color}.kt`；`SN/ui/components/motion/{AlphaMotion,AlphaPageMotion,AlphaOverlayMotion,BackdropPerfPolicy,BackdropClock,BackdropMotion,BackdropFrameMetrics}.kt`；`SN/ui/components/glass/{GlassTopBar,GlassOverlayHost,GlassBackground,GlassSurface,CapsuleButton,CapsuleDialog}.kt`；`SN/ui/components/page/GlassPageScaffold.kt`；`SN/ui/components/AdaptiveContent.kt`；`APP/ui/nav/AlphaNavDisplay.kt`；`SN/ui/device/{DeviceDetailScreen,DeviceHeroContent}.kt`；`SN/ui/devicelist/SharedDeviceList.kt`；`SN/ui/settings/SharedSettingsCard.kt`；`APP/ui/settings/{SettingsScreen,AppControlsRows}.kt`；`APP/ui/about/AboutScreen.kt`；`SN/ui/logs/{SharedLogViewerScreen,LogClipboardText}.kt`；`SN/ui/permissions/SharedPermissionContent.kt`；`SN/ui/welcome/SharedWelcomeScreen.kt`；`SN/ui/remote/WifiPhotoDates.kt`（全读）、`WifiPhotoBrowser.kt`（`:211-236`、`:370-489`、`:884-931`）、`WifiRemoteScreen.kt`（`:855-928`）、`WifiRemoteController.kt`（`:1490-1529`、`:871/922`）；`APP/ui/HelpScreen.kt`（片段）；`SN/ui/remote/WifiConnectionOverlay.kt`（头部）；`app/.../utils/logging/AndroidLogFormatter.kt`、`sharednew/.../database/logging/LogRepository.kt`；`scripts/ui_style_guard.sh`、`scripts/ui_motion_guard.sh`；文档：`AGENTS.md`、`docs/design/{README,ui-v5/README,ui-v4/README,ui-v3/README,motion/README}.md`、`docs/ui-components-cheatsheet.md`、`docs/ui-audit-2026-11.md`、`docs/todo.md`。

### 9.3 未能覆盖的范围与原因

- **真机视觉**：无 adb、无截图。所有「是否错位 / 模糊是否生效 / 亮暗对等 / 中英排版差异 / TalkBack 实际播报」的结论都只有代码依据；`DeviceHeroComposeTest` 的 `ALPHAGPS_HERO_SCREENSHOTS=1` 截图路径未运行（不跑 gradle）。v4 §10 与 v5 §12 已把真机评图列为「不在待办里」。
- **预览 / 遥控的逐页细节**（§5.9）：`WifiPhotoViewer.kt`(2068)、`WifiRemoteScreen.kt`(1090)、`WifiPhotoBrowser.kt`(992)、`WifiRemoteParametersSheet.kt`(948)、`WifiRemoteControlScreen.kt`(888) 均超过「禁止整读 1000 行」的预算；§5.9 基于 C2 摘要，我只逐条复核了其中 5 条（`WifiPhotoViewer.kt:1874`、`:1745-1750`、`WifiManualJoin.kt:91-106`、`WifiRemoteParametersSheet.kt:746-747`、`:598-604`），其余标为「C2 结论」未逐行核对。日期列表与网格已由我全读/分段读覆盖（§5.5–5.6），关于 / 日志 / 权限 / 欢迎已全读（§5.7–5.8）。
- **许可 / 隐私 / 帮助正文 / 排障正文 / 配对弹窗**（§5.10）：已按 C2 的族 4 / 5 / 7 摘要列出 10 条，但这 6 个文件我本人未读（`LicensesScreen.kt`(106)、`PrivacyScreen.kt`(96)、`TroubleshootingGuideScreen.kt`(425)、`PairingDialog.kt`(283)、`PairingAttempt.kt`(379)、`PairingManager.kt`(377)），结论与行号均为 C2 提供，未逐行核对。
- **C1（设备清单 / 设备详情 / 连接叠层 / 日期+网格领域摘要）**：只拿到四个分片（p1 设备清单、p2 设备详情+信息弹窗、p3a 连接叠层、p3b 宿主/回退/手动加入/进入闸），未见「照片日期 + 网格」分片，也未返回合并文件与最终摘要。§5.1 / §5.2 / §5.4 的 C1 来源条目除「工具入口失败后按钮外观不变」一条外均为 C1 结论，我未逐行核对原文；`DeviceInfoDialogs.kt`(649)、`WifiConnectFallbackContent.kt`(301)、`ScanForDevicesMenu.kt`(304)、`AssociatedDevicesList.kt`、`DevicePagePresentation.kt`(327)、`DeviceHeroLayout.kt`(326) 我本人未读。日期列表与网格（§5.5–5.6）是我自己读原文写的，不依赖 C1。
- **Haze 行为**：`docs/glass-material-notes.md` 未逐条复核；Haze 2.1.0 的 `zIndex`/取样语义仍属 audit 附录 C 的未确认项。
- **令牌统计（E）**：已完成并并入 S13；注意其颜色角色计数因匹配口径偏低（见 S13 提醒），本报告只采用 dp / 圆角 / alpha / 私有常量四组数据。
- **对比度**：本轮未新增对比度计算；沿用 `PaletteContrastTest` 的既有矩阵。`colors.error`/`primary`/`onSurface` 与 8 角色取值相同，因此别名使用不引入对比度风险。
