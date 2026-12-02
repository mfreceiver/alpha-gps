# UI 设计 v5：彩带视觉体系

> v5 是对 v3 的**全局换肤**：只替换颜色、玻璃取值、背景、应用图标，并在设备页加入精修机身与身份行。
> 版面、`AlphaType` 六档、触控尺寸、叠层规则、组件清单与各页结构都不变——设备页结构仍以
> [`ui-v4/README.md`](../ui-v4/README.md) 为准，其余页面仍以 [`ui-v3/ui-design-v3.pdf`](../ui-v3/ui-design-v3.pdf)
> 及其第 35 页为准。v5 没有单独的 PDF 与 mockup：过时的蓝色值不再出现在任何生效文档里，以本文件和代码为准。
>
> 实现基线：v0.11.0。`f95e856`（图标）、`1d42c7f`（玻璃深度修正）、`1131d30`（配色）、`9851bed`（玻璃与控件取值）、
> `ac8b5a9`（精修机身）、`d4edb4b`（型号与固件缓存）、`b51df69` / `f3eb7b2` / `8268fab` / `36c1664`（背景彩带）。

## 1. 为什么改

v3 的「固定蓝色」是 0.2.0 时期的占位选择。所有者在 v0.10.0 之后把设备页机身换成抽象的**彩带相机**，并决定：
应用图标直接用这张图；界面以这张图的色彩和流线重新生成；设计以简体中文为主。

换肤时顺带修掉一个实现缺陷：自 `e686247` 起，页面级的每张 `GlassSurface` / `GlassCard` 都按「嵌套玻璃」解析，
外框既不模糊也不画阴影，只画一层半透明填充（运行时探针：卡片下方棋盘亮度标准差 49.6，真实模糊应 < 2）。
v5 起外框按**父级**深度解析，卡片是真正的毛玻璃。

## 2. 设计语言

取样依据是清理 alpha 后的 1320 × 1040 母图（原点在左上，取 7 × 7 px 内各通道的中位数）。这些颜色只在插画与背景里出现；
界面上的操作色由后两行推出。

| 颜色 | 母图坐标 | sRGB | 在画面中的位置 |
|---|---|---|---|
| 珊瑚红 | 605, 205 | `#FA5C4D` | 左肩抬向顶冠 |
| 橘橙 | 660, 192 | `#FB692C` | 顶冠的迎光面 |
| 洋红 | 540, 830 | `#AF3584` | 镜环左下回折 |
| 亮青 | 120, 295 | `#0CE8EA` | 顶带左端 |
| 蓝绿 | 360, 890 | `#03B5CD` | 机底向右上扬处 |
| 深靛 | 940, 430 | `#2C2865` | 镜环内侧的背光；确定夜色基调 |
| 紫罗兰 | 70, 812 | `#644CF0` | 左端翻面；与深靛共同确定强调色 |

- **流线**：机顶由左向右抬升再向镜环落下，机底反向回转。页面只抽取这两条曲线，在上下边缘形成长而缓的带面；
  最饱和的颜色留在机身上。小控件沿用胶囊、圆环与勾选轮廓。
- **高光**：玻璃只在上缘留一层白光，层级越深亮色填充越实；主按钮上下只跨同族色的两个停点；链接、选中态、进度弧与
  状态文字用实色；Viewer 的深色画布不打扰照片自身的白平衡。
- **版面**：不变。每屏至多一个 Primary；恢复操作成为 Primary 时，「照片传输」降为 Tonal；可操作区域至少 48 dp。

## 3. 颜色

固定彩带色系，不用动态色。正文 ≥ 4.5:1，大字 / 图标 / textMuted ≥ 3:1，阈值不放宽，由
`PaletteContrastTest` 在光斑与彩带的全部采样格上守住。

| 角色 | 亮色 | 暗色 | 用法 |
|---|---|---|---|
| textPrimary | `#222032` | `#EDECF6` | 设备昵称、结果、数值、设置行标题 |
| textSecondary | `#504D62` | `#D9D4E5` | 指标说明、正文补充、默认图标 |
| textMuted | `#686377` | `#B4AEC4` | 可省略的辅助值、占位、停用边界；要用户阅读的故障原因用 textSecondary |
| accent / primary | `#5533AB` | `#C8B9FF` | 操作、链接、选中、进度；实底配白字 / `#28164D` |
| success | `#19603F` | `#82DCA2` | 绿色勾与「校时已应用」 |
| warning（字 / 图） | `#794900` / `#915800` | `#FFD387` / `#FFC369` | 琥珀色提示符与「校时已发送，未确认」 |
| danger / error | `#A82930` | `#FFB8AF` | 叹号与「定位写入失败」；危险操作附文字并二次确认 |
| onPhoto 家族 | 白 / 85% 白 / 72% 白 / `#FFE08A` / `#FFDAD6` | 同亮色 | 照片上的主文 / 次文 / 弱标记 / 警示 / 错误，只叠在 GV 或不透明抽屉上 |

