# AlphaGPS 项目图标

AlphaGPS 的项目图标：**一台由彩带折成的相机**。流动的丝带弯出机顶与机身（珊瑚红 → 橘橙 → 洋红，亮青 → 蓝绿，靛蓝 / 紫罗兰的暗面），右侧的大圆环是镜头，与设备页的相机主视觉是同一件作品。底板为夜靛实色 `#1D2032`。图标内无文字、无字体，不使用任何索尼商标或 Alpha 标志。

作品是位图：渐变与窄高光无法无损矢量化，所以 Android 的前景层用五密度 PNG；SVG 只提供可编辑的近似稿、背景层与单色层。像素交付以 PNG 为准。

## 文件

| 文件 | 尺寸 | 用途 |
| --- | --- | --- |
| `alpha-gps-icon.svg` | viewBox 1024，圆角方形（rx 228），内嵌 512 px 位图，文件自包含 | README、关于页、设计稿内联（`docs/design/ui-v3/lib3.py` 的 `brand_icon`） |
| `alpha-gps-icon-1024.png` | 1024×1024，圆角方形，含夜靛底 | 高分辨率导出源 |
| `alpha-gps-icon-foreground-432.png` | 432×432，透明底，全画布 108 dp | Android 前景层的最高密度源（与 `app/src/main/res/drawable-xxxhdpi/ic_launcher_foreground.png` 相同） |
| `alpha-gps-icon-foreground-editable.svg` | viewBox 108×108，透明底 | 可编辑彩色稿：九段可调折面的手工近似，仅作调形参考 |
| `alpha-gps-icon-background.svg` | viewBox 108×108，铺满 | Android 自适应图标背景层（夜靛实色） |
| `alpha-gps-icon-monochrome.svg` | viewBox 108×108，纯 `#000` 形状、透明底、`fill-rule: evenodd` | Android 13+ 主题图标（monochrome 层，系统按壁纸着色） |

## 配色 token

| Token | 色值 | 用在 |
| --- | --- | --- |
| 夜靛底 | `#1D2032` | 背景层 |
| 珊瑚红 | `#FA5C4D` | 机顶折带 |
| 橘橙 | `#FB692C` | 顶冠高光 |
| 洋红 | `#AF3584` | 主带 |
| 亮青 | `#0CE8EA` | 左缘带尾 |
| 蓝绿 | `#03B5CD` | 机底回折 |
| 深靛 | `#2C2865` | 镜环与机身暗面 |
| 紫罗兰 | `#644CF0` | 带尾折面 |

这些是作品上的取样色，供文档与设计稿引用；界面配色不取自图标，见 `docs/design/README.md` 的配色规范。

## 原创声明

本项目以 GPL-3.0 授权。图标是 v0.11.0 起为本定制版制作的作品，随本项目以 GPL-3.0 发布：彩色层为位图（生成后清理边缘并重新取景导出），单色层与可编辑稿为手写矢量。不取自上游旧 `icon.svg`（已随 W1 清理删除）或任何第三方素材。v0.10.0 及更早版本使用的蓝色取景框图标已被替换。

## 安全区与取景

前景层是完整的 108 dp 画布，图形以母图中心对齐图层中心，留白已含在 PNG 里，不要再加 inset。按每个非零 alpha 像素的最远角点计，五个密度下的半径折算回 108 dp 坐标为 32.25 / 32.25 / 32.42 / 32.05 / 31.76，都在 66 dp 安全圆（半径 33）之内。48 px 下最左的带尾只占很少像素，若个别启动器上断带，优先保留夜靛底板，再评估小尺寸扩边。

## 导出

PNG 之间的缩放用 Pillow 即可（本机没有 SVG 渲染器时不影响）：

```bash
# 从 432 px 前景源导出五个密度（Lanczos）。
# 已入库的文件由母图超采样得到，重新导出只差抗锯齿；替换前逐个目视。
python3 - <<'EOF'
from PIL import Image
src = Image.open('docs/brand/alpha-gps-icon-foreground-432.png')
for density, size in (('mdpi', 108), ('hdpi', 162), ('xhdpi', 216), ('xxhdpi', 324), ('xxxhdpi', 432)):
    src.resize((size, size), Image.LANCZOS).save(f'/tmp/ic_launcher_foreground-{density}.png', optimize=True)
EOF

# 文档用尺寸
for s in 48 96 192 512; do
  python3 -c "import sys,cairosvg; cairosvg.svg2png(url='docs/brand/alpha-gps-icon.svg', write_to=f'/tmp/alpha-gps-icon-{sys.argv[1]}.png', output_width=int(sys.argv[1]), output_height=int(sys.argv[1]))" $s
done
```

`cairosvg`、`rsvg-convert`、`inkscape` 任选其一渲染 SVG；只缩放位图时不需要它们。

转 VectorDrawable 时手转：单色层保持 108 dp 视口、内孔的 `evenodd`（`android:fillType="evenOdd"`）与全部变换；背景层是单色 shape。`alpha-gps-icon-foreground-editable.svg` 的复合裁剪与多段高光无法保真转换，不要用它生成 Android 前景。

## Android 启动器图标：已接入

v0.11.0 起 `mipmap-anydpi/ic_launcher.xml` 由三层组成：背景 `drawable/ic_launcher_background.xml`（夜靛实色）、前景 `drawable-<density>/ic_launcher_foreground.png`（五个密度）、单色 `drawable/ic_launcher_monochrome.xml`。旧的矢量前景 `drawable/ic_launcher_foreground.xml` 已删除，避免同名资源被优先选中。资源完整性由 `app/src/test/java/com/saschl/cameragps/LauncherIconResourcesTest.kt` 守住。

启动页 `Theme.App.Starting` 通过 `windowSplashScreenAnimatedIcon` 引用同一自适应图标，底色取 `@color/alpha_background`（亮 `#F6F5FB` / 暗 `#101320`）。图标最低支持 API 31，Android 13+ 由系统提供主题图标。
