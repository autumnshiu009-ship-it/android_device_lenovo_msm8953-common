package org.p8.dolby;

import android.content.Context;
import android.util.Log;

/**
 * Process-wide DAP engine owner.
 *
 * <p>The Dolby DAP AudioEffect lives on audio session 0 and only affects playback while the
 * effect instance exists.  The old implementation opened it in the settings activity and
 * released it in onStop(), so Dolby processing disappeared as soon as the UI was closed.
 *
 * <p>P8Dolby is a privileged, persistent system app.  This singleton opens the effect once on
 * process start and keeps it alive for the lifetime of the process.  The boot receiver and the
 * settings UI share the same instance.
 */
public final class DolbyEngine {
    private static final String TAG = "P8DolbyEngine";
    private static final int OPEN_RETRY_COUNT = 60;
    private static final long OPEN_RETRY_DELAY_MS = 500;

    private static DolbyEngine sInstance;

    private final Context mContext;
    private final DolbyController mController = new DolbyController();

    private boolean mStarting;

    private DolbyEngine(Context context) {
        mContext = context.getApplicationContext();
    }

    public static synchronized DolbyEngine get(Context context) {
        if (sInstance == null) {
            sInstance = new DolbyEngine(context);
        }
        return sInstance;
    }

    /** Starts the one-shot background opener.  Safe to call from Application, receiver or UI. */
    public void start() {
        synchronized (this) {
            if (mStarting || mController.isOpen()) {
                return;
            }
            mStarting = true;
        }
        Thread thread = new Thread(this::openLoop, "p8dolby-engine");
        thread.setDaemon(true);
        thread.start();
    }

    private void openLoop() {
        try {
            for (int attempt = 0; attempt < OPEN_RETRY_COUNT; attempt++) {
                if (ensureOpen()) {
                    applySavedState();
                    return;
                }
                try {
                    Thread.sleep(OPEN_RETRY_DELAY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            Log.w(TAG, "DAP effect did not become available after "
                    + OPEN_RETRY_COUNT + " attempts");
        } finally {
            synchronized (this) {
                mStarting = false;
            }
        }
    }

    public synchronized boolean ensureOpen() {
        if (mController.isOpen()) {
            return true;
        }
        boolean opened = mController.open();
        if (opened) {
            Log.i(TAG, "Dolby DAP effect opened");
        }
        return opened;
    }

    public synchronized boolean isOpen() {
        return mController.isOpen();
    }

    public DolbyController controller() {
        return mController;
    }

    /** Applies a state snapshot if the engine is open; otherwise schedules opening. */
    public boolean apply(DolbyState state) {
        if (!ensureOpen()) {
            start();
            return false;
        }
        state.apply(mController);
        if (!mController.isOpen()) {
            // AudioEffect died (e.g. audioserver restart); retry reopen once immediately.
            if (ensureOpen()) {
                state.apply(mController);
                return mController.isOpen();
            }
            start();
            return false;
        }
        return true;
    }

    /** Restores the persisted user configuration, or creates defaults on first boot. */
    public void applySavedState() {
        DolbyState state = DolbyState.load(mContext);
        if (!state.initialized) {
            state.initialized = true;
            state.save(mContext);
        }
        apply(state);
    }
}
