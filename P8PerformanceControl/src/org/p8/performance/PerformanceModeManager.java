package org.p8.performance;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.IBinder;
import android.os.IPowerManager;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.provider.Settings;
import android.service.quicksettings.TileService;
import android.util.Log;

/** Applies Lenovo P8 performance profiles through the standard PowerHAL modes. */
public final class PerformanceModeManager {
    private static final String TAG = "P8Performance";
    private static final String PREFS = "p8_performance";
    private static final String KEY_MODE = "mode";

    /** Authoritative settings key shared with the Settings app. */
    public static final String SECURE_KEY = "p8_performance_mode";

    public static final int MODE_BALANCED = 0;
    public static final int MODE_PERFORMANCE = 1;
    public static final int MODE_POWER_SAVE = 2;

    // Keep in sync with PowerManagerInternal / aidl.android.hardware.power.Mode.
    private static final int POWER_MODE_LOW_POWER = 1;
    private static final int POWER_MODE_FIXED_PERFORMANCE = 3;

    private PerformanceModeManager() {
    }

    public static int getMode(Context context) {
        final int secureMode = readSecureMode(context);
        if (secureMode >= MODE_BALANCED && secureMode <= MODE_POWER_SAVE) {
            return secureMode;
        }
        // Migration fallback: read the legacy SharedPreferences value if Settings.Secure
        // has not been populated yet.
        final SharedPreferences prefs = getPrefs(context);
        if (prefs.contains(KEY_MODE)) {
            final int legacyMode = prefs.getInt(KEY_MODE, MODE_BALANCED);
            if (legacyMode >= MODE_BALANCED && legacyMode <= MODE_POWER_SAVE) {
                return legacyMode;
            }
        }
        return MODE_BALANCED;
    }

    public static boolean hasSavedMode(Context context) {
        final int secureMode = readSecureMode(context);
        if (secureMode >= MODE_BALANCED && secureMode <= MODE_POWER_SAVE) {
            return true;
        }
        return getPrefs(context).contains(KEY_MODE);
    }

    public static boolean setMode(Context context, int mode) {
        if (mode < MODE_BALANCED || mode > MODE_POWER_SAVE) {
            return false;
        }
        if (!applyMode(context, mode)) {
            return false;
        }
        saveMode(context, mode);
        notifyTile(context);
        return true;
    }

    /** Persists the authoritative mode to Settings.Secure. */
    static boolean saveMode(Context context, int mode) {
        if (mode < MODE_BALANCED || mode > MODE_POWER_SAVE) {
            return false;
        }
        try {
            final boolean saved = Settings.Secure.putInt(
                    context.getContentResolver(), SECURE_KEY, mode);
            if (!saved) {
                Log.w(TAG, "Settings.Secure.putInt(" + SECURE_KEY + ", " + mode
                        + ") returned false");
            }
            return saved;
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to persist " + SECURE_KEY + "=" + mode, e);
            return false;
        }
    }

    static boolean applyMode(Context context, int mode) {
        if (mode < MODE_BALANCED || mode > MODE_POWER_SAVE) {
            Log.w(TAG, "applyMode: invalid mode " + mode);
            return false;
        }
        if (mode == MODE_PERFORMANCE) {
            // End the profile being replaced before enabling the new PowerHAL hint.
            final boolean lowPowerDisabled = setPowerMode(POWER_MODE_LOW_POWER, false);
            if (!lowPowerDisabled) {
                Log.w(TAG, "applyMode(performance): disabling LOW_POWER returned false;"
                        + " continuing");
            }
            final boolean enabled = setPowerMode(POWER_MODE_FIXED_PERFORMANCE, true);
            Log.i(TAG, "applyMode(performance): disable LOW_POWER=" + lowPowerDisabled
                    + ", enable FIXED_PERFORMANCE=" + enabled);
            return enabled;
        }
        if (mode == MODE_POWER_SAVE) {
            final boolean fixedPerformanceDisabled =
                    setPowerMode(POWER_MODE_FIXED_PERFORMANCE, false);
            if (!fixedPerformanceDisabled) {
                Log.w(TAG, "applyMode(power_save): disabling FIXED_PERFORMANCE returned false;"
                        + " continuing");
            }
            final boolean enabled = setPowerMode(POWER_MODE_LOW_POWER, true);
            Log.i(TAG, "applyMode(power_save): disable FIXED_PERFORMANCE="
                    + fixedPerformanceDisabled + ", enable LOW_POWER=" + enabled);
            return enabled;
        }
        // Balanced: disable both profiles. Disabling a mode that is not active may report
        // false, so always attempt both and consider the profile applied.
        final boolean fixedPerformanceDisabled =
                setPowerMode(POWER_MODE_FIXED_PERFORMANCE, false);
        final boolean lowPowerDisabled = setPowerMode(POWER_MODE_LOW_POWER, false);
        if (!fixedPerformanceDisabled || !lowPowerDisabled) {
            Log.w(TAG, "applyMode(balanced): disable FIXED_PERFORMANCE="
                    + fixedPerformanceDisabled + ", disable LOW_POWER=" + lowPowerDisabled);
        }
        Log.i(TAG, "applyMode(balanced): disable FIXED_PERFORMANCE="
                + fixedPerformanceDisabled + ", disable LOW_POWER=" + lowPowerDisabled);
        return true;
    }

    static void notifyTile(Context context) {
        try {
            TileService.requestListeningState(context,
                    new ComponentName(context, PerformanceTileService.class));
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to refresh performance tile", e);
        }
    }

    private static int readSecureMode(Context context) {
        try {
            return Settings.Secure.getInt(
                    context.getContentResolver(), SECURE_KEY, -1);
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to read " + SECURE_KEY + " from Settings.Secure", e);
            return -1;
        }
    }

    private static boolean setPowerMode(int mode, boolean enabled) {
        try {
            final IBinder binder = ServiceManager.getService(Context.POWER_SERVICE);
            if (binder == null) {
                Log.w(TAG, "Power service is unavailable");
                return false;
            }
            final IPowerManager powerManager = IPowerManager.Stub.asInterface(binder);
            if (powerManager == null) {
                Log.w(TAG, "IPowerManager is unavailable");
                return false;
            }
            final boolean result = powerManager.setPowerModeChecked(mode, enabled);
            if (!result) {
                Log.w(TAG, "setPowerModeChecked(" + mode + ", " + enabled + ") returned false");
            }
            return result;
        } catch (RemoteException | RuntimeException e) {
            Log.w(TAG, "setPowerModeChecked(" + mode + ", " + enabled + ") failed", e);
            return false;
        }
    }

    private static SharedPreferences getPrefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
