package org.p8.performance;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Re-applies the saved performance profile after boot. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        if (!PerformanceModeManager.hasSavedMode(context)) {
            return;
        }
        final int mode = PerformanceModeManager.getMode(context);
        if (PerformanceModeManager.applyMode(context, mode)) {
            // Migrate legacy SharedPreferences state to Settings.Secure on boot.
            PerformanceModeManager.saveMode(context, mode);
        }
        PerformanceModeManager.notifyTile(context);
    }
}
