// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * 防止系统在后台查杀任务：保存运行中的启动参数，被系统杀掉后由看门狗（JobScheduler + Alarm）自动拉起继续；
 * 同时给出电池优化 / 厂商自启动设置的入口。
 *
 * 任务正常结束或用户手动停止时会清掉恢复标记，只有“运行中被系统杀掉”才会被恢复。
 */
public final class KeepAliveManager {
    static final String ACTION_WATCHDOG = "com.oas.android.KEEPALIVE_WATCHDOG";
    private static final String PREFS = "keepalive";
    private static final String KEY_DESIRED = "desired";
    private static final String KEY_INTENT = "intent";
    private static final String KEY_LAST_RESUME = "lastResumeAt";
    private static final int JOB_ID = 0x4f415331;
    private static final long JOB_INTERVAL_MS = 15 * 60 * 1000L;
    private static final long ALARM_INTERVAL_MS = 10 * 60 * 1000L;
    private static final long RESUME_THROTTLE_MS = 60 * 1000L;

    private KeepAliveManager() {
    }

    /** 设置里的“被杀后自动恢复”开关，默认开启。 */
    public static boolean autoResumeEnabled(Context context) {
        return context.getSharedPreferences("MainActivity", 0).getBoolean("autoResume", true);
    }

    public static boolean hasDesiredTask(Context context) {
        try {
            return context.getSharedPreferences(PREFS, 0).getBoolean(KEY_DESIRED, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 任务开始（或恢复）时调用：保存启动 Intent 并挂上看门狗。 */
    public static void recordTaskStart(Context context, Intent intent) {
        try {
            SharedPreferences.Editor edit = context.getSharedPreferences(PREFS, 0).edit();
            edit.putBoolean(KEY_DESIRED, autoResumeEnabled(context));
            edit.putString(KEY_INTENT, intent == null ? "" : intent.toUri(Intent.URI_INTENT_SCHEME));
            edit.remove(KEY_LAST_RESUME);
            edit.apply();
            scheduleWatchdog(context);
        } catch (Throwable error) {
            android.util.Log.w("OAS", "Record keep-alive task", error);
        }
    }

    /** 任务正常结束 / 用户手动停止时调用：清除恢复标记。 */
    public static void recordTaskEnd(Context context) {
        try {
            context.getSharedPreferences(PREFS, 0).edit()
                    .putBoolean(KEY_DESIRED, false)
                    .remove(KEY_INTENT)
                    .remove(KEY_LAST_RESUME)
                    .apply();
            cancelWatchdog(context);
        } catch (Throwable error) {
            android.util.Log.w("OAS", "Clear keep-alive task", error);
        }
    }

    /** 取出上次保存的启动 Intent（供系统重启服务或看门狗恢复使用）。 */
    public static Intent restoreIntent(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, 0);
            String saved = prefs.getString(KEY_INTENT, "");
            if (saved == null || saved.isEmpty()) return null;
            Intent intent = Intent.parseUri(saved, Intent.URI_INTENT_SCHEME);
            intent.setClass(context, MonitorService.class);
            intent.setComponent(new ComponentName(context, MonitorService.class));
            return intent;
        } catch (Throwable error) {
            android.util.Log.w("OAS", "Restore keep-alive intent", error);
            return null;
        }
    }

    /** 看门狗触发时调用：任务应当还在运行但进程没了，就按原参数重新拉起服务。 */
    public static void maybeResume(Context context) {
        if (!hasDesiredTask(context) || !autoResumeEnabled(context)) return;
        OasApp app = (OasApp) context.getApplicationContext();
        if (app != null && app.session != null && app.session.taskActive.get()) return;
        SharedPreferences prefs = context.getSharedPreferences(PREFS, 0);
        long now = SystemClock.elapsedRealtime();
        long last = prefs.getLong(KEY_LAST_RESUME, 0);
        if (last != 0 && now - last < RESUME_THROTTLE_MS) return;
        prefs.edit().putLong(KEY_LAST_RESUME, now).apply();
        try {
            Intent intent = restoreIntent(context);
            if (intent == null || intent.getAction() == null || intent.getAction().isEmpty()) return;
            context.startForegroundService(intent);
            android.util.Log.i("OAS", "Keep-alive restart requested: " + intent.getAction());
        } catch (Throwable error) {
            // 没有悬浮窗等后台启动豁免时可能被系统拒绝，留到下次唤醒再试
            android.util.Log.w("OAS", "Keep-alive restart failed", error);
        }
    }

    public static void scheduleWatchdog(Context context) {
        if (!hasDesiredTask(context)) return;
        try {
            JobScheduler jobs = context.getSystemService(JobScheduler.class);
            if (jobs != null && jobs.getPendingJob(JOB_ID) == null) {
                JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(context, KeepAliveJobService.class))
                        .setPeriodic(JOB_INTERVAL_MS)
                        .setPersisted(true)
                        .build();
                jobs.schedule(job);
            }
        } catch (Throwable error) {
            android.util.Log.w("OAS", "Schedule keep-alive job", error);
        }
        try {
            AlarmManager alarms = context.getSystemService(AlarmManager.class);
            if (alarms == null) return;
            Intent action = new Intent(context, KeepAliveReceiver.class)
                    .setAction(ACTION_WATCHDOG)
                    .setPackage(context.getPackageName());
            PendingIntent pending = PendingIntent.getBroadcast(context, 1, action,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            long when = SystemClock.elapsedRealtime() + ALARM_INTERVAL_MS;
            try {
                if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, when, pending);
                } else {
                    alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, when, pending);
                }
            } catch (SecurityException denied) {
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, when, pending);
            }
        } catch (Throwable error) {
            android.util.Log.w("OAS", "Schedule keep-alive alarm", error);
        }
    }

    public static void cancelWatchdog(Context context) {
        try {
            JobScheduler jobs = context.getSystemService(JobScheduler.class);
            if (jobs != null) jobs.cancel(JOB_ID);
        } catch (Throwable ignored) {
        }
        try {
            AlarmManager alarms = context.getSystemService(AlarmManager.class);
            if (alarms != null) {
                PendingIntent pending = PendingIntent.getBroadcast(context, 1,
                        new Intent(context, KeepAliveReceiver.class).setAction(ACTION_WATCHDOG).setPackage(context.getPackageName()),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                alarms.cancel(pending);
                pending.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 是否已经在系统电池优化白名单里。 */
    public static boolean isIgnoringBatteryOptimizations(Context context) {
        try {
            PowerManager power = context.getSystemService(PowerManager.class);
            return power != null && power.isIgnoringBatteryOptimizations(context.getPackageName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 弹出系统的“忽略电池优化”确认框。 */
    public static void requestIgnoreBatteryOptimizations(Activity activity) {
        try {
            activity.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + activity.getPackageName())));
        } catch (Throwable error) {
            try {
                activity.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable ignored) {
            }
        }
    }

    /** 打开 ColorOS/OxygenOS/realme UI 的自启动 / 耗电管理页面；找不到时回退到本应用详情页。 */
    public static boolean openVendorBackgroundSettings(Activity activity) {
        String[][] candidates = {
                {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
                {"com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"},
                {"com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"},
                {"com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"},
                {"com.coloros.oppoguardelf", "com.coloros.oppoguardelf.PowerManagerActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.apps.track.AppProtectActivity"},
        };
        for (String[] candidate : candidates) {
            try {
                Intent intent = new Intent().setComponent(new ComponentName(candidate[0], candidate[1]));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(intent);
                return true;
            } catch (Throwable ignored) {
            }
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + activity.getPackageName())));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
