# 界面设计（docs/design）

AlphaGPS 的 UI/UX 设计方案。这里的内容不改动应用代码，只描述“要做成什么样”；v3 已与 0.2.0 的实现决定对齐，不一致处集中列在 PDF 第 35 页。v4 只修订设备页，其余页面继续按 v3。v5 换掉全局的颜色、玻璃取值、背景与图标，版面不变。 v0.12.0 的动效与动态背景规格在 `motion/README.md`。

## 当前生效版本：v5（视觉体系）+ motion（动效与动态背景）+ v4（设备页）+ v3（其余页面）

| 版本 | 文档 | 页数 | 范围 | 状态 |
|---|---|---|---|---|
| **v5**（视觉体系 · 彩带） | [`ui-v5/README.md`](ui-v5/README.md)（纯文字规格，无 PDF） | — | 全应用配色、玻璃取值、背景光斑与彩带、应用图标、设备页机身与身份行（v0.11.0 起） | **当前生效**（颜色 / 材质 / 背景 / 图标；版面仍按 v3 与 v4） |
| **motion**（动效与动态背景） | [`motion/README.md`](motion/README.md)（纯文字规格，无 PDF） | — | 动效原语与时长、导航与返回所有权、页内叠层、照片飞行、背景时钟 / 驻留 / 帧率降级（v0.12.0 起） | **当前生效** |
| v4（设备页 · 相机主视觉） | [`ui-v4/README.md`](ui-v4/README.md)（纯文字规格，无 PDF） | — | 设备页十种状态、相机主视觉、指标与恢复条、按路由的玻璃取样（v0.9.0 起） | 当前生效（仅设备页的结构） |
| v3（第三轮修订 · 定稿） | [`ui-v3/ui-design-v3.pdf`](ui-v3/ui-design-v3.pdf) | 35 | 全应用界面重设计（玻璃风格、固定蓝色、亮/暗；仅 Android 12+、仅 arm64、仅 en + zh-rCN、单一构建） | 设备页已被 v4 取代，颜色 / 材质 / 背景已被 v5 取代；其余页面的版面仍生效 |
| v0.8.0 后续补丁 | [Wi-Fi 入口与用途会话实现决定](wifi-entry/README.md) | — | 设备页照片与遥控入口、会话所有权、机身回看与取景重试 | 实现基线与发布验收 |

- v5 说明：[`ui-v5/README.md`](ui-v5/README.md)
- motion 说明：[`motion/README.md`](motion/README.md)
- v4 说明：[`ui-v4/README.md`](ui-v4/README.md)
- v3 说明与每页摘要：[`ui-v3/README.md`](ui-v3/README.md)
- 遥控拍摄当前实现决定：[`remote-control/README.md`](remote-control/README.md)（0.5.0 起；研究稿与实现冲突时按该文件裁决）
- 蓝牙首次配对与建联实现决定：[`ble-connection/README.md`](ble-connection/README.md)（v0.6.5 补丁范围与验收）
- v1/v2 旧版设计及其源文件已从仓库移除（v1 数据层规格已由 v3 第 31 页沿用；需要旧版时从 git 历史找回，见提交 `daee69a` 之前）。

v3 经过三轮评审，均为原地修订：第一轮 27 页（提交 `47038fe`），第二轮 30 页（`38e365e`），第三轮定稿 34 页；修订对照在 PDF 第 2、3 页。0.2.0 开发完成后再次原地修订：正文与设备页 / Ⓘ / 日期列表 / 设置 / 日志 mockup 按实现改正，并新增第 35 页“0.2.0 实现偏差与决定”（共 35 页）。
唯一仍待用户确认的是第 27 页“素材来源清单与处置”。应用图标源文件在 [`../brand/`](../brand/)。

## 重建

需要 `python3`、`google-chrome`（无头打印 PDF）与中文字体（Noto / 思源黑体）；装有 `pymupdf` 时会顺带做一次无损压缩。