| 其他 | 亮色 | 暗色 |
|---|---|---|
| background | `#F6F5FB` | `#101320` |
| primaryContainer / onPrimaryContainer | `#E9DEFF` / `#301351` | `#413263` / `#F9F3FF` |
| scrim | 32% 黑 | 52% 黑 |
| viewerSheet（不透明详情抽屉） | `#20202B` | `#20202B` |
| bluetoothBlue（仅设备页蓝牙图标） | `#006BC6` | `#73C5FF` |

完整字段表以 `AlphaColors` 的 `LightAlphaColors` / `DarkAlphaColors` 为准。主操作色取自镜环的深靛与紫罗兰，而不是彩带里
最多的珊瑚红：珊瑚红 `#FA5C4D` 配白字只有 3.13:1，作浅底文字只有 2.89:1，都不达标。

**主按钮**用纵向渐变：亮 `#6D42AF → #5533AB` 配白字，暗 `#D7C8FF → #C8B9FF` 配 `#28164D`。渐变按 sRGB 逐通道插值
（`interpolateCapsuleSrgb`），两个主题各取 257 点验证标签对比度（最低 6.89:1 / 9.02:1）。链接、选中态与进度弧用实色 accent。

## 4. 玻璃材质

| 层级 | 模糊 | 亮色填充 / Solid | 暗色填充 / Solid |
|---|---|---|---|
| G1 Card | 20 dp | `#FFFCFF` 57% / `#F8F5FC` 95% | `#DCD3FF` 6% / `#222230` 95% |
| G2 Float | 28 dp | `#FAF8FE` 78% / `#F8F6FD` 97% | `#252432` 77% / `#242432` 97% |
| G3 Modal | 32 dp | `#FFFDFF` 89% / `#FEFCFF` 98.5% | `#2A2838` 89% / 98.5% |
| GV Viewer | 24 dp | `#11131B` 77% / 95%（两主题同值） | 同亮色 |

- 亮色阴影统一用深紫灰 `#403054`；暗色沿用黑色阴影。
- **深度规则**：`GlassSurface` / `GlassCard` 的外框按**父级**深度解析玻璃——页面上的卡片是顶层玻璃（真实模糊 + 双层阴影），
  只有卡片**里面**的玻璃才降级为不模糊的半透明片。组件只向内容提供 depth + 1；`.glass()` 不得移回
  `LocalGlassDepth` 提供者内部（`GlassSurfaceComposeTest`）。
- 同屏超过三层模糊时，最深层起降级为 Solid 填充；`GlassRenderMode.Solid` 下全部用 Solid 列。
- 叠层色调：AccentSoft 亮 primary 14%（文字 onPrimaryContainer）/ 暗 primaryContainer 24% 叠 background 30%（文字 textPrimary）；
  Accent 亮 primary 30% / 暗 primaryContainer 46%；Danger 亮 error 18% / 暗 errorContainer 46%（文字 onErrorContainer）。
  开关滑块 = onPrimary。
- 背景对比约束：G0 的任何一点都不应比实底亮 / 暗 1.5 倍以上，但最亮处须高于 1.1:1（见第 5 节），否则卡片上的文字对比会随位置漂移。

## 5. 背景光斑与彩带

每页根部的 `GlassBackground` 画一层 G0：实底 → 四团光 → 彩带。G0 同时是玻璃的取样源。

| 光斑 | 圆心（宽、高比例） | 半径 / 短边 | 亮色 | 暗色 |
|---|---|---|---|---|
| 顶紫 | 0.09, 0.12 | 0.87 | `#D6C7FF` 40% | `#634397` 19% |
| 右暖 | 1.01, 0.32 | 0.72 | `#FFB98D` 24% | `#A14A42` 12% |
| 左下青 | 0.05, 0.86 | 0.82 | `#9ADDE8` 31.5% | `#19748A` 15% |
| 右下洋红 | 0.93, 0.80 | 0.62 | `#EAA5CB` 23.5% | `#8C3C70` 12% |

径向停点 0 / 0.45 / 1 对应强度 1 / 0.55 / 0。

