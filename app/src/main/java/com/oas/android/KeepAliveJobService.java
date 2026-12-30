// SPDX-License-Identifier: AGPL-3.0-only
package com.oas.android;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** 系统定时唤醒：任务被后台查杀后按保存参数重新拉起。 */
public final class KeepAliveJobService extends JobService {
    @Override public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            try {
                KeepAliveManager.maybeResume(this);
            } finally {
                jobFinished(params, false);
            }
        }, "oasa-keepalive-job").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) { return false; }
}
