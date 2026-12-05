# 调试包虚拟相机

虚拟相机用于在没有实体相机的环境里调试 AlphaGPS 的设备清单、蓝牙会话、GPS 写入和异常状态。阶段 A 模拟蓝牙传输与相机的协议应答，设备关联、会话管理和状态展示仍走应用的正常流程。阶段 B 增加虚拟照片库，借助真实的蓝牙准备与照片传输会话，在模拟器上走查连接叠加层、日期列表、网格和单张预览。

## 调试包入口

`app/src/main` 提供 `DebugOverrides` 接口。 `DebugHooks` 通过反射查找 `RuntimeOverrides`，由调试实现接入虚拟关联、蓝牙传输和设置分组。面板、控制器、传输、广播接收器声明及双语资源都位于 `app/src/debug`。发布变体排除该源集，反射找不到实现时，设置分组和覆盖行为都不会出现。

可用 `./gradlew :app:assembleDebug :app:assembleRelease` 构建两种 APK，发布包可以使用未签名 APK 做静态检查。在 Android Studio 的 APK Analyzer 中搜索 DEX **类定义** `RuntimeOverrides`、`VirtualCameraPanelKt`、`VirtualCameraController`、`VirtualCameraReceiver` 和 `GeneratedPhotoLibrary`。这些类只应出现在调试包。发布包的清单应无该接收器，资源表应无 `debug_virtual_` 字符串键。 `DebugHooks` 里的反射类名字符串属于主源集，检查时以类定义为准。

## 应用内面板

打开设置并滚至底部的「调试 · 虚拟相机」。输入相机名称后点「添加虚拟相机」。名称留空时使用 `Virtual N`，序号按创建顺序递增。返回设备清单即可看到对应相机。

- 每张卡显示 MAC 地址、蓝牙链路、会话相位及已有的失败原因。位置就绪表示当前链路可写入位置，实际收到的位置包数和最新坐标独立显示。
- 「连接」发起正常蓝牙会话。「断开」可取消正在建立的连接或断开已连接的链路。「掉线」仅在链路已连接时可用，模拟意外断连。
- 应答延时可选 0、40、150、500、1500 ms，电量可选 0、5、20、80、100%。经 adb 设为其它合法值时，当前值会加入该卡的预设选项。
- 「失败模式」菜单用于改变协议应答或模拟掉线。选择鉴权失败或握手超时后，断开再连接可重新走完整握手。
- 点「移除」并确认后，应用删除该虚拟关联并清理对应的会话和设备记录。取消确认时保留相机。

## 照片传输走查

在虚拟相机卡片上将「虚拟照片库」设为少量（3 天，每天 12 张）或大量（14 天，每天 80 张）。默认关闭，每台相机独立保存设置。图库大小在发起会话时读取，修改后重新进入照片传输即可看到新图库。

返回设备清单并打开对应设备页。先打开「启用应用」，等待蓝牙连接就绪，再点「照片传输」。观察连接叠加层和工具界面的交接，依次打开一个日期和一张照片。图像使用可辨认的渐变和编号，混合横、竖、方三种比例。

蓝牙会返回模拟的 SSID、密码和 BSSID，网络阶段由虚拟连接模拟，无需加入相机热点。连接阶段的停留时间沿用面板的应答延时，并限制在 350–2000 ms；蓝牙指令本身仍按配置的应答延时处理。系统蓝牙、Wi-Fi 与相应权限须满足应用的常规检查。虚拟照片支持按日期浏览、缩略图和预览，下载到本机、HEIF 转换、Wi-Fi 遥控拍摄和实时取景均不可用。
虚拟照片只用于浏览，不能下载：它们以「不可下载」登记，而照片模型目前不区分「不支持下载」和「超过大小上限」，所以预览会把每张虚拟照片标成「超过 512 MB」。这只影响调试包，不代表真实相机的提示。

## adb 命令

以下命令假设 adb 已选定调试设备。连接多台设备时，在 `adb` 后加 `-s <serial>`。先定义命令前缀，再按需执行各例。

