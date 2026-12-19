package com.gelab.adbkeeper;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Runs the periodic 15-minute check and the one-off boot re-checks. */
public class KeeperJobService extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        String src = params.getExtras() == null ? null : params.getExtras().getString(Keeper.EXTRA_SOURCE);
        if (src == null) {
            src = params.getJobId() == Keeper.JOB_PERIODIC ? "periodic" : "job#" + params.getJobId();
        }
        Keeper.ensure(this, src);
        return false; // work is synchronous and already done
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