彩带是三条闭合的三次贝塞尔带面（归一化到窗口宽、高），渐变横跨整个窗口、sRGB 插值、整带同一透明度：

| 带面 | 位置 | 色标位置 | 亮色 · 透明度 | 暗色 · 透明度 |
|---|---|---|---|---|
| 肩线 | 沿上沿，勾出机顶 | 0 / 0.48 / 1 | `#2AA9BD` → `#9066DF` → `#FD794E` · 9.0% | `#19748A` → `#9465E0` → `#A14A42` · 8.0% |
| 回带 | 沿下沿，反向回转 | 0 / 0.54 / 1 | `#0CE8EA` → `#9066DF` → `#D94F88` · 8.2% | `#38BCCB` → `#9465E0` → `#8C3C70` · 6.8% |
| 中带 | 从左下进入，穿过画心，向右上舒展的缓 S | 0 / 0.50 / 1 | `#FD794E` → `#9066DF` → `#0CE8EA` · 9.4% | `#A14A42` → `#9465E0` → `#38BCCB` · 8.0% |

肩线与回带取自母图的两条流线，带宽按所有者要求取首轮提案的 2 倍（竖屏最厚处肩线约 93 dp、回带约 79 dp）；中带按所有者
「彩带的活动范围可以更大，比如画面中部」的要求加入，竖屏在画心列厚约 79 dp。三条带合计占画面约 24%，竖屏最大的整宽
留白约 118 dp（位于画心上方约窗高 23%–37%）。精确路径以 `BackdropRibbons.kt` 为准，母版像素由 `BackdropMasterComposeTest`
用参考图锁定；静态母版同时是 v0.12.0 动态配方的相位 0。

- **低对比约束**：390 × 844、844 × 390、600 × 640 三块画布上各取 65 × 65 网格，每一点与实底的对比 < 1.5:1，
  且峰值 > 1.1:1（`PaletteContrastTest.backdropOrbsAreLowContrast`）。光斑与彩带一起计入。
- **采样与绘制共用几何**：`backdropColorAt(colors, x, y, width, height)` 用同一套路径做奇偶填充判断，
  与渲染像素每通道差 ≤ 3。对比度测试走这个函数，所以测的就是用户看到的底色。
- 照片网格不作取样源；设备页机身与照片内容不进取样区（v4 第 6 节的按路由取样规则不变）。
- Solid 模式下画同一张 G0，不模糊。

动态背景（彩带缓慢流动、常驻页面进入即停、默认开启并自动降级）属于 v0.12.0，本版只有静态母版。

## 6. 应用图标与启动页

自适应图标三层：前景 = 彩带相机母图直出的透明 PNG（五密度 108 / 162 / 216 / 324 / 432 px，最远像素半径 ≤ 33 dp，
落在 108 dp 画布 66 dp 直径的安全圆内）；背景 = 夜靛 `#1D2032` 实色；单色层 = evenOdd 矢量（API 33+ 主题图标）。
启动页继续引用 `@mipmap/ic_launcher`，底色跟随 `alpha_background`（`#F6F5FB` / `#101320`）。

设计源在 [`docs/brand/`](../../brand/README.md)：`alpha-gps-icon-1024.png`（圆角方形母版）、
`alpha-gps-icon-foreground-432.png`（= xxxhdpi 前景）、`alpha-gps-icon-foreground-editable.svg`、
`alpha-gps-icon-background.svg`、`alpha-gps-icon-monochrome.svg`，以及给文档用的自包含 `alpha-gps-icon.svg`。

## 7. 设备页：机身与身份行

- **机身**：`camera_body.webp`（1080 × 851，约 116 KiB）是所有者选定的彩带相机。按固有宽高比绘制，最宽 336 dp，
  高度不足 32 dp 时不画。未连接 / 未配对 / 配对中 / 链路失败时去色并降到 80% 不透明。暗色主题在机身后面画一层径向漫光
  `#6C648D` 31%（圆心在宽 56% / 高 60%，半径为宽的 61%）；亮色不画。
- **顶栏身份行**（`DeviceDetailTopBar`）：标题是相机昵称；副标题按下面顺序取值——
  1. 已缓存型号或固件：`型号 · 固件 x.xx`；
  2. 否则蓝牙名与标题不同：显示蓝牙名；
  3. 否则不显示副标题。
- **型号与固件的来源**：只来自相机的 Wi-Fi / PTP `GetDeviceInfo`，在一次 Wi-Fi 会话建立后写入设备记录
  （`CameraDevice.model` / `firmware` / `deviceInfoReadAtMillis`，Room 10），只在值变化时写。蓝牙连接不提供型号。
