package org.p8.location.network;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.location.provider.LocationProviderBase;
import android.location.provider.ProviderProperties;
import android.location.provider.ProviderRequest;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

final class P8NetworkLocationProvider extends LocationProviderBase {
    private static final String TAG = "P8NetworkLocation";
    private static final long MIN_INTERVAL_MS = 15_000L;
    private static final long RETRY_BACKOFF_MS = 15_000L;
    private static final long MAX_RETRY_BACKOFF_MS = 300_000L;
    private static final long MAX_SCAN_AGE_MS = 120_000L;
    private static final long MAX_FALLBACK_SCAN_AGE_MS = 10L * 60L * 1000L;
    private static final long SCAN_TRIGGER_COOLDOWN_MS = 120_000L;

    private static final ProviderProperties PROPERTIES = new ProviderProperties.Builder()
            .setHasNetworkRequirement(true)
            .setHasSatelliteRequirement(false)
            .setHasCellRequirement(false)
            .setHasMonetaryCost(false)
            .setPowerUsage(ProviderProperties.POWER_USAGE_LOW)
            .setAccuracy(ProviderProperties.ACCURACY_COARSE)
            .build();

    private final Context mContext;
    private final AppleWlocClient mClient = new AppleWlocClient();
    private final ScheduledExecutorService mExecutor =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "P8NetworkLocationWorker");
                t.setDaemon(true);
                return t;
            });

    private final Object mLock = new Object();
    @Nullable private ScheduledFuture<?> mScheduledTask;
    @Nullable private ScheduledFuture<?> mRetryTask;
    @Nullable private ConnectivityManager.NetworkCallback mNetworkCallback;
    @Nullable private volatile Location mLastLocation;
    private volatile long mLastScanTriggerElapsedMs;
    private volatile long mFixCount;
    private volatile String mLastSource = "none";
    private volatile boolean mActive;
    private int mConsecutiveFailures;

    P8NetworkLocationProvider(@NonNull Context context) {
        super(context, TAG, PROPERTIES);
        mContext = context.getApplicationContext();
    }

    private void registerNetworkCallback() {
        if (mNetworkCallback != null) {
            return;
        }
        ConnectivityManager cm = mContext.getSystemService(ConnectivityManager.class);
        if (cm == null) {
            return;
        }
        ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                if (mActive && mLastLocation == null) {
                    Log.d(TAG, "Network available while awaiting initial fix; retrying");
                    scheduleImmediateRetry(1000L);
                }
            }
        };
        try {
            cm.registerDefaultNetworkCallback(cb);
            mNetworkCallback = cb;
        } catch (Throwable t) {
            Log.w(TAG, "registerDefaultNetworkCallback failed: " + t.getMessage());
        }
    }

    private void unregisterNetworkCallback() {
        ConnectivityManager cm = mContext.getSystemService(ConnectivityManager.class);
        ConnectivityManager.NetworkCallback cb = mNetworkCallback;
        if (cm != null && cb != null) {
            try {
                cm.unregisterNetworkCallback(cb);
            } catch (Throwable ignored) {
            }
            mNetworkCallback = null;
        }
    }

    private void scheduleImmediateRetry(long delayMs) {
        synchronized (mLock) {
            if (!mActive) {
                return;
            }
            if (mRetryTask != null) {
                mRetryTask.cancel(false);
            }
            mRetryTask = mExecutor.schedule(
                    this::performLocationFix, delayMs, TimeUnit.MILLISECONDS);
        }
    }

    @Override
    public void onSetRequest(@NonNull ProviderRequest request) {
        synchronized (mLock) {
            if (mScheduledTask != null) {
                mScheduledTask.cancel(false);
                mScheduledTask = null;
            }
            if (mRetryTask != null) {
                mRetryTask.cancel(false);
                mRetryTask = null;
            }
            if (!request.isActive()) {
                mActive = false;
                mConsecutiveFailures = 0;
                unregisterNetworkCallback();
                Log.d(TAG, "Provider request deactivated");
                return;
            }
            mActive = true;
            mConsecutiveFailures = 0;
            registerNetworkCallback();
            long intervalMs = Math.max(MIN_INTERVAL_MS, request.getIntervalMillis());
            Log.d(TAG, "Provider request active, interval=" + intervalMs + "ms");
            mScheduledTask = mExecutor.scheduleWithFixedDelay(
                    this::performLocationFix, 0L, intervalMs, TimeUnit.MILLISECONDS);
        }
    }

    @Override
    public void onFlush(@NonNull OnFlushCompleteCallback callback) {
        mExecutor.execute(() -> {
            try {
                Location last = mLastLocation;
                if (last != null) {
                    reportLocation(new Location(last));
                }
            } finally {
                callback.onFlushComplete();
            }
        });
    }

    @Override
    public void onSendExtraCommand(@NonNull String command, @Nullable Bundle extras) {
        // No custom commands needed.
    }

    void shutdown() {
        synchronized (mLock) {
            unregisterNetworkCallback();
            mActive = false;
            if (mScheduledTask != null) {
                mScheduledTask.cancel(true);
                mScheduledTask = null;
            }
            if (mRetryTask != null) {
                mRetryTask.cancel(true);
                mRetryTask = null;
            }
        }
        mExecutor.shutdownNow();
    }

    void dump(PrintWriter pw) {
        pw.println("P8NetworkLocationProvider:");
        pw.println("  active=" + mActive + " fixCount=" + mFixCount + " lastSource=" + mLastSource);
        Location last = mLastLocation;
        if (last != null) {
            pw.println("  lastFix: acc=" + last.getAccuracy() + "m ageMs="
                    + ((SystemClock.elapsedRealtimeNanos() - last.getElapsedRealtimeNanos())
                    / 1_000_000L));
        }
    }

    private void performLocationFix() {
        if (!mActive) {
            return;
        }
        try {
            List<AppleWlocClient.ObservedAp> aps = collectWifiAps();
            AppleWlocClient.FixResult result = mClient.locate(aps);
            if (result == null) {
                Log.w(TAG, "No location fix available (observedAps=" + aps.size() + ")");
                if (mLastLocation == null) {
                    long delayMs;
                    synchronized (mLock) {
                        int shift = Math.min(mConsecutiveFailures, 5);
                        mConsecutiveFailures++;
                        delayMs = Math.min(RETRY_BACKOFF_MS << shift, MAX_RETRY_BACKOFF_MS);
                    }
                    scheduleImmediateRetry(delayMs);
                }
                return;
            }
            synchronized (mLock) {
                mConsecutiveFailures = 0;
            }

            Location loc = new Location(LocationManager.NETWORK_PROVIDER);
            loc.setLatitude(result.latitude);
            loc.setLongitude(result.longitude);
            loc.setAccuracy(result.accuracyMeters);
            loc.setTime(System.currentTimeMillis());
            loc.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());

            mLastLocation = loc;
            mLastSource = result.source;
            mFixCount++;
            reportLocation(loc);
            Log.d(TAG, "Reported network fix via " + result.source
                    + " acc=" + result.accuracyMeters + "m");
        } catch (Throwable t) {
            Log.e(TAG, "Error during network location fix", t);
        }
    }

    @SuppressWarnings("deprecation")
    private List<AppleWlocClient.ObservedAp> collectWifiAps() {
        List<AppleWlocClient.ObservedAp> aps = new ArrayList<>();
        WifiManager wifi = mContext.getSystemService(WifiManager.class);
        if (wifi == null) {
            return aps;
        }

        try {
            WifiInfo info = wifi.getConnectionInfo();
            if (info != null && info.getBSSID() != null) {
                int rssi = info.getRssi();
                if (rssi < -100 || rssi > 0) {
                    rssi = -55;
                }
                aps.add(new AppleWlocClient.ObservedAp(info.getBSSID(), rssi));
            }
        } catch (SecurityException e) {
            Log.w(TAG, "getConnectionInfo denied: " + e.getMessage());
        }

        try {
            List<ScanResult> scanResults = wifi.getScanResults();
            long nowElapsedUs = SystemClock.elapsedRealtimeNanos() / 1000L;
            boolean hasFreshScan = false;
            if (scanResults != null) {
                for (ScanResult sr : scanResults) {
                    if (sr == null || sr.BSSID == null) {
                        continue;
                    }
                    long ageMs = (nowElapsedUs - sr.timestamp) / 1000L;
                    if (ageMs >= 0 && ageMs <= MAX_SCAN_AGE_MS) {
                        hasFreshScan = true;
                        aps.add(new AppleWlocClient.ObservedAp(sr.BSSID, sr.level));
                    } else if (ageMs >= 0 && ageMs <= MAX_FALLBACK_SCAN_AGE_MS && aps.size() < 16) {
                        // Keep recent historical APs as fallback, but bound staleness to 10 minutes.
                        aps.add(new AppleWlocClient.ObservedAp(sr.BSSID, sr.level));
                    }
                }
            }
            if (!hasFreshScan && wifi.isWifiEnabled()) {
                long nowElapsedMs = SystemClock.elapsedRealtime();
                if (nowElapsedMs - mLastScanTriggerElapsedMs >= SCAN_TRIGGER_COOLDOWN_MS) {
                    mLastScanTriggerElapsedMs = nowElapsedMs;
                    wifi.startScan();
                }
            }
        } catch (SecurityException e) {
            Log.w(TAG, "getScanResults denied: " + e.getMessage());
        }
        return aps;
    }
}
