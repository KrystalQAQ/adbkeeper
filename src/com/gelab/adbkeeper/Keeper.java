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
import android.os.PowerManager;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Shared restore + trigger + scheduling logic used by every component. Never starts an Activity. */
final class Keeper {
    static final String TAG = "ADBKeeper";
    static final String PREFS = "keeper";
    static final String ACTION_ENSURE = "com.gelab.adbkeeper.action.ENSURE";
    static final String ACTION_SCREEN_RECHECK = "com.gelab.adbkeeper.action.SCREEN_RECHECK";
    static final String ACTION_MITV_STARTAPPS = "mitv.intent.action.STARTAPPS_PRIORITY_NORMAL";
    static final String ACTION_QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON";
    static final String TRIGGER_A11Y = "a11y";
    static final String EXTRA_SOURCE = "src";
    static final String PERM_WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS";
    static final String SECURE_ENABLED_A11Y = "enabled_accessibility_services";

    static final int JOB_PERIODIC = 1;
    static final int JOB_BOOT_BASE = 100;
    static final int ALARM_BURST_BASE = 200;
    static final int ALARM_SCREEN_RECHECK = 300;
    static final long PERIOD_MS = 15L * 60L * 1000L;
    static final long[] BOOT_RECHECK_MS = {15000L, 45000L, 120000L};
    static final long BURST_INTERVAL_MS = 60000L;
    static final int BURST_COUNT = 10;
    static final long SCREEN_RECHECK_INTERVAL_MS = 60000L;
    static final int SCREEN_RECHECK_COUNT = 20;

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
    static final String K_LAST_TRIGGER = "last_trigger";
    static final String K_LAST_TRIGGER_TIME = "last_trigger_time";
    static final String K_A11Y_CONNECTED = "a11y_connected";
    static final String K_LAST_ALARM_MODE = "last_alarm_mode";
    static final String K_LAST_SCREEN_WAKE = "last_screen_wake";
    static final String K_LAST_SCREEN_WAKE_SRC = "last_screen_wake_src";
    static final String K_LAST_REVIVAL = "last_revival";
    static final String K_LAST_REVIVAL_SRC = "last_revival_src";
    static final String K_REVIVAL_CONNECTED = "revival_connected";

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

    static boolean isBootTrigger(String t) {
        return Intent.ACTION_BOOT_COMPLETED.equals(t)
                || ACTION_QUICKBOOT.equals(t)
                || "com.htc.intent.action.QUICKBOOT_POWERON".equals(t)
                || ACTION_MITV_STARTAPPS.equals(t)
                || TRIGGER_A11Y.equals(t);
    }

    /**
     * Entry point for every trigger (broadcasts, a11y connect, screen on...).
     * Records the source, restores once, and for boot-type triggers schedules the re-check series.
     */
    static String onTrigger(Context c, String trigger) {
        if (trigger == null) {
            trigger = "unknown";
        }
        long now = System.currentTimeMillis();
        boolean boot = isBootTrigger(trigger);
        SharedPreferences.Editor e = prefs(c).edit()
                .putString(K_LAST_TRIGGER, trigger)
                .putLong(K_LAST_TRIGGER_TIME, now);
        if (boot) {
            e.putString(K_LAST_BOOT_ACTION, trigger).putLong(K_LAST_BOOT, now);
        }
        e.commit();
        Log.i(TAG, "[trigger:" + trigger + "]" + (boot ? " boot-type" : ""));
        String r = ensure(c, "trigger:" + trigger);
        if (boot) {
            scheduleBootRechecks(c);
            schedulePeriodic(c);
        }
        return r;
    }

    static void markScreenWake(Context c, String action) {
        long now = System.currentTimeMillis();
        prefs(c).edit()
                .putString(K_LAST_TRIGGER, action)
                .putLong(K_LAST_TRIGGER_TIME, now)
                .putLong(K_LAST_SCREEN_WAKE, now)
                .putString(K_LAST_SCREEN_WAKE_SRC, "screen-on")
                .commit();
        Log.i(TAG, "[trigger:" + action + "] source=screen-on");
    }

    /**
     * Makes sure adb_enabled and development_settings_enabled are 1. Records check / restore /
     * failure details to SharedPreferences. Idempotent.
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

    // ---------------------------------------------------------------- accessibility

    static ComponentName a11yComponent(Context c) {
        return new ComponentName(c, KeeperA11yService.class);
    }

    /** True when our service is listed in Settings.Secure enabled_accessibility_services. */
    static boolean isA11yEnabled(Context c) {
        String list = Settings.Secure.getString(c.getContentResolver(), SECURE_ENABLED_A11Y);
        if (list == null || list.length() == 0) {
            return false;
        }
        ComponentName me = a11yComponent(c);
        for (String item : list.split(":")) {
            ComponentName cn = ComponentName.unflattenFromString(item.trim());
            if (me.equals(cn)) {
                return true;
            }
        }
        return false;
    }

