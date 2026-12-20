package com.gelab.adbkeeper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Exported receiver for action com.gelab.adbkeeper.action.ENSURE (also used by boot re-check alarms).
 * Test: adb shell am broadcast -n com.gelab.adbkeeper/.EnsureReceiver
 */
public class EnsureReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null && Keeper.ACTION_SCREEN_RECHECK.equals(intent.getAction())) {
            Keeper.runScreenRecheck(context, intent.getIntExtra("screen_step", 1));
            return;
        }
        String src = intent == null ? null : intent.getStringExtra(Keeper.EXTRA_SOURCE);
        if (src == null) {
            src = "broadcast";
        }
        String result = Keeper.ensure(context, src);
        if (isOrderedBroadcast()) {
            // `am broadcast` waits for the result, so this shows up in its output as data="..."
            setResultCode(1);
            setResultData(result);
        }
    }
}
