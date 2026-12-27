<p align="left"><img width="96" src="docs/brand/alpha-gps-icon.svg" alt="AlphaGPS icon" /></p>

# AlphaGPS

[![Release](https://img.shields.io/github/v/release/mfreceiver/alpha-gps?display_name=tag&sort=semver)](https://github.com/mfreceiver/alpha-gps/releases)

**通过蓝牙向索尼 Alpha 相机写入 GPS 位置与时间，并提供蓝牙快门及相机 Wi-Fi 取景、遥控和照片传输。**

AlphaGPS 是 [Saschl/alpha-gps](https://github.com/Saschl/alpha-gps)（GPL-3.0）的个人定制分支，
由 mfreceiver 自 2026-11 起维护。不通过任何应用市场分发。

## 开始使用

下载 [GitHub Release](https://github.com/mfreceiver/alpha-gps/releases) 中的 APK 并安装。需要 Android 12 或更高版本的 arm64 设备；应用支持简体中文和英文。

在相机菜单中启用蓝牙位置联动，在应用中添加并配对相机，授予所需的蓝牙和位置权限。连接后，相机可使用手机位置为照片添加地理标记。Wi-Fi 功能需连接相机的 Wi-Fi。

## 功能与兼容性

- 经蓝牙写入 GPS 位置与手机时间，支持蓝牙快门及后台自动重连。
- 经相机 Wi-Fi 取景、遥控、浏览照片和下载 JPG、RAW 或全部原件（包括 HEIF）。
- 可选仅发送精确位置和记住本地下载记录，默认均关闭。

支持 Imaging Edge Mobile 或 Creators' App 蓝牙位置联动的索尼相机原则上可用于 GPS 写入。Wi-Fi 与蓝牙功能随机型和拍摄模式变化，部分机型的蓝牙遥控与位置联动互斥；仅支持 Wi-Fi 的机型无法使用蓝牙地理标记。[查看用户报告的相机兼容性](docs/camera-compatibility.md)。

[功能说明](docs/USAGE.md)

## 构建

调试构建及前置条件见 [构建与验证](docs/BUILDING.md)，发布流程见 [发版流程](docs/RELEASING.md)。

## 来源与致谢

本项目是 [Saschl/alpha-gps](https://github.com/Saschl/alpha-gps)（GPL-3.0）的分支，许可证仍为 GPL-3.0。
上游项目又得益于：

- [anoulis/sony_camera_bluetooth_external_gps](https://github.com/anoulis/sony_camera_bluetooth_external_gps) ——
  弄清索尼蓝牙 GPS 协议的 Python 脚本。
- [mlapaglia/AlphaSync](https://github.com/mlapaglia/AlphaSync) —— 为使用 Creators' App（而非
  Imaging Edge）的设备启用该功能的经验。

如需支持**上游原作者（Saschl）**，见其 [Buy Me A Coffee](https://buymeacoffee.com/wj8tism4dq) 页面。

## 商标声明

AlphaGPS 与索尼公司无关联，未获其认可或赞助。"Sony" 与 "Alpha" 是 Sony Group Corporation 的商标。
本项目是与其相机互操作的独立工具。

## 隐私

AlphaGPS 不收集、不上传任何数据，详见 [privacy.md](privacy.md)。
