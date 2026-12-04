# 待办（TODO）

> **纪律（必须遵守）**
> 1. 本文件**只放当前待完成**的事项。已完成、已放弃、已过期的条目**当次提交内立即删除**，不打勾保留、不挪到“已完成”区。
> 2. 完成历史靠 git 记录（conventional commit 信息 + tag），不在这里留痕。
> 3. 每条必须写清：**要做什么 / 验收标准 / 依据或位置**。写不清楚的先别入表。
> 4. 新发现的事项当天加入；做完一项，在**同一个提交**里删掉对应条目。
> 5. 按优先级排序（P1 > P2 > P3），同级按紧迫程度。每次编辑后检查是否有已过期条目。
> 6. 流程与背景说明不放这里（放 README 或 docs/ 下对应文档）；这里只放“还没做的事”。

最后整理：2026-12-04

## P2

### 67. 确定单次背景绘制和跨页面叠层的所有权
- 做什么：所有者委托按「用户反馈优先于装饰动效、同一动作同一顺序」先定嵌套非模态提示与标题飞行的优先级、离场页残留提示的归属，再实施重复绘制修复（单次 G0 与取样源）。
- 验收：根/嵌套/转场/无宿主四种树一次 G0、源 0/1、照片零页体源；模态抢占与逐层还焦、旧页输入退休、嵌套 notice 反例全过；arm64 真机验 Haze 采样。
- 依据：GlassBackground、glassNavEntry、GlassOverlayHost、GlassBackdropComposeTest、SceneTransitionComposeTest；`docs/ui-review-2026-12-m4.md` S19。

### 70. 验证连接阶段的可退出性、重试和失败卡操作
- 做什么：复现 Closing 清理挂起、卡外触摸、权限弹窗 STOP 及失败/不支持切换；记录真实状态。连接中 Back 与取消同义已列为已定约束，只做回归验证。
- 验收：用两代 visit 和占用下载覆盖取消/重试/晚回调；不得释放新 owner，STOP 保持正常退休；中英语义、卡高和触摸热区有对照；无复现项留证关闭。
- 依据：WifiConnectionOverlay、WifiRemoteScreen、WifiRemoteController.closeAndJoin、WifiEntry、docs/wifi-architecture.md；报告 §5.4-5/6/15/13b/14b。

### 71. 验证照片详情手势与遥控读屏/快门交互
- 做什么：实测跟手抽屉与正文滚动、返回和缩放；记录文件名遍历、快门长按、拨盘关闭还焦、EV 各机型的原始/格式化值。标准取景栏与电量只作现行基线。
- 验收：抽屉拖拽/取消/重开不误退 viewer，照片/胶片不重组；读屏单项可识别、按住快门不可重拍，EV 单位不误裁；仅对复现项改动。
- 依据：WifiPhotoViewer、GlassShutterButton、WifiRemoteControlScreen、WifiRemoteParametersSheet、ViewerDetailsDrawerComposeTest；报告 §5.9.1-9、§5.9.2-8/9/12、§5.9.1-2b。

### 72. 验证配对等待与交接失败的真实归属
- 做什么：跟踪已有 60 s 重读的真实结果与不可逆 handoff 步骤，明确超时可重试边界及额外失败模态来源。
- 验收：等待 deadline、late bond、离页/新关联、handoff 成功/失败/部分落盘各一次；任一失败只显示一个可操作结果，重试不重复启用、写库或观察 presence。
- 依据：PairingAttempt、PairingManager、CameraDeviceManager、AssociatedPairingHandoffTest、PairingAttemptTest；报告 §5.2-20、§5.10-8/9。