    /** Re-adds our accessibility service without overwriting other enabled services. */
    static boolean ensureA11yServiceEnabled(Context c) {
        ContentResolver cr = c.getContentResolver();
        if (!hasWriteSecure(c)) {
            Log.e(TAG, "revival cannot restore accessibility service: WRITE_SECURE_SETTINGS not granted");
            return false;
        }
        ComponentName target = a11yComponent(c);
        String flattened = target.flattenToString();
        String current = Settings.Secure.getString(cr, SECURE_ENABLED_A11Y);
        Set<String> entries = new LinkedHashSet<String>();
        boolean found = false;
        if (current != null && current.length() > 0) {
            for (String raw : current.split(":")) {
                String item = raw.trim();
                if (item.length() == 0) {
                    continue;
                }
                ComponentName parsed = ComponentName.unflattenFromString(item);
                if (target.equals(parsed)) {
                    if (!found) {
                        entries.add(flattened);
                        found = true;
                    }
                } else {
                    entries.add(item);
                }
            }
        }
        if (!found) {
            entries.add(flattened);
        }
        List<String> list = new ArrayList<String>(entries);
        StringBuilder joined = new StringBuilder();
        for (String item : list) {
            if (joined.length() > 0) {
                joined.append(':');
            }
            joined.append(item);
        }
        try {
            Settings.Secure.putString(cr, SECURE_ENABLED_A11Y, joined.toString());
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            boolean enabled = isA11yEnabled(c);
            Log.i(TAG, "revival accessibility service restore -> " + enabled + ", entries=" + joined);
            return enabled;
        } catch (RuntimeException re) {
            Log.e(TAG, "revival failed to restore accessibility service", re);
            return false;
        }
    }

    // ---------------------------------------------------------------- scheduling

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

    static boolean canExactAlarm(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return false;
        }
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
    }

    /** Exact-while-idle when allowed, otherwise falls back to an inexact alarm. Returns the mode used. */
    private static String setAlarm(Context c, AlarmManager am, long triggerElapsed, PendingIntent pi) {
        try {
            if (canExactAlarm(c)) {
                if (Build.VERSION.SDK_INT >= 23) {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pi);
                } else {
                    am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pi);
                }
                return "exact";
            }
        } catch (SecurityException se) {
            Log.w(TAG, "exact alarm denied, falling back: " + se.getMessage());
        }
        if (Build.VERSION.SDK_INT >= 23) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pi);
        } else {
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pi);
        }
        return "inexact";
    }

    private static PendingIntent ensureIntent(Context c, int requestCode, String src) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        Intent it = new Intent(c, EnsureReceiver.class)
                .setAction(ACTION_ENSURE)
                .putExtra(EXTRA_SOURCE, src);
        return PendingIntent.getBroadcast(c, requestCode, it, flags);
    }

    private static PendingIntent screenRecheckIntent(Context c, int step, boolean noCreate) {
        int flags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        if (noCreate) {
            flags |= PendingIntent.FLAG_NO_CREATE;
        } else {
            flags |= PendingIntent.FLAG_UPDATE_CURRENT;
        }
        Intent it = new Intent(c, EnsureReceiver.class)
                .setAction(ACTION_SCREEN_RECHECK)
                .putExtra("screen_step", step);
        return PendingIntent.getBroadcast(c, ALARM_SCREEN_RECHECK, it, flags);
    }

    static void scheduleScreenRecheck(Context c, int step) {
        if (step < 1 || step > SCREEN_RECHECK_COUNT) {
            return;
        }
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        String mode = setAlarm(c, am,
                SystemClock.elapsedRealtime() + SCREEN_RECHECK_INTERVAL_MS,
                screenRecheckIntent(c, step, false));
        Log.i(TAG, "screen re-check " + step + "/" + SCREEN_RECHECK_COUNT + " scheduled, alarm mode=" + mode);
    }

    static void cancelScreenRechecks(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = screenRecheckIntent(c, 1, true);
        if (am != null && pi != null) {
            am.cancel(pi);
            pi.cancel();
        }
        Log.i(TAG, "screen re-check chain cancelled");
    }

    static void runScreenRecheck(Context c, int step) {
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        if (pm == null || !pm.isInteractive()) {
            cancelScreenRechecks(c);
            return;
        }
        ensure(c, "screen-on");
        if (step < SCREEN_RECHECK_COUNT) {
            scheduleScreenRecheck(c, step + 1);
        } else {
            Log.i(TAG, "screen re-check chain completed");
        }
    }

    /**
     * After a boot-type trigger: re-checks at 15s / 45s / 120s (one-off jobs + alarms) and a burst of
     * 10 alarm re-checks, one every 60s. Same request codes / job ids, so a later trigger replaces
     * the series instead of stacking it. ensure() is idempotent.
     */
    static void scheduleBootRechecks(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        long base = SystemClock.elapsedRealtime();
        String mode = "none";
        for (int i = 0; i < BOOT_RECHECK_MS.length; i++) {
            long delay = BOOT_RECHECK_MS[i];
            String src = "boot+" + (delay / 1000L) + "s";
            if (js != null) {
                PersistableBundle extras = new PersistableBundle();
                extras.putString(EXTRA_SOURCE, src + "(job)");
                js.schedule(new JobInfo.Builder(JOB_BOOT_BASE + i, new ComponentName(c, KeeperJobService.class))
                        .setMinimumLatency(delay)
                        .setOverrideDeadline(delay + 5000L)
                        .setExtras(extras)
                        .build());
            }
            if (am != null) {
                mode = setAlarm(c, am, base + delay, ensureIntent(c, JOB_BOOT_BASE + i, src + "(alarm)"));
            }
        }
        if (am != null) {
            for (int n = 1; n <= BURST_COUNT; n++) {
                String src = "burst " + n + "/" + BURST_COUNT;
                mode = setAlarm(c, am, base + n * BURST_INTERVAL_MS, ensureIntent(c, ALARM_BURST_BASE + n, src));
            }
        }
        prefs(c).edit().putString(K_LAST_ALARM_MODE, mode).commit();
        Log.i(TAG, "boot re-checks scheduled, alarm mode=" + mode);
    }

    static String fmt(long t) {
        if (t <= 0) {
            return "从未";
        }
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date(t));
    }
}
