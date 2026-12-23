## 修复

- **来电后屏幕被 ColorOS 强制熄灭（本次核心问题）**：来电界面在获得窗口焦点后约 130 ms 会开启系统级“距离感应熄屏”（`PROXIMITY_SCREEN_OFF_WAKE_LOCK`，持有者 uid 1001）。该锁开启后整段响铃期间，系统会以 `windowmanager try to wakeup device while proximity positive` 拒绝所有应用的亮屏请求，所以在此之前无论亮屏锁、亮屏 Activity 还是定时重试都会被系统推翻。
  - 修复方式：加入一个透明、可穿透点击的焦点窗（`CallFocusActivity`）。它在响铃开始时立即显示，并在来电界面窗口出现（无障碍窗口事件）后以 150 ms 间隔持续置前，赶在来电界面的焦点回调开启距离锁之前接管焦点。
  - 实测结果：15:26 的来电中系统日志不再出现 `setUseProximityForceSuspend: true` 和 proximity positive 拒绝，来电界面注册了距离监听但没有拿到熄屏锁，整段响铃 `display interactive=true`，屏幕不再熄灭；系统接听/挂断按钮照常可点。
  - 挂断（接听、拒接、未接）后焦点窗立即结束，并用停止标志阻止任何残留的重试把它重新拉起。
- **长时间熄屏后摇一摇/抬起唤不醒**：ColorOS 睡眠待机会在熄屏约十分钟后接管传感器枢纽。现在每 10 分钟用 while-idle 闹钟重新挂靠摇一摇触发器，并新增 `USE_EXACT_ALARM`/`SCHEDULE_EXACT_ALARM` 保证重挂靠不漂移。
- **抬起唤醒（新增）**：使用厂商的 pick-up tilt 触发器，并利用“接近传感器是唤醒传感器”这一特性，在接近事件（手靠近/离袋）后短暂采样加速度计，确认真的被拿起才点亮屏幕，不依赖系统的“抬起亮屏”开关。
- 摇一摇等级 1–2 以及熄屏后 15 秒内仍要求真实摇动，避免把“放下手机”误判为唤醒；其余等级支持直接抬起点亮。

## 实测与验证

- OPPO PGIM10（c7b935a8，ColorOS 14 / Android 15），USB 调试现场实测：
  - 来电（15:26:29）：0.2 秒内屏幕点亮，`call focus hasFocus=true`；来电界面窗口事件后焦点保持在我们窗口；整段响铃每 2 秒记录 `call focus window interactive=true`，直至挂断。
  - 系统日志：`setUseProximityForceSuspend: true` 0 次，`try to wakeup device while proximity positive` 0 次（修复前同一测试分别为 1 次和 8 次）。
  - 来电界面仍正常显示、响铃，接听/挂断触控可用（焦点窗为 `FLAG_NOT_TOUCHABLE`，触摸直接落到系统通话界面）。
- 发布构建与实测构建仅相差挂断后的清理补丁（停止标志），响铃路径一致。

## 版本

- 版本 1.3.14（versionCode 30）。
- `key-assistant-v1.3.14.apk`，101820 字节
- SHA-256：`85417a071958d6c8136628571005fc7747f996801b8235b85d5b925c183b5579`
- 签名证书 SHA-256：`a96b0cc902993e2f657f9154bbce555ebbfec66f5fa05f2300633fa5fa8d0beb`
