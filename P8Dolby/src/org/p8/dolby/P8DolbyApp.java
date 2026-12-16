package org.p8.dolby;

import android.app.Application;
import android.os.UserManager;

/**
 * Persistent process entry point: keeps the global Dolby DAP effect alive.
 *
 * <p>Persistent system apps can be started before the credential-encrypted user storage is
 * unlocked.  SharedPreferences are not available at that point, so the initial engine start is
 * deferred to {@link BootReceiver} / the first unlocked process start.
 */
public class P8DolbyApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        UserManager userManager = getSystemService(UserManager.class);
        if (userManager != null && userManager.isUserUnlocked()) {
            DolbyEngine.get(this).start();
        }
    }
}
