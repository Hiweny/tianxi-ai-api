package com.hiweny.tianxiapi;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** JobScheduler 兜底：系统允许时周期性检查服务是否存活并拉起。 */
public class WatchdogJobService extends JobService {

    @Override
    public boolean onStartJob(JobParameters params) {
        try {
            if (Prefs.wantRunning(this) && !ApiService.isRunning()) {
                Log.add("[watchdog] JobScheduler 检测到服务未运行，尝试拉起");
                BootReceiver.startService(this);
            }
        } catch (Exception ignore) {
        }
        jobFinished(params, false);
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
