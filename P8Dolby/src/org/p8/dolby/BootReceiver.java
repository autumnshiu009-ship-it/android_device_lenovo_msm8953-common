package org.p8.dolby;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Re-applies the saved Dolby configuration after boot.  The persistent app process owns the
 * DAP effect; this receiver only asks the shared engine to start/restore it.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        DolbyEngine engine = DolbyEngine.get(context);
        engine.start();
    }
}
