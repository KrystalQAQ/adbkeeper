package com.gelab.adbkeeper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** BOOT_COMPLETED: restore immediately, then re-check at 15s / 45s / 120s. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) {
            action = "unknown";
        }
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            // App upgraded: keep the periodic job alive and do one check.
            Keeper.schedulePeriodic(context);
            Keeper.ensure(context, "package-replaced");
            return;
        }
        Keeper.markBoot(context, action);
        Keeper.ensure(context, "boot");
        Keeper.scheduleBootRechecks(context);
        Keeper.schedulePeriodic(context);
    }
}
