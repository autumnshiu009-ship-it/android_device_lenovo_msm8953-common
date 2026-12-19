package org.p8.dolby;

import android.content.ComponentName;
import android.content.Context;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.audiofx.AudioEffect;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.os.UserManager;
import android.service.quicksettings.TileService;
import android.util.Log;

import java.util.List;

/**
 * Process-wide DAP engine owner.
 *
 * <p>The Dolby DAP AudioEffect lives on audio session 0 and only affects playback while the
 * effect instance exists.  P8Dolby is a privileged, persistent system app.  This singleton opens
 * the effect once on process start, keeps it alive for the lifetime of the process, recovers
 * proactively when playback starts after an audioserver restart, and shares state between the
 * boot receiver, Quick Settings tile, and embedded Settings UI.
 */
public final class DolbyEngine {
    private static final String TAG = "P8DolbyEngine";
    private static final int OPEN_RETRY_COUNT = 60;
    private static final long OPEN_RETRY_DELAY_MS = 500;
    private static final long HEALTH_CHECK_DEBOUNCE_MS = 5000;

    private static DolbyEngine sInstance;

    public static final class StateSnapshot {
        public final DolbyState state;
        public final boolean engineOpen;

        public StateSnapshot(DolbyState state, boolean engineOpen) {
            this.state = state;
            this.engineOpen = engineOpen;
        }
    }

    private final Context mContext;
    private final Object mLock = new Object();
    private final DolbyController mController = new DolbyController();
    private final HandlerThread mWorkerThread;
    private final Handler mWorkerHandler;

    private boolean mStarting;
    private boolean mPlaybackCallbackRegistered;
    private long mLastHealthCheckMs;

