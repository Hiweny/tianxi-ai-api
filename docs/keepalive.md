# 后台保活设计

Android 对后台进程限制越来越严格，本项目采用“前台服务 + 常驻通知 + 唤醒锁 + 看门狗 + 开机自启”的组合方案，尽量让本地 API 服务在锁屏和切换应用后继续运行。

## 实现清单

| 手段 | 位置 | 说明 |
| --- | --- | --- |
| 前台服务 | `ApiService` + `AndroidManifest.xml` | `foregroundServiceType="specialUse"`，声明 `FOREGROUND_SERVICE_SPECIAL_USE` 权限和 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`；`onStartCommand` 返回 `START_STICKY` |
| 常驻通知 | `ApiService.buildNotification()` | 独立通知渠道 `tianxi_api_foreground_v2`（IMPORTANCE_DEFAULT、无声音/震动、锁屏可见）；`setOngoing(true)` 不可划掉；`setForegroundServiceBehavior(FOREGROUND_SERVICE_IMMEDIATE)` 立即显示；文案精简为「天禧 API · 运行中 / 端口 8787 · 已调用 N 次 · 最近 模型 耗时」，随每次 API 调用实时刷新；带“停止服务”操作按钮 |
| `onTaskRemoved` 自拉起 | `ApiService.onTaskRemoved()` | 从最近任务划掉 App 时，若 `wantRunning` 仍为 true，1.2 秒后用 `AlarmManager` 重新拉起服务 |
| 开机自启 | `BootReceiver` | 监听 `BOOT_COMPLETED` / `QUICKBOOT_POWERON` / `MY_PACKAGE_REPLACED`，在“开机自启”和“希望运行”同时为 true 时启动前台服务 |
| 15 分钟看门狗 | `BootReceiver.scheduleWatchdog()` | `AlarmManager.setInexactRepeating` 每 15 分钟触发一次；若服务未运行且 `wantRunning=true` 则拉起 |
| CPU 唤醒锁 | `ApiService.acquireLocks()` | `PARTIAL_WAKE_LOCK`，避免 CPU 休眠导致连接中断 |
| Wi-Fi 锁 | `ApiService.acquireLocks()` | `WIFI_MODE_FULL_HIGH_PERF`，降低 Wi-Fi 休眠断流概率 |
| 电池优化白名单 | 首页“电池优化白名单”按钮 | 请求 `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`，用户允许后系统减少后台限制 |
| AlarmManager（Doze 兼容） | `BootReceiver.scheduleWatchdog()` | 使用 `setAndAllowWhileIdle` + `ELAPSED_REALTIME_WAKEUP`，每 15 分钟唤醒检查；每次触发后重新排下一次；服务仍在运行也会续排 |
| JobScheduler 兜底 | `WatchdogJobService`（`setPersisted(true)`，15 分钟周期） | 部分 OEM 清理 AlarmManager 后仍可通过 JobScheduler 拉起服务；取消服务时一并 cancel |
| 任务划掉自拉起 | `onTaskRemoved` | 使用 `PendingIntent.getForegroundService` + `setAndAllowWhileIdle`（1.2s 后）重启服务 |
| 通知权限引导 | 首页“常驻通知”状态条 + 启动时自动请求 | Android 13+ 必须授予 `POST_NOTIFICATIONS`，否则前台服务通知不会显示；未授权时首页会有红色提示，点击重新授权或打开系统通知设置 |
| 停止行为 | 首页“停止服务”或通知“停止服务” | 同时把 `wantRunning` 置为 false 并取消看门狗，避免用户主动停止后又被自动拉起 |

## 使用建议（国产 ROM）

- 首次启动时允许通知权限（Android 13+）；通知栏应出现“天禧 API 常驻运行中”的常驻通知；
- 点击首页“电池优化白名单”，允许应用忽略电池优化；
- 在系统设置中允许“自启动 / 后台运行”；
- 多任务界面下拉/长按 App 选择“锁定”，防止一键清理；
- 如果长时间不用，可在首页停止服务以省电。

## 保活边界

- 部分厂商的“超级省电/深度睡眠”仍可能冻结进程；此时重新打开 App 会自动恢复服务（`onResume` 检测 `wantRunning`）。
- 看门狗使用非精确闹钟，触发时间可能有几分钟偏差，这是 Android 省电策略限制，属于正常现象。
- 若系统在开发者选项中开启了“不保留活动”或强制限制后台，保活可能失效。