```bash
cd docs/design/ui-v3 && python3 pages3.py  # v3 → ui-design-v3.pdf
```

脚本生成 `mockups*/*.svg` 与 `index*.html`，再打印成 PDF；这些中间产物一并入库，便于不重建就查看单张 mockup。

## 与 docs/todo.md 的关系

- 设计里的“待确认问题”（Q 编号）和“开发拆分”（W1 文档素材线 / W2 代码线，含 M 编号）**不复制进** `docs/todo.md`。
- 决定开发某个里程碑时，再按 `AGENTS.md` 的待办纪律把当期条目写入 `docs/todo.md`（要做什么 / 验收标准 / 依据位置），完成即删。
- 设计与代码不一致时，**以“v3 PDF 第 35 页：0.2.0 实现偏差与决定”为准**（预览页以 M7 实现为准，完成后再对齐）；设备页以 [`ui-v4/README.md`](ui-v4/README.md) 为准，遥控拍摄另以 [`remote-control/README.md`](remote-control/README.md) 的 0.5.0 决定为准。第 32 页“与现有实现的差异”与第 33 页“清理与接入清单”是开工前的清单，行号基于 v0.1.5（HEAD `587f510`），仅作追溯。颜色、材质与背景以 [`ui-v5/README.md`](ui-v5/README.md) 为准。动效、导航转场与背景运行规则以 [`motion/README.md`](motion/README.md) 为准。

## 约定

- 新版本新建目录（如 `ui-v4/`），把被取代的版本移入 `history/`，并更新本页表格。
- motion 只加动效与背景运行规则，不改版面与颜色，v3 / v4 / v5 都留在原处。
- 只修订个别页面的版本不搬走前一版：v4 只替换设备页，v3 留在原处继续作为其余页面的依据；v5 只换颜色、材质、背景与图标，v3 / v4 都留在原处。
- mockup 为手机竖屏 390×844；文档为横版 1400×1000。

## 组件库在代码中的位置

- 主题与令牌：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/theme/`（`Color.kt` 固定彩带色系调色板（v5）、`BackdropRibbons.kt` 背景彩带配方、`Theme.kt` 统一入口 `CameraGpsTheme` + `AlphaTheme`、`Glass.kt` G1/G2/G3/GV 令牌、`Dimens.kt` 圆角与尺寸、`Type.kt` 的 `AlphaType`（6 档 + Mono）、`Contrast.kt` 对比度计算、`WindowClass.kt` 窗口三档 A/B/C）。
- 玻璃组件：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/components/glass/`（`GlassBackground`、`GlassSurface`/`GlassCard`/`GlassFloatingBar`/`GlassInsetBlock`、`CapsuleButton`、`GlassIconButton`、`InfoTag`、`StatusLine`/`StatusRow`、`CapsuleDialog`）。
- 动效与背景：`sharednew/src/commonMain/kotlin/com/sasch/cameragps/sharednew/ui/components/motion/`（`AlphaMotion.kt`、`AlphaPageMotion.kt`、`AlphaOverlayMotion.kt`、`SceneTransition.kt` + `TransitionSpec.kt`（标题 / 外壳 / 照片的场景飞行）、`PhotoFlightGeometry.kt`、`BackdropClock.kt`、`BackdropMotion.kt`、`BackdropPerfPolicy.kt`、`BackdropFrameMetrics.kt`；时长与曲线 `ui/theme/MotionTokens.kt`，背景几何 `ui/theme/BackdropGeometryTokens.kt`；触感 `ui/components/feedback/AlphaHaptics.kt`）；导航在 app 层 `ui/nav/AlphaNavDisplay.kt`。
- 预览：`app/src/debug/java/com/saschl/cameragps/ui/preview/GlassComponentsPreview.kt`（亮 / 暗 / 无模糊回退 / 对话框）。
- 对比度用例（第 4 页表）：`sharednew/src/commonTest/.../ui/theme/PaletteContrastTest.kt`。