```sh
vc() {
    adb shell am broadcast -a cn.vectory.alphagps.debug.VIRTUAL_CAMERA -n cn.vectory.alphagps/com.saschl.cameragps.debug.VirtualCameraReceiver "$@"
}
vc --es cmd list
vc --es cmd add --es name "'Two Words'"
vc --es cmd state --es mac 02:A1:FA:00:00:00
vc --es cmd connect --es mac 02:A1:FA:00:00:00
vc --es cmd set --es mac 02:A1:FA:00:00:00 --ei latency 150 --ei battery 20 --es failure none --es photos small
vc --es cmd drop --es mac 02:A1:FA:00:00:00
vc --es cmd disconnect --es mac 02:A1:FA:00:00:00
vc --es cmd remove --es mac 02:A1:FA:00:00:00
```

地址替换为 `list` 返回的实际地址，也可用 `--ei id <十进制 ID>` 指定。名字含空格时保留 `--es name "'Two Words'"` 的两层引号。`add` 不传 `name` 时使用 `Virtual Camera`。`set` 可单独设置任一参数，延时范围为 0–60000 ms，电量为 0–100%，`photos` 可选 `off`、`small`、`large`。`list`、无目标的 `state` 和 `remove` 返回数组，其余成功命令返回一台相机的快照。快照可能早于异步握手完成，可再用 `state` 查询。失败返回带 `error` 的 JSON 对象与非零广播结果码。

| JSON 字段 | 含义 |
| --- | --- |
| `id`、`mac`、`name` | 虚拟关联 ID、蓝牙地址、显示名称 |
| `bonded` | 模拟的配对状态，虚拟相机预置为已配对 |
| `link` | `Disconnected`、`Connecting`、`Connected` 或 `Parked`（掉线后保留可重连条目） |
| `phase` | 应用会话相位，例如 `Transmitting` 或 `Error`，无会话时为 `null` |
| `locationReady` | 链路已连接且会话可写入位置 |
| `failure`、`platformStatus` | 应用识别的失败原因和可用时的底层状态码，缺失时为 `null` |
| `failureMode` | 当前配置的注入模式 |
| `photos` | 虚拟照片库规模 |
| `latencyMs`、`battery` | 应答延时（毫秒）与模拟电量（百分比） |
| `packets`、`lastFix` | 已收到的位置包数和最近一次写入的坐标（`latitude`、`longitude`），无定位时坐标为 `null` |

## 失败模式与限制

| 面板选项 | adb 值 | 行为 |
| --- | --- | --- |
| 无 | `none` | 正常应答 |
| 鉴权失败 | `auth` | 写入启用 GPS 命令时返回鉴权错误，应用照常执行重试 |
| 握手超时 | `timeout` | 握手配置读取不返回结果，由应用的操作超时结束 |
| 掉线 | `drop` | 连接后约 3 秒掉线，已连接时切换到此模式也会安排掉线。手动「掉线」会立即断开当前链路 |

相机名称、关联 ID 和参数保存在本机调试应用数据中。重启进程后，链路、会话和已收到的位置包计数重新开始。虚拟相机无法检验实体相机的射频、系统配对、固件行为或 Wi-Fi 传输。应用仍受系统权限、蓝牙开关、设备发送开关和定位可用性约束。

## 在模拟器注入定位

授予应用所需权限，在设备页启用位置发送，并等待蓝牙握手完成。然后在模拟器执行以下命令。

```sh
adb shell appops set com.android.shell android:mock_location allow
adb shell cmd location providers add-test-provider fused --supportsAltitude --supportsSpeed --supportsBearing
adb shell cmd location providers set-test-provider-enabled fused true
adb shell cmd location providers set-test-provider-location fused --location 25.033,121.5654 --accuracy 5
```

设备页会从「等待手机定位」进入「正在发送位置」，用 `state` 查看 `packets` 的增长与 `lastFix` 的坐标。重复注入可继续验证写入。

## 测试

`RuntimeOverridesTest` 验证调试实现可加载。`VirtualCameraTest` 通过应用的真实会话编排器验证握手、定位写入、失败、掉线与持久化。`VirtualCameraPanelTest` 验证状态文案映射、预设和 adb 自定义值、参数边界、默认名称及控制器增删结果。

```sh
./gradlew --no-daemon :app:testDebugUnitTest --tests 'com.saschl.cameragps.debug.*'
```

面板交互可用 x86_64 模拟器走查。添加相机并在设备清单核对，再回面板验证连接、失败模式、掉线和移除确认。
