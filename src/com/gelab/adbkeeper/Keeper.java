package com.gelab.adbkeeper;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Shared restore + scheduling logic used by every component. */
final class Keeper {
    static final String TAG = "ADBKeeper";
    static final String PREFS = "keeper";
    static final String ACTION_ENSURE = "com.gelab.adbkeeper.action.ENSURE";
    static final String EXTRA_SOURCE = "src";
    static final String PERM_WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS";

    static final int JOB_PERIODIC = 1;
    static final int JOB_BOOT_BASE = 100;
    static final long PERIOD_MS = 15L * 60L * 1000L;
    static final long[] BOOT_RECHECK_MS = {15000L, 45000L, 120000L};

    static final String K_LAST_CHECK = "last_check";
    static final String K_LAST_CHECK_SRC = "last_check_src";
    static final String K_LAST_CHECK_RESULT = "last_check_result";
    static final String K_LAST_RESTORE = "last_restore";
    static final String K_LAST_RESTORE_SRC = "last_restore_src";
    static final String K_RESTORE_COUNT = "restore_count";
    static final String K_LAST_ERROR = "last_error";
    static final String K_LAST_ERROR_TIME = "last_error_time";
    static final String K_FAIL_COUNT = "fail_count";
    static final String K_LAST_BOOT = "last_boot";
    static final String K_LAST_BOOT_ACTION = "last_boot_action";

    private Keeper() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Returns the Settings.Global int value, or -1 when the key is absent. */
    static int readGlobal(Context c, String key) {
        return Settings.Global.getInt(c.getContentResolver(), key, -1);
    }

    static boolean hasWriteSecure(Context c) {
        return c.checkCallingOrSelfPermission(PERM_WRITE_SECURE) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Makes sure adb_enabled and development_settings_enabled are 1.
     * Records check / restore / failure details to SharedPreferences.
     */
    static synchronized String ensure(Context c, String source) {
        ContentResolver cr = c.getContentResolver();
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit();
        long now = System.currentTimeMillis();
        e.putLong(K_LAST_CHECK, now).putString(K_LAST_CHECK_SRC, source);

        int adbBefore = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0);
        int devBefore = Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0);
        String result;
        try {
            // Developer options first: some builds turn adb off again while dev settings are off.
            if (devBefore != 1) {
                Settings.Global.putInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1);
            }
            if (adbBefore != 1) {
                Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1);
            }
            int adbAfter = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0);
            int devAfter = Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0);

            if (adbBefore != 1 && adbAfter == 1) {
                e.putLong(K_LAST_RESTORE, now)
                        .putString(K_LAST_RESTORE_SRC, source)
                        .putInt(K_RESTORE_COUNT, p.getInt(K_RESTORE_COUNT, 0) + 1);
                result = "已恢复：adb_enabled " + adbBefore + " → 1";
            } else if (adbAfter == 1) {
                result = "正常：adb_enabled 已是 1";
            } else {
                result = "异常：写入后 adb_enabled 仍为 " + adbAfter;
                recordError(e, p, now, result);
            }
            if (devBefore != 1) {
                result += "；development_settings_enabled " + devBefore + " → " + devAfter;
            }
        } catch (SecurityException se) {
            result = "写入失败（SecurityException，未授予 WRITE_SECURE_SETTINGS？）：" + se.getMessage();
            recordError(e, p, now, result);
        } catch (RuntimeException re) {
            result = "写入失败（" + re.getClass().getSimpleName() + "）：" + re.getMessage();
            recordError(e, p, now, result);
        }
        e.putString(K_LAST_CHECK_RESULT, result);
        e.commit(); // synchronous: the process may be killed right after a receiver/job returns
        Log.i(TAG, "[" + source + "] " + result);
        return result;
    }

    private static void recordError(SharedPreferences.Editor e, SharedPreferences p, long now, String msg) {
        e.putString(K_LAST_ERROR, msg)
                .putLong(K_LAST_ERROR_TIME, now)
                .putInt(K_FAIL_COUNT, p.getInt(K_FAIL_COUNT, 0) + 1);
    }

    static void markBoot(Context c, String action) {
        prefs(c).edit()
                .putLong(K_LAST_BOOT, System.currentTimeMillis())
                .putString(K_LAST_BOOT_ACTION, action)
                .commit();
    }

    /** Periodic 15-minute persisted job. Re-scheduling replaces the existing job with the same id. */
    static boolean schedulePeriodic(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) {
            return false;
        }
        PersistableBundle extras = new PersistableBundle();
        extras.putString(EXTRA_SOURCE, "periodic");
        JobInfo.Builder b = new JobInfo.Builder(JOB_PERIODIC, new ComponentName(c, KeeperJobService.class))
                .setPersisted(true)
                .setExtras(extras);
        if (Build.VERSION.SDK_INT >= 24) {
            b.setPeriodic(PERIOD_MS, 5L * 60L * 1000L);
        } else {
            b.setPeriodic(PERIOD_MS);
        }
        int r = js.schedule(b.build());
        Log.i(TAG, "schedulePeriodic -> " + r);
        return r == JobScheduler.RESULT_SUCCESS;
    }

    static boolean isPeriodicScheduled(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) {
            return false;
        }
        List<JobInfo> jobs = js.getAllPendingJobs();
        if (jobs == null) {
            return false;
        }
        for (JobInfo j : jobs) {
            if (j.getId() == JOB_PERIODIC) {
                return true;
            }
        }
        return false;
    }

    /**
     * Re-checks 15s / 45s / 120s after boot. Uses both one-off jobs and inexact alarms;
     * ensure() is idempotent, so a duplicate run is harmless and either path alone is enough.
     */
    static void scheduleBootRechecks(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        for (int i = 0; i < BOOT_RECHECK_MS.length; i++) {
            long delay = BOOT_RECHECK_MS[i];
            String src = "boot+" + (delay / 1000L) + "s";
            if (js != null) {
                PersistableBundle extras = new PersistableBundle();
                extras.putString(EXTRA_SOURCE, src + "(job)");
                JobInfo info = new JobInfo.Builder(JOB_BOOT_BASE + i, new ComponentName(c, KeeperJobService.class))
                        .setMinimumLatency(delay)
                        .setOverrideDeadline(delay + 5000L)
                        .setExtras(extras)
                        .build();
                js.schedule(info);
            }
            if (am != null) {
                Intent it = new Intent(c, EnsureReceiver.class)
                        .setAction(ACTION_ENSURE)
                        .putExtra(EXTRA_SOURCE, src + "(alarm)");
                PendingIntent pi = PendingIntent.getBroadcast(c, JOB_BOOT_BASE + i, it, piFlags);
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delay, pi);
            }
        }
    }

    static String fmt(long t) {
        if (t <= 0) {
            return "从未";
        }
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date(t));
    }
}