### 79. 独立增强样式和动效守卫并补误报反例
- 做什么：在独立脚本任务中检查页面 M3 控件、分隔线和角色别名；对绕开策略的动画作有负例的限定检查，保留组件内部原语和非 UI 业务 timer。
- 验收：两个 guard 自测有正反 fixture，能抓真实 TextButton/无策略动画；透明 Scaffold、Role.Button、注释和受控原语不误报，两基线保持空。
- 依据：scripts/ui_style_guard.sh、scripts/ui_motion_guard.sh、各自 _test.sh、cheatsheet §6；报告 S4b。

## P3

### 65. 核实新增振动/声音的场景与反馈强度
- 做什么：在快门、失败/完成、危险确认与开关中分项试听/试触；只涵盖 S2 中未解决的扩展，网格门控已修。
- 验收：同一真机、开关两态、连续点击、后台下载各验证一次；关时零触感，完成不重复通知。
- 依据：ui-v5 §7；WifiPhotoBrowser、BleShutterScreen、WifiRemoteParametersSheet、CapsuleDialog；报告 §5.3-8、§5.9.1-10、§5.9.2-7、S2b。

### 73. 核对长内容滚动、滚动条与焦点恢复
- 做什么：分开记录可聚焦列表、只读文章、带嵌套滚动的高面板；有问题处补滚动条/焦点层或改列表组件。密码遮罩与 more_settings 暂停已移出。
- 验收：2× 中英、矮窗、键盘/读屏下能到末项，弹出菜单再关闭能回到原按钮，Viewer 的滚动/拖动不争抢。
- 依据：CapsuleDialog、GlassBottomSheet、WifiPhotoViewer、WifiConnectionOverlay、SharedWelcomeScreen；cheatsheet §4；报告 §5.3-8、§5.9.1-7、S20b、§5.4-14b。

### 74. 按角色清理重复尺寸、透明度、位移与主题别名
- 做什么：先分清值巧合与语义等价，再逐组件迁移；核实 8/4/10 dp、照片遮罩、一次性阈值、前景角色和位移动效。
- 验收：亮暗与三类窗的几何/对比保持；确认等价处只有一个定义，PaletteContrastTest 与基线不放宽；不大面积按数值替换。
- 依据：AlphaDimens、AlphaColors、MotionTokens、AdaptiveContent、WifiPhotoDates、WifiPhotoBrowser；报告 S11/S13、R8、§5.5-3、§5.6-3、§6.1-11。

### 75. 核对设备清单时钟、未保存设备路径与缺硬件状态
- 做什么：验证分钟跳变、跨平台 SharedDeviceList 未保存设备调用及 CDM/蓝牙不可用分支，分别记录仍可达/已退休路径。
- 验收：用固定时钟验证分钟边界，真实缺硬件与权限缺失能区分；删除前找全各平台与测试调用。
- 依据：SharedDeviceList、DeviceListViewModel、CameraDeviceManager、DeviceListLayoutTest；报告 §5.1-2/11、§5.2-18。

### 76. 实测状态卡、背景降档与拨盘帧成本
- 做什么：低内存 arm64 设备分别测 20/12/0 档顶栏采样/折叠，记录多行替换、测字及小窗长文的可见性；核对 setLowRam 的真实接线。顶栏材质已与背景档位解耦，不再以档位指定材质。
- 验收：记录机型、模式、帧统计与可复现案例；必要时逐项修，不降低对比/不延迟真实状态。
- 依据：BackdropClock、BackdropPerfPolicy、DeviceHeroContent、WifiRemoteParametersSheet、WifiPhotoViewer、motion §7.4；报告 §5.2-7/14、§5.9.2-13、§6.1-16。

### 77. 验证长英文标题飞行与关于页分组
- 做什么：两种语言、标准/2× 字号及窄窗验证标题端点与阅读顺序，并核对隐私入口可发现性。
- 验收：真实溢出退回两行仍完整可读，返回目标正确，隐私与许可各能独立打开；按数据决定是否改布局。
- 依据：GlassTopBar、SettingsScreen、AboutScreen、motion §10/§11；报告 §5.3-7、§5.7-2。
