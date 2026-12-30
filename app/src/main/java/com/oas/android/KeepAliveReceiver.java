// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 看门狗 / 开机 / 解锁等广播：任务被系统杀掉后尝试恢复。 */
public final class KeepAliveReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        if (!KeepAliveManager.hasDesiredTask(context)) return;
        if (KeepAliveManager.ACTION_WATCHDOG.equals(action)) {
            KeepAliveManager.maybeResume(context);
            KeepAliveManager.scheduleWatchdog(context);
            return;
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_USER_PRESENT.equals(action)
                || Intent.ACTION_POWER_CONNECTED.equals(action)) {
            KeepAliveManager.maybeResume(context);
            KeepAliveManager.scheduleWatchdog(context);
        }
    }
}
