# 按键助手 · Key Assistant

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-7.0%2B-brightgreen.svg)](https://www.android.com/)
[![Release](https://img.shields.io/github/v/release/Stevenchou1898/key-assistant.svg)](https://github.com/Stevenchou1898/key-assistant/releases)

一个完全离线、无广告、无试用限制的 Android 音量键快捷工具。它可以将音量加、音量减映射为熄屏或打开电源菜单，支持摇一摇唤醒与熄屏音量上键亮屏，支持来电自动亮屏，并可在常驻通知中提供四个快捷操作。另可选开启“连接蓝牙自动启动所选应用”（默认番茄音乐），并提供实时电池信息与容量检测。

[下载最新 APK](https://github.com/Stevenchou1898/key-assistant/releases/latest) · [查看使用示例](docs/usage-examples.md) · [English](README_EN.md)

v1.3.0 APK SHA-256：`a631d4afd542ec8ae7f83f0e0f1c7fc1eae039b3cb4c46772ba1a465dda99fb4`

## 功能

- 音量加、音量减独立映射：熄屏、电源菜单或保留系统音量功能。
- 音量加、音量减双击手势：默认音量加双击开关手电筒、音量减双击打开相机，0.35 秒内连按两次触发，可在设置中关闭或更换。
- 系统音量面板与按键音反馈。
- 六个等级的摇一摇唤醒；默认只在熄屏时监听，增强模式可在亮屏时监听。
- 口袋防误亮：摇一摇开启时，距离传感器被遮挡（口袋/包内）则忽略晃动，走路不误亮，无需调低灵敏度。
- 熄屏时音量上键亮屏：口袋内按音量加即可亮屏，音量减保持系统音量；与摇一摇可同时开启，至少保留一种亮屏方式。
- 来电自动亮屏：响铃时短时点亮屏幕；需用户授权电话权限，通话期间音量键保持系统原生功能。
- 常驻通知中的四个快捷按钮：熄屏、电源菜单、音量加、音量减。
- 可选蓝牙自动启动：蓝牙音频设备连接时打开所选应用，默认番茄音乐；若所选应用是音乐播放器，会自动开始或继续播放。
- 电池信息：实时查看电量、状态、电压、电流、充电功率、温度、循环次数与电池技术。
- 容量检测：电量充满时自动记录实际满电容量，并与设计容量对比估算电池健康度；系统读不到设计容量时可手动填写。
- 环境检测清单：逐项检查无障碍、通知、电池优化与自启动状态，未完成项可点击前往设置。
- 一键申请忽略电池优化；系统不提供弹窗时自动回退到电池优化列表或应用详情页。
- 服务存活检测：无障碍服务被系统或厂商停止时，通过通知提醒并提供重新开启入口。
- 开机后仅在用户已开启无障碍服务时恢复服务。
- 简体中文与英文界面，支持在应用内选择“跟随系统／简体中文／English”。
- 无广告、无统计追踪、无许可证验证、无使用时长限制、无联网权限。

## 隐私与权限

应用不包含 `INTERNET` 权限，也不会读取屏幕内容、联系人或个人文件。所有设置仅保存在本机。电池信息页只读取系统电池广播、公开的 BatteryManager 数值与内核容量节点，结果仅在本机显示。

| 权限 | 用途 |
| --- | --- |
| 无障碍服务 | 接收音量键事件并执行系统快捷操作；不读取屏幕内容。 |
| 通知 | 显示常驻服务状态与四个快捷按钮。Android 13 及以上需用户授权。 |
| 唤醒锁 | 摇一摇、音量上键与来电响铃唤醒屏幕，唤醒后自动释放。 |
| 电话状态 | 仅在用户开启“来电自动亮屏”后请求；只读取响铃/通话状态，不读取号码或通话内容。 |
| 附近的设备（蓝牙） | 仅在用户开启“连接蓝牙自动启动所选应用”后请求；只读取 A2DP 连接状态，不扫描或配对设备。 |
| 忽略电池优化 | 用户主动开启时，降低后台中断概率。 |
| 开机接收 | 用户已启用无障碍服务时，开机后恢复服务。 |

## 快速开始

1. 从 [Releases](https://github.com/Stevenchou1898/key-assistant/releases/latest) 下载并安装 `key-assistant-v1.3.0.apk`。
2. 打开应用，按引导进入系统设置，开启“按键助手”的无障碍服务。
3. 在“环境检测”中逐项完成通知权限、电池优化与自启动设置，全部为 ✓ 时后台最稳定。
4. 返回应用，设置音量键动作和摇一摇灵敏度。

详细操作、配置示例和常见问题见 [使用示例](docs/usage-examples.md)。

## 从源码构建

### 环境

- JDK 17
- Android SDK Platform 35
- Android SDK Build Tools 34.0.0
- Gradle Wrapper 8.10（已包含在仓库中）

在 `local.properties` 中配置本机 SDK 路径；此文件已被 Git 忽略。

```properties
sdk.dir=/path/to/Android/Sdk
```

Windows：

```powershell
.\gradlew.bat assembleDebug
.\gradlew.bat assembleRelease
```

macOS / Linux：

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

未配置签名环境变量时，`assembleRelease` 生成的是**未签名** Release APK，适合 CI 或自行签名，不能直接覆盖安装已发布版本。日常体验请安装 Debug APK，或使用 Releases 中已签名的成品。

### 自行签名 Release

签名密钥不会进入仓库。通过环境变量提供密钥信息：

```bash
export KEY_ASSISTANT_KEYSTORE=/secure/path/release.jks
export KEY_ASSISTANT_STORE_PASSWORD='your-store-password'
export KEY_ASSISTANT_KEY_ALIAS='your-key-alias'
export KEY_ASSISTANT_KEY_PASSWORD='your-key-password'

./gradlew assembleRelease
```

签名后的 APK 位于 `app/build/outputs/apk/release/`。

## 项目结构

```text
app/src/main/
├── AndroidManifest.xml
├── java/com/powerbuttonxml/clean/
│   ├── MainActivity.java               # 设置页面
│   ├── OnboardActivity.java            # 首次使用引导
│   ├── KeyAssistantApplication.java    # 应用级语言初始化
│   ├── LocaleHelper.java               # 系统／中文／英文切换
│   ├── PowerButtonService.java         # 按键映射、传感器与常驻通知
│   ├── NotificationActionReceiver.java # 通知快捷按钮
│   ├── BootReceiver.java               # 开机恢复
│   ├── ServiceWatchdog.java            # 服务存活检测与可靠性提醒
│   ├── BatteryInfoActivity.java        # 电池信息与容量检测
│   ├── BatteryUtils.java               # 容量读取与满电记录
│   ├── Prefs.java                      # 本机设置存储
│   ├── SystemUtils.java                # 系统权限与设置跳转
│   └── Ui.java                         # 原生界面辅助代码
└── res/                                # 图标、布局、字符串与主题
```

项目使用原生 Java 构建，不依赖 AndroidX 或任何第三方运行时 SDK。

## 兼容性说明

- 最低支持 Android 7.0（API 24），目标 API 35。
- 音量键拦截依赖系统无障碍服务，部分厂商系统可能限制后台服务。
- 熄屏、电源菜单和音量面板的实际表现由设备系统版本与厂商实现决定。
- 摇一摇需要加速度传感器；息屏监听可用性可能受厂商省电策略影响。
- 口袋防误亮需要距离传感器；没有该传感器的设备会退化为普通摇一摇。
- 熄屏音量上键亮屏依赖系统在熄屏时把音量键事件交给无障碍服务，部分厂商可能不转发，此时可继续使用摇一摇作为兜底。
- 来电自动亮屏依赖电话权限与系统的锁屏显示策略；系统的口袋/防误触模式或勿扰模式仍可能主动压暗来电界面。
- 蓝牙自动启动依赖 A2DP 连接广播与所选应用的启动入口，默认番茄音乐（`com.xs.fm.lite`）。播放器已被系统彻底停止时，首次连接会打开应用，可能短暂点亮屏幕；普通应用只被打开，不发送播放键。
- 电池信息依赖系统电池广播与 BatteryManager；电流单位、符号和精度因厂商内核而异。部分机型不暴露循环次数或设计容量，对应项会显示“—”或允许手动填写。
- 容量检测记录的是充满时的电荷计数值，与设计容量的比值仅供参考，不能替代专业电池检测。
- 使用通知快捷按钮时，请先确认无障碍服务正在运行。

## 贡献

欢迎提交 Issue 或 Pull Request。贡献时请保持应用离线、无广告、无追踪，不要提交签名密钥、密码、`local.properties` 或本机构建产物。修改核心行为时请说明测试设备与 Android 版本。

## 许可证

本项目基于 [MIT License](LICENSE) 开源。
