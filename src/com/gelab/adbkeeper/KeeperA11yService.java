package com.gelab.adbkeeper;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/**
 * Fallback that needs no broadcast: the system binds enabled accessibility services by itself after boot.
 * While bound it also watches adb_enabled (restores the moment it flips to 0) and listens for
 * SCREEN_ON / SCREEN_OFF / USER_PRESENT, which can only be received by runtime-registered receivers.
 * Does not read window content and never starts an Activity.
 */
public class KeeperA11yService extends AccessibilityService {
    static volatile boolean connected;

    private static final long EVENT_CHECK_INTERVAL_MS = 5L * 60L * 1000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private BroadcastReceiver screenReceiver;
    private ContentObserver adbObserver;
    private long lastEventCheck;

    @Override
    public void onCreate() {
        super.onCreate();
        registerHooks();
    }

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        connected = true;
        Keeper.prefs(this).edit().putLong(Keeper.K_A11Y_CONNECTED, System.currentTimeMillis()).commit();
        lastEventCheck = SystemClock.elapsedRealtime();
        Keeper.onTrigger(this, Keeper.TRIGGER_A11Y);
    }

    private void registerHooks() {
        if (screenReceiver == null) {
            screenReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String action = intent == null ? null : intent.getAction();
                    if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                        Keeper.cancelScreenRechecks(context);
                    } else if (Intent.ACTION_SCREEN_ON.equals(action)
                            || Intent.ACTION_USER_PRESENT.equals(action)) {
                        Keeper.markScreenWake(context, action);
                        Keeper.ensure(context, "screen-on");
                        Keeper.scheduleScreenRecheck(context, 1);
                    }
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_USER_PRESENT);
            try {
                registerReceiver(screenReceiver, f);
                Log.i(Keeper.TAG, "screen receiver registered in onCreate");
            } catch (RuntimeException re) {
                Log.w(Keeper.TAG, "registerReceiver failed: " + re);
                screenReceiver = null;
            }
        }
        if (adbObserver == null) {
            adbObserver = new ContentObserver(handler) {
                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    if (Keeper.readGlobal(KeeperA11yService.this, Settings.Global.ADB_ENABLED) != 1) {
                        Keeper.ensure(KeeperA11yService.this, "observer:adb_enabled");
                    }
                }
            };
            getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(Settings.Global.ADB_ENABLED), false, adbObserver);
        }
    }

    private void unregisterHooks() {
        if (screenReceiver != null) {
            try {
                unregisterReceiver(screenReceiver);
            } catch (RuntimeException ignored) {
                // already gone
            }
            screenReceiver = null;
        }
        if (adbObserver != null) {
            getContentResolver().unregisterContentObserver(adbObserver);
            adbObserver = null;
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Cheap opportunistic check, throttled; the event itself is ignored.
        long now = SystemClock.elapsedRealtime();
        if (now - lastEventCheck >= EVENT_CHECK_INTERVAL_MS) {
            lastEventCheck = now;
            Keeper.ensure(this, "a11y-event");
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        connected = false;
        unregisterHooks();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        connected = false;
        unregisterHooks();
        super.onDestroy();
    }
}