    private final AudioManager.AudioPlaybackCallback mPlaybackCallback =
            new AudioManager.AudioPlaybackCallback() {
                @Override
                public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                    if (configs == null || configs.isEmpty()) {
                        return;
                    }
                    final long now = SystemClock.elapsedRealtime();
                    synchronized (mLock) {
                        if (mLastHealthCheckMs != 0
                                && now - mLastHealthCheckMs < HEALTH_CHECK_DEBOUNCE_MS) {
                            return;
                        }
                        mLastHealthCheckMs = now;
                    }
                    if (!isUserUnlocked()) {
                        return;
                    }
                    checkHealthAndRecover();
                }
            };

    private DolbyEngine(Context context) {
        mContext = context.getApplicationContext();
        mWorkerThread = new HandlerThread("p8dolby-worker");
        mWorkerThread.start();
        mWorkerHandler = new Handler(mWorkerThread.getLooper());
        mController.setControlStatusListener((AudioEffect effect, boolean controlGranted) -> {
            if (!controlGranted) {
                Log.w(TAG, "Lost control of Dolby DAP AudioEffect");
            }
        });
    }

    public static synchronized DolbyEngine get(Context context) {
        if (sInstance == null) {
            sInstance = new DolbyEngine(context);
        }
        return sInstance;
    }

    /** Posts work onto the shared background worker thread (no extra threads per component). */
    public void postTask(Runnable task) {
        mWorkerHandler.post(task);
    }

    /** Starts the one-shot background opener. Safe to call from Application, receiver or UI. */
    public void start() {
        synchronized (mLock) {
            registerPlaybackCallbackLocked();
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
                boolean done = false;
                synchronized (mLock) {
                    final DolbyState saved = DolbyState.load(mContext);
                    final boolean desiredEnable = !saved.initialized || saved.master;
                    if (ensureOpenLocked(desiredEnable)) {
                        done = applySavedStateLocked();
                    }
                }
                if (done) {
                    notifyTileChanged();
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
            synchronized (mLock) {
                mStarting = false;
            }
        }
    }

    private void checkHealthAndRecover() {
        boolean needStart = false;
        boolean notifyTile = false;
        synchronized (mLock) {
            if (!mController.isAlive()) {
                Log.w(TAG, "DAP effect not alive on playback start; reopening and restoring");
                mController.close();
                if (applySavedStateLocked()) {
                    notifyTile = true;
                } else {
                    needStart = true;
                }
            }
        }
        if (notifyTile) {
            notifyTileChanged();
        }
        if (needStart) {
            start();
        }
    }

    private void registerPlaybackCallbackLocked() {
        if (mPlaybackCallbackRegistered) {
            return;
        }
        try {
            final AudioManager am = mContext.getSystemService(AudioManager.class);
            if (am != null) {
                am.registerAudioPlaybackCallback(mPlaybackCallback, mWorkerHandler);
                mPlaybackCallbackRegistered = true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "Unable to register AudioPlaybackCallback", t);
        }
    }

    private boolean isUserUnlocked() {
        try {
            final UserManager um = mContext.getSystemService(UserManager.class);
            return um == null || um.isUserUnlocked();
        } catch (Throwable t) {
            return true;
        }
    }

    public boolean ensureOpen() {
        synchronized (mLock) {
            final DolbyState saved = DolbyState.load(mContext);
            return ensureOpenLocked(!saved.initialized || saved.master);
        }
    }

    private boolean ensureOpenLocked(boolean enableImmediately) {
        registerPlaybackCallbackLocked();
        if (mController.isOpen()) {
            return true;
        }
        boolean opened = mController.open(enableImmediately);
        if (opened) {
            Log.i(TAG, "Dolby DAP effect opened (enableImmediately=" + enableImmediately + ")");
        }
        return opened;
    }

    public boolean isOpen() {
        synchronized (mLock) {
            return mController.isOpen();
        }
    }

    public DolbyController controller() {
        return mController;
    }

    /** Reads the current state without re-pushing unchanged writes into DMS. */
    public StateSnapshot getStateSnapshot() {
        boolean needStart = false;
        boolean notifyTile = false;
        StateSnapshot snapshot;
        synchronized (mLock) {
            final DolbyState state = DolbyState.load(mContext);
            final boolean desiredEnable = !state.initialized || state.master;
            boolean open = ensureOpenLocked(desiredEnable);
            if (!open) {
                needStart = true;
                snapshot = new StateSnapshot(state, false);
            } else if (!state.initialized) {
                // First boot: preserve stock dax-default.xml tuning.
                state.syncFromEngine(mController);
                state.master = true;
                state.initialized = true;
                state.customized = false;
                state.customMask = 0;
                mController.setMasterEnabled(true);
                open = mController.isOpen();
                if (open) {
                    state.save(mContext);
                    notifyTile = true;
                } else {
                    needStart = true;
                }
                snapshot = new StateSnapshot(state, open);
            } else {
                if (!mController.isAlive()) {
                    Log.w(TAG, "DAP effect dead during getState; reopening and restoring");
                    mController.close();
                    open = applySavedStateLocked();
                    if (!open) {
                        needStart = true;
                    } else {
                        notifyTile = true;
                    }
                    final DolbyState restored = DolbyState.load(mContext);
                    if (open && !restored.customized) {
                        restored.syncProfileParams(mController, restored.profile);
                        open = mController.isOpen();
                    }
                    snapshot = new StateSnapshot(restored, open);
                } else {
                    if (!state.customized) {
                        state.syncProfileParams(mController, state.profile);
                        open = mController.isOpen();
                    }
                    snapshot = new StateSnapshot(state, open);
                }
            }
        }
        if (notifyTile) {
            notifyTileChanged();
        }
        if (needStart) {
            start();
        }
        return snapshot;
    }

    /** Toggles only the master DAP enable switch (1 IPC call) and persists on success. */
    public boolean setMasterOnly(boolean enabled) {
        boolean needStart = false;
        boolean notifyTile = false;
        boolean ok = false;
        synchronized (mLock) {
            final DolbyState prev = DolbyState.load(mContext);
            final boolean prevMaster = prev.master;
            if (!ensureOpenLocked(enabled)) {
                needStart = true;
            } else {
                if (!prev.initialized) {
                    prev.syncFromEngine(mController);
                    prev.initialized = true;
                    prev.customized = false;
                    prev.customMask = 0;
                }
                mController.setMasterEnabled(enabled);
                if (!mController.isOpen()) {
                    if (ensureOpenLocked(enabled)) {
                        prev.master = enabled;
                        prev.applyConfigured(mController);
                    }
                }
                ok = mController.isOpen();
                if (ok) {
                    prev.master = enabled;
                    prev.save(mContext);
                    notifyTile = (prevMaster != enabled);
                } else {
                    needStart = true;
                }
            }
        }
        if (notifyTile) {
            notifyTileChanged();
        }
        if (needStart) {
            start();
        }
        return ok;
    }

    /** Applies a state snapshot via diff-apply and persists only on success. */
    public boolean applyState(DolbyState incoming) {
        if (incoming == null) {
            return false;
        }
        boolean needStart = false;
        boolean notifyTile = false;
        boolean ok = false;
        synchronized (mLock) {
            if (!ensureOpenLocked(incoming.master)) {
                needStart = true;
            } else {
                final DolbyState prev = DolbyState.load(mContext);
                if (!prev.initialized) {
                    prev.syncFromEngine(mController);
                    prev.initialized = true;
                    prev.customized = false;
                    prev.customMask = 0;
                }
                DolbyState target = incoming.copy();
                DolbyState.applyDiff(prev, target, mController);
                if (!mController.isOpen()) {
                    // AudioEffect died (e.g. audioserver restart); retry reopen once immediately.
                    if (ensureOpenLocked(incoming.master)) {
                        prev.applyConfigured(mController);
                        target = incoming.copy();
                        DolbyState.applyDiff(prev, target, mController);
                    }
                }
                ok = mController.isOpen();
                if (ok) {
                    target.save(mContext);
                    notifyTile = (target.master != prev.master || target.profile != prev.profile);
                } else {
                    needStart = true;
                }
            }
        }
        if (notifyTile) {
            notifyTileChanged();
        }
        if (needStart) {
            start();
        }
        return ok;
    }

    /** Backward-compatible entry point delegating to {@link #applyState(DolbyState)}. */
    public boolean apply(DolbyState state) {
        return applyState(state);
    }

    /** Restores the persisted user configuration, or captures stock defaults on first boot. */
    public void applySavedState() {
        boolean ok;
        synchronized (mLock) {
            ok = applySavedStateLocked();
        }
        if (ok) {
            notifyTileChanged();
        }
    }

    private boolean applySavedStateLocked() {
        final DolbyState state = DolbyState.load(mContext);
        if (!state.initialized) {
            if (!ensureOpenLocked(true)) {
                return false;
            }
            // Read current stock Lenovo P8 tuning from DMS before writing anything else.
            state.syncFromEngine(mController);
            state.master = true;
            state.initialized = true;
            state.customized = false;
            state.customMask = 0;
            mController.setMasterEnabled(true);
            if (!mController.isOpen()) {
                return false;
            }
            state.save(mContext);
            return true;
        }
        if (!ensureOpenLocked(state.master)) {
            return false;
        }
        state.applyConfigured(mController);
        return mController.isOpen();
    }

    public void notifyTileChanged() {
        try {
            TileService.requestListeningState(mContext,
                    new ComponentName(mContext, DolbyTileService.class));
        } catch (Throwable t) {
            Log.w(TAG, "requestListeningState failed", t);
        }
    }
}