- **Ⓘ 面板**：昵称（仅自定义时）、蓝牙名称、型号、固件（有读取时间时附「· 某时 读取」）、蓝牙地址，然后是原有的
  蓝牙 / 定位 / 校时 / 保持活动 / 重命名 / 移除。内容可滚动。
- **结果卡**（v0.10.0 之后）：连接中或断开后，「连接 / 取消」位于状态句右端；卡内宽 ≥ 320 dp 且字号 ≤ 1.25 倍时横排，
  否则移到状态句下方；没有格子、没有动作、没有电量时不留空的指标条。

## 8. 简体中文排版

沿用 `AlphaType` 六档、字距 0、日志 / 许可证 Mono 12；JPG、RAW、GPS 与扩展名保留原写法。

- 先排中文状态句，再决定行高。18 sp 的「蓝牙已连接 · 刚刚写入定位」约 224 dp，「位置传输已暂停 · 蓝牙仍连接」约 242 dp；
  结果卡内容不足时换行，恢复按钮下移。200% 字号保留完整动作与原因，允许整页滚动。
- 13 sp 的「本次连接确认写入」约 104 dp，「校时已应用 · 1 分钟前」约 133 dp。指标可折行，数字与单位成组；
  「未确认」「失败」完整显示；小字号状态文字按正文 4.5:1 验收。
- 15 sp 的「照片传输」约 60 dp，加图标与内边距后仍保留完整 48 dp 触控区；11 sp 的「预览图」约 33 dp。
- 近方形 / 横屏继续用 `windowClassOf`；Title 22/28 与 Heading 18/24 是两档，后者仍须 4.5:1。
- 照片上的说明放 GV，只有辅助时间戳、停用提示与非必要标志可用 3:1 的弱角色。

## 9. 代码位置

- 配色与背景配方：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/theme/`（`Color.kt`、`Glass.kt`、
  `BackdropRibbons.kt`）。
- G0 绘制与采样：`ui/components/glass/GlassBackground.kt`；玻璃层：`GlassSurface.kt`；主按钮渐变：`CapsuleButton.kt`。
- 原生窗口与启动页：`app/src/main/res/values/colors.xml`、`values-night/colors.xml`、`values/themes.xml`；
  图标：`app/src/main/res/mipmap-anydpi/ic_launcher.xml` 与 `drawable/ic_launcher_{foreground,background,monochrome}`。
- 身份行与 Ⓘ：`ui/device/DeviceDetailTopBar.kt`、`DeviceInfoDialogs.kt`；写入路径：
  `WifiRemoteController.onDeviceInfoRead` → `AppServices` → `CameraDeviceDAO.setDeviceInfo`。

## 10. 测试

| 守住的内容 | 用例 |
|---|---|
| 八角色与全部容器配对的对比度；主按钮渐变每一点；G0 低对比；bluetoothBlue 在卡片玻璃上可读 | `PaletteContrastTest` |
| 顶层卡片真实模糊、嵌套玻璃不模糊、Solid 填充 | `GlassSurfaceComposeTest` |
| 静态母版像素（亮 / 暗 × 竖 / 横）；采样函数与渲染一致 | `BackdropMasterComposeTest`、`BackdropRibbonTest` |
| 图标三层资源齐全、旧矢量已删 | `LauncherIconResourcesTest` |
| 副标题取值；Ⓘ 身份行；Room 9 → 10 迁移 | `DeviceDetailSubtitleTest`、`DeviceDetailTopBarComposeTest`、`DeviceInfoMigrationTest`、`DeviceInfoMigrationRoomTest` |
| 文字只用 `AlphaType`、不用原生颜色 | `scripts/ui_style_guard.sh` |

## 11. 保持不变的部分

AlphaType 六档、八个颜色角色的语义、G1 / G2 / G3 / GV 四个层级、胶囊与圆环造型、叠层规则（`GlassOverlayHost`、逐层还焦）、
每屏至多一个 Primary、48 dp 触控区、英文基线 + 简体中文两套资源、v3 的页面结构与 v4 的设备页结构。

## 12. 已知不足与未做事项

- 图标在 48 px 下最左侧的带尾偏细；启动器里的实际观感待所有者真机确认（真机项不进待办）。
- 进入设备页的第一帧，副标题可能先显示蓝牙名、下一帧换成型号（设备记录异步加载）；随 v0.12.0 的原位替换动效一起处理。
- 型号与固件只有连过一次 Wi-Fi 之后才有；实际相机返回的字符串待索尼相机确认。
- 动态背景与连贯动效见 v0.12.0。
