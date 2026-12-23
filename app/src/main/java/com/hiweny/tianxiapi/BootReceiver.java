package com.hiweny.tianxiapi;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;

/** 开机自启 & 周期性看门狗：仅当用户希望运行时拉起服务。 */
public class BootReceiver extends BroadcastReceiver {

    private static final long WATCHDOG_INTERVAL_MS = 15L * 60 * 1000;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : String.valueOf(intent.getAction());
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || "com.hiweny.tianxiapi.action.WATCHDOG".equals(action)) {
            if (!Prefs.wantRunning(context)) return;
            if ("com.hiweny.tianxiapi.action.WATCHDOG".equals(action) && ApiService.RUNNING) {
                scheduleWatchdog(context); // 服务仍在运行，排出下一次唤醒
                return;
            }
            if (Intent.ACTION_BOOT_COMPLETED.equals(action) || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {
                if (!Prefs.bootStart(context)) return;
            }
            startService(context);
            scheduleWatchdog(context);
        }
    }

    public static void startService(Context context) {
        try {
            Intent i = new Intent(context, ApiService.class);
            i.setAction(ApiService.ACTION_RESTART);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i);
            } else {
                context.startService(i);
            }
        } catch (Exception e) {
            Log.add("[boot] 拉起服务失败: " + e);
        }
    }

    public static void scheduleWatchdog(Context context) {
        try {
            Intent i = new Intent(context, BootReceiver.class);
            i.setAction("com.hiweny.tianxiapi.action.WATCHDOG");
            PendingIntent pi = PendingIntent.getBroadcast(context, 9, i,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                // setAndAllowWhileIdle 可在 Doze 下触发；每次触发后在 onReceive 里重新排下一次
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + WATCHDOG_INTERVAL_MS, pi);
            }
        } catch (Exception ignore) {
        }
        try {
            JobScheduler js = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) {
                JobInfo job = new JobInfo.Builder(9101, new ComponentName(context, WatchdogJobService.class))
                        .setPeriodic(WATCHDOG_INTERVAL_MS)
                        .setPersisted(true)
                        .build();
                js.schedule(job);
            }
        } catch (Exception ignore) {
        }
    }

    public static void cancelWatchdog(Context context) {
        try {
            Intent i = new Intent(context, BootReceiver.class);
            i.setAction("com.hiweny.tianxiapi.action.WATCHDOG");
            PendingIntent pi = PendingIntent.getBroadcast(context, 9, i,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.cancel(pi);
        } catch (Exception ignore) {
        }
        try {
            JobScheduler js = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) js.cancel(9101);
        } catch (Exception ignore) {
        }
    }
}
