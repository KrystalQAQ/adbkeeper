package com.gelab.adbkeeper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Manifest receiver for boot-type broadcasts (BOOT_COMPLETED, QUICKBOOT_POWERON,
 * mitv STARTAPPS_PRIORITY_NORMAL) plus USER_PRESENT / MY_PACKAGE_REPLACED. Never starts an Activity.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        Keeper.onTrigger(context, action);
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            // App upgraded: keep the periodic job alive.
            Keeper.schedulePeriodic(context);
        }
    }
}
