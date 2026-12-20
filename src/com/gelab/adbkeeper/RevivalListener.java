package com.gelab.adbkeeper;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.service.notification.NotificationListenerService;
import android.util.Log;

/** Notification-listener binding is a second revival path if Xiaomi force-stops the app in standby. */
public class RevivalListener extends NotificationListenerService {
    private static volatile boolean connected;

    private BroadcastReceiver screenReceiver;

    static boolean isConnected() {
        return connected;
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        connected = true;
        long now = System.currentTimeMillis();
        Keeper.prefs(this).edit()
                .putBoolean(Keeper.K_REVIVAL_CONNECTED, true)
                .putLong(Keeper.K_LAST_REVIVAL, now)
                .putString(Keeper.K_LAST_REVIVAL_SRC, "revival")
                .commit();
        Log.i(Keeper.TAG, "[trigger:revival] notification listener connected");

        Keeper.ensureA11yServiceEnabled(this);
        Keeper.ensure(this, "revival");
        registerScreenReceiver();
        Keeper.schedulePeriodic(this);
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
        Keeper.prefs(this).edit().putBoolean(Keeper.K_REVIVAL_CONNECTED, false).commit();
        unregisterScreenReceiver();
        Log.w(Keeper.TAG, "notification listener binding died; requesting rebind");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            requestRebind(new ComponentName(this, RevivalListener.class));
        }
        super.onListenerDisconnected();
    }

    private void registerScreenReceiver() {
        if (screenReceiver != null) {
            return;
        }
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
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        try {
            registerReceiver(screenReceiver, filter);
            Log.i(Keeper.TAG, "revival screen receiver registered");
        } catch (RuntimeException re) {
            screenReceiver = null;
            Log.e(Keeper.TAG, "revival screen receiver registration failed", re);
        }
    }

    private void unregisterScreenReceiver() {
        if (screenReceiver == null) {
            return;
        }
        try {
            unregisterReceiver(screenReceiver);
        } catch (RuntimeException ignored) {
            // The service may be tearing down while the receiver is already gone.
        }
        screenReceiver = null;
    }

    @Override
    public void onDestroy() {
        connected = false;
        Keeper.prefs(this).edit().putBoolean(Keeper.K_REVIVAL_CONNECTED, false).commit();
        unregisterScreenReceiver();
        super.onDestroy();
    }
}
