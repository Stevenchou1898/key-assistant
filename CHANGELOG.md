# 更新日志

安装包与校验值以 [Releases](https://github.com/Stevenchou1898/key-assistant/releases) 为准。

## v1.3.14（2026-12-23，versionCode 30）

修复：

- **来电后屏幕被 ColorOS 强制熄灭**（核心问题）：来电界面获得窗口焦点约 130 ms 后会开启系统级距离感应熄屏锁（`PROXIMITY_SCREEN_OFF_WAKE_LOCK`，uid 1001），此后整段响铃期间系统以 `try to wakeup device while proximity positive` 拒绝所有应用的亮屏请求。这个锁由窗口焦点触发，但失焦后不会释放，只在挂断时释放。
  - 修复方式：透明、可穿透点击的焦点窗（`CallFocusActivity`）在响铃开始立即显示，并以 150 ms 间隔持续置前，配合 `com.android.incallui` 的无障碍窗口事件，赶在来电界面的焦点回调开启距离锁之前接管焦点；`KEEP_SCREEN_ON` 保持面板常亮，触摸直接落到系统接听/挂断按钮。
  - 挂断后由停止标志阻止残留重试把焦点窗重新拉起。
- **长时间熄屏后摇一摇/抬起唤不醒**：每 10 分钟用 while-idle 闹钟重新挂靠摇一摇触发器，并声明 `USE_EXACT_ALARM`/`SCHEDULE_EXACT_ALARM`。
- **抬起唤醒（新增）**：使用厂商 pick-up tilt 触发器，并在接近事件后短暂采样加速度计，确认真的被拿起才点亮，不依赖系统的“抬起亮屏”开关。
- 摇一摇等级 1–2 以及熄屏后 15 秒内仍要求真实摇动，避免把“放下手机”误判为唤醒。

实测（OPPO PGIM10，ColorOS 14）：整段响铃 `interactive=true`，`setUseProximityForceSuspend: true` 0 次、proximity 拒绝亮屏 0 次（修复前为 1 次和 8 次），接听/挂断触控正常。

`key-assistant-v1.3.14.apk`，101820 字节，SHA-256 `85417a071958d6c8136628571005fc7747f996801b8235b85d5b925c183b5579`。详细分析见 [docs/release-notes-1.3.14.md](docs/release-notes-1.3.14.md)。

## v1.3.9（2026-12-21）

- Android 15/ColorOS 拒绝第三方 `TURN_SCREEN_ON` 亮屏：改用不可见 `WakeActivity` + `setTurnScreenOn` 点亮面板；响铃期间摇一摇绕过口袋门控；新增持久 `wake-trace.log`；1.5 秒加速度稳定保护避免刚熄屏又被点亮。
- `key-assistant-v1.3.9.apk`，96632 字节，SHA-256 `692774108be27cfd73856e6485319dfe28d8e13203d08e2766b41c52d489a31f`。

## v1.3.8（2026-12-20）

- 摇一摇在长时间息屏/省电模式下无法亮屏：增加硬件显著运动唤醒兜底、唤醒锁守护、看门狗拉起被杀的摇一摇服务、省电模式提示；修正口袋防误亮的远近极性判定；电池容量测量增加库仑计重置检测，健康度改为按充满实测容量计算。
- `key-assistant-v1.3.8.apk`，93876 字节，SHA-256 `4e4e0eefce140034a0ab092fe8e1b676853784170ddfded2d3ff047031574fd6`。

## v1.3.7（2026-12-17）

- 新增电池容量实测：按库仑计电荷量计算容量并显示健康度，充到 99–100% 时读取满电容量。
- `key-assistant-v1.3.7.apk`，89688 字节，SHA-256 `6a01563acdf20575587f294fad64cc1abb6593cc88f86ab3c2a1dcf037e486dd`。

## v1.3.6（2026-12-17）

- 修复来电时不亮屏：响铃瞬间屏幕还亮时不再跳过点亮，改用独立的来电唤醒锁持有到接听/拒接/未接；按 SIM 卡分别跟踪响铃状态。
- `key-assistant-v1.3.6.apk`，83072 字节，SHA-256 `1c19c25a855d426c0710a1f72d34a6bec7e9324b977bba2ba6ce693f7a83db59`。

## v1.3.5（2026-12-13）

- 无障碍关闭警告并入常驻通知；通知新增“最近亮屏”来源（按键助手/系统）。
- `key-assistant-v1.3.5.apk`，82120 字节，SHA-256 `dd47eb1789dadab7e3cbb9471a0ecb66ae5983fe232387de3f550d5a328af66f`。

## v1.3.4（2026-12-12）

- 摇一摇改为独立前台服务，不再依赖无障碍绑定；与系统“拿起手机亮屏”共存，系统亮起后被快速熄灭时自动补亮。
- `key-assistant-v1.3.4.apk`，80244 字节，SHA-256 `da36c97aa0bf0f5b3311d063a6b0b6266d11bc92ac89569683068600f9596cef`。

## v1.3.3（2026-12-12）

- 摇一摇设置中增加系统“拿起手机亮屏”提示与排查说明。
- `key-assistant-v1.3.3.apk`，77448 字节，SHA-256 `3e652df2b8b86493df4f65dd645a9a2d34ebc0890c3349fe426358db69aaa9ca`。

## v1.3.2（2026-12-12）

- 修复摇一摇亮屏后立刻熄灭：亮屏锁持有到系统自动熄屏时间；唤醒后 1 秒内忽略熄屏动作。
- `key-assistant-v1.3.2.apk`，76236 字节，SHA-256 `c42e5880bd2eda58cbd64b4476bfd19801c1b3a78be4ce70137f309e4fe6db84`。

> v1.3.10–v1.3.13 为真机调试期间的本地构建，未发布。
