package org.p8.dolby;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.audiofx.AudioEffect;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.os.UserManager;
import android.service.quicksettings.TileService;
import android.util.Log;
import android.view.Display;
import android.view.Surface;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Process-wide Dolby DAP engine owner.
 *
 * <p>Owns the single global session-0 libswdap.so AudioEffect, keeps it alive
 * across audioserver restarts, synchronizes system media volume into
 * libswdap.so pregain (paramId 16, matching stock Android 6.0 EffectDapController),
 * and reports display rotation (0x0e000000) for stereo L/R channel swap.
 */
public final class DolbyEngine {
    private static final String TAG = "P8DolbyEngine";
    private static final String ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final String EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE";
    private static final int OPEN_RETRY_COUNT = 60;
    private static final long OPEN_RETRY_DELAY_MS = 500;
    private static final long HEALTH_CHECK_DEBOUNCE_MS = 5000;

    private static DolbyEngine sInstance;

    public interface StateListener {
        void onStateChanged(StateSnapshot snapshot);
    }

    public static final class StateSnapshot {
        public final DolbyState state;
        public final boolean engineOpen;
        public final String outputDeviceLabel;
        public final boolean isBuiltInSpeaker;

        public StateSnapshot(DolbyState state, boolean engineOpen,
                String outputDeviceLabel, boolean isBuiltInSpeaker) {
            this.state = state;
            this.engineOpen = engineOpen;
            this.outputDeviceLabel = outputDeviceLabel;
            this.isBuiltInSpeaker = isBuiltInSpeaker;
        }
    }

    private final Context mContext;
    private final Object mLock = new Object();
    private final DolbyController mController = new DolbyController();
    private final HandlerThread mWorkerThread;
    private final Handler mWorkerHandler;
    private final CopyOnWriteArrayList<StateListener> mListeners = new CopyOnWriteArrayList<>();

    private boolean mStarting;
    private boolean mCallbacksRegistered;
    private long mLastHealthCheckMs;
    private int mLastPregainQ24 = -1;
    private int mLastRotationDeg = -1;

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

    private final AudioDeviceCallback mAudioDeviceCallback = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
            onAudioRouteOrVolumeChanged();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
            onAudioRouteOrVolumeChanged();
        }
    };

    private final BroadcastReceiver mVolumeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !ACTION_VOLUME_CHANGED.equals(intent.getAction())) {
                return;
            }
            int stream = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1);
            if (stream == AudioManager.STREAM_MUSIC || stream == -1) {
                postTask(DolbyEngine.this::syncVolumePregainOnly);
            }
        }
    };

    private final DisplayManager.DisplayListener mDisplayListener =
            new DisplayManager.DisplayListener() {
                @Override
                public void onDisplayAdded(int displayId) {}

                @Override
                public void onDisplayRemoved(int displayId) {}

                @Override
                public void onDisplayChanged(int displayId) {
                    if (displayId == Display.DEFAULT_DISPLAY) {
                        syncRotationOnly();
                    }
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

    public void addStateListener(StateListener listener) {
        if (listener != null) {
            mListeners.addIfAbsent(listener);
        }
    }

    public void removeStateListener(StateListener listener) {
        if (listener != null) {
            mListeners.remove(listener);
        }
    }

    public void postTask(Runnable task) {
        mWorkerHandler.post(task);
    }

    public void start() {
        synchronized (mLock) {
            registerCallbacksLocked();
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
                StateSnapshot snap = null;
                synchronized (mLock) {
                    final DolbyState saved = DolbyState.load(mContext);
                    final boolean desiredEnable = !saved.initialized || saved.master;
                    if (ensureOpenLocked(desiredEnable)) {
                        done = applySavedStateLocked();
                        if (done) {
                            snap = buildSnapshot(DolbyState.load(mContext),
                                    mController.isOpen());
                        }
                    }
                }
                if (done) {
                    notifyTileChanged();
                    notifyListeners(snap);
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
        StateSnapshot snap = null;
        synchronized (mLock) {
            if (!mController.isAlive()) {
                Log.w(TAG, "DAP effect not alive on playback start; reopening and restoring");
                mController.close();
                mLastPregainQ24 = -1;
                mLastRotationDeg = -1;
                if (applySavedStateLocked()) {
                    notifyTile = true;
                    snap = buildSnapshot(DolbyState.load(mContext),
                            mController.isOpen());
                } else {
                    needStart = true;
                }
            } else {
                syncVolumePregainLocked(false);
                syncDisplayRotationLocked(false);
            }
        }
        if (notifyTile) {
            notifyTileChanged();
            notifyListeners(snap);
        }
        if (needStart) {
            start();
        }
    }

    private void onAudioRouteOrVolumeChanged() {
        StateSnapshot snap = null;
        synchronized (mLock) {
            if (mController.isOpen()) {
                final DolbyState saved = DolbyState.load(mContext);
                enforceSpeakerBassPolicyLocked(saved);
                syncVolumePregainLocked(true);
                snap = buildSnapshot(saved, true);
            }
        }
        if (snap != null) {
            notifyListeners(snap);
        }
    }

    private void syncVolumePregainOnly() {
        synchronized (mLock) {
            if (mController.isOpen()) {
                syncVolumePregainLocked(false);
            }
        }
    }

    private void syncRotationOnly() {
        synchronized (mLock) {
            if (mController.isOpen()) {
                syncDisplayRotationLocked(false);
            }
        }
    }

    private void registerCallbacksLocked() {
        if (mCallbacksRegistered) {
            return;
        }
        try {
            final AudioManager am = mContext.getSystemService(AudioManager.class);
            if (am != null) {
                am.registerAudioPlaybackCallback(mPlaybackCallback, mWorkerHandler);
                am.registerAudioDeviceCallback(mAudioDeviceCallback, mWorkerHandler);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Unable to register AudioManager callbacks", t);
        }
        try {
            final IntentFilter filter = new IntentFilter(ACTION_VOLUME_CHANGED);
            mContext.registerReceiver(mVolumeReceiver, filter, Context.RECEIVER_EXPORTED);
        } catch (Throwable t) {
            Log.w(TAG, "Unable to register volume receiver", t);
        }
        try {
            final DisplayManager dm = mContext.getSystemService(DisplayManager.class);
            if (dm != null) {
                dm.registerDisplayListener(mDisplayListener, mWorkerHandler);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Unable to register DisplayListener", t);
        }
        mCallbacksRegistered = true;
    }

    private void syncVolumePregainLocked(boolean force) {
        if (!mController.isOpen()) {
            return;
        }
        try {
            final AudioManager am = mContext.getSystemService(AudioManager.class);
            if (am == null) {
                return;
            }
            final int index = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            final int devType = resolveActiveOutputDeviceType(am);
            final float db = am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, index, devType);
            final int volQ24;
            if (Float.isNaN(db) || Float.isInfinite(db) || db <= -96f) {
                volQ24 = 0;
            } else if (db >= 0f) {
                volQ24 = 1 << 24;
            } else {
                double lin = Math.pow(10.0, db / 20.0);
                volQ24 = Math.max(0, Math.min(1 << 24, (int) Math.round(lin * (1 << 24))));
            }
            if (force || volQ24 != mLastPregainQ24) {
                mController.setPregain(volQ24);
                mLastPregainQ24 = volQ24;
            }
        } catch (Throwable t) {
            Log.w(TAG, "syncVolumePregainLocked failed", t);
        }
    }

    private void syncDisplayRotationLocked(boolean force) {
        if (!mController.isOpen()) {
            return;
        }
        try {
            final DisplayManager dm = mContext.getSystemService(DisplayManager.class);
            final Display display = dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
            if (display == null) {
                return;
            }
            final int deg;
            switch (display.getRotation()) {
                case Surface.ROTATION_90:
                    deg = 90;
                    break;
                case Surface.ROTATION_180:
                    deg = 180;
                    break;
                case Surface.ROTATION_270:
                    deg = 270;
                    break;
                default:
                    deg = 0;
                    break;
            }
            if (force || deg != mLastRotationDeg) {
                mController.setRotation(deg);
                mLastRotationDeg = deg;
            }
        } catch (Throwable t) {
            Log.w(TAG, "syncDisplayRotationLocked failed", t);
        }
    }

    private static boolean isBuiltInSpeakerType(int devType) {
        return devType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                || devType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE
                || devType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
    }

    private boolean isBuiltInSpeakerOutput() {
        final AudioManager am = mContext.getSystemService(AudioManager.class);
        if (am == null) {
            return true;
        }
        return isBuiltInSpeakerType(resolveActiveOutputDeviceType(am));
    }

    private void enforceSpeakerBassPolicyLocked(DolbyState state) {
        if (!mController.isOpen() || state == null) {
            return;
        }
        if (isBuiltInSpeakerOutput()) {
            /* Match stock P8 tuning: Bass Enhancer (beon + vbm=3) overdrives small speakers. */
            mController.setBassEnhancer(state.profile, false);
        } else if (state.customized && (state.customMask & DolbyState.MASK_BASS) != 0) {
            mController.setBassEnhancer(state.profile, state.bass);
        }
    }

    private StateSnapshot buildSnapshot(DolbyState state, boolean engineOpen) {
        final AudioManager am = mContext.getSystemService(AudioManager.class);
        final int devType = am != null
                ? resolveActiveOutputDeviceType(am)
                : AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
        return new StateSnapshot(state, engineOpen,
                outputDeviceLabelForType(devType), isBuiltInSpeakerType(devType));
    }

    private int resolveActiveOutputDeviceType(AudioManager am) {
        try {
            final AudioAttributes mediaAttrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build();
            final List<AudioDeviceAttributes> routed = am.getDevicesForAttributes(mediaAttrs);
            if (routed != null && !routed.isEmpty()) {
                return routed.get(0).getType();
            }
        } catch (Throwable ignored) {
        }
        try {
            AudioDeviceInfo[] outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo d : outputs) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES) {
                    return t;
                }
            }
            for (AudioDeviceInfo d : outputs) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                    return t;
                }
            }
            for (AudioDeviceInfo d : outputs) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_USB_HEADSET
                        || t == AudioDeviceInfo.TYPE_USB_DEVICE) {
                    return t;
                }
            }
        } catch (Throwable ignored) {
        }
        return AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
    }

    private static String outputDeviceLabelForType(int devType) {
        switch (devType) {
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                return "有线耳机";
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                return "蓝牙音频";
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_USB_DEVICE:
                return "USB 音频";
            default:
                return "双扬声器";
        }
    }

    public String resolveOutputDeviceLabel() {
        final AudioManager am = mContext.getSystemService(AudioManager.class);
        if (am == null) {
            return "双扬声器";
        }
        return outputDeviceLabelForType(resolveActiveOutputDeviceType(am));
    }

    private boolean isUserUnlocked() {
        try {
            final UserManager um = mContext.getSystemService(UserManager.class);
            return um == null || um.isUserUnlocked();
        } catch (Throwable t) {
            return true;
        }
    }

    private boolean ensureOpenLocked(boolean enableImmediately) {
        registerCallbacksLocked();
        if (mController.isOpen()) {
            return true;
        }
        boolean opened = mController.open(enableImmediately);
        if (opened) {
            Log.i(TAG, "Dolby DAP effect opened (enableImmediately=" + enableImmediately + ")");
            mLastPregainQ24 = -1;
            mLastRotationDeg = -1;
            syncVolumePregainLocked(true);
            syncDisplayRotationLocked(true);
        }
        return opened;
    }

    public boolean isOpen() {
        synchronized (mLock) {
            return mController.isOpen();
        }
    }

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
                snapshot = buildSnapshot(state, false);
            } else if (!state.initialized) {
                state.syncFromEngine(mController);
                state.master = true;
                state.initialized = true;
                state.customized = false;
                state.customMask = 0;
                enforceSpeakerBassPolicyLocked(state);
                mController.setMasterEnabled(true);
                syncVolumePregainLocked(true);
                syncDisplayRotationLocked(true);
                open = mController.isOpen();
                if (open) {
                    state.save(mContext);
                    notifyTile = true;
                } else {
                    needStart = true;
                }
                snapshot = buildSnapshot(state, open);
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
                    snapshot = buildSnapshot(restored, open);
                } else {
                    if (!state.customized) {
                        state.syncProfileParams(mController, state.profile);
                        open = mController.isOpen();
                    }
                    snapshot = buildSnapshot(state, open);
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

    public boolean setMasterOnly(boolean enabled) {
        boolean needStart = false;
        boolean notifyTile = false;
        boolean ok = false;
        StateSnapshot snap = null;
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
                    syncVolumePregainLocked(true);
                    notifyTile = (prevMaster != enabled);
                    snap = buildSnapshot(prev.copy(), true);
                } else {
                    needStart = true;
                }
            }
        }
        if (notifyTile) {
            notifyTileChanged();
        }
        if (snap != null) {
            notifyListeners(snap);
        }
        if (needStart) {
            start();
        }
        return ok;
    }

    public boolean applyState(DolbyState incoming) {
        if (incoming == null) {
            return false;
        }
        boolean needStart = false;
        boolean notifyTile = false;
        boolean ok = false;
        StateSnapshot snap = null;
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
                final boolean onSpeaker = isBuiltInSpeakerOutput();
                if (onSpeaker) {
                    target.bass = prev.bass;
                }
                DolbyState.applyDiff(prev, target, mController);
                enforceSpeakerBassPolicyLocked(target);
                if (!mController.isOpen()) {
                    if (ensureOpenLocked(incoming.master)) {
                        prev.applyConfigured(mController);
                        target = incoming.copy();
                        if (onSpeaker) {
                            target.bass = prev.bass;
                        }
                        DolbyState.applyDiff(prev, target, mController);
                        enforceSpeakerBassPolicyLocked(target);
                    }
                }
                ok = mController.isOpen();
                if (ok) {
                    target.save(mContext);
                    syncVolumePregainLocked(false);
                    notifyTile = (target.master != prev.master || target.profile != prev.profile);
                    snap = buildSnapshot(target.copy(), true);
                } else {
                    needStart = true;
                }
            }
        }
        if (notifyTile) {
            notifyTileChanged();
        }
        if (snap != null) {
            notifyListeners(snap);
        }
        if (needStart) {
            start();
        }
        return ok;
    }

    /**
     * Resets the active profile natively inside DMS (0x0c000000 DsManager::resetProfile),
     * restoring stock dax-default.xml per-endpoint separation without clobbering defaults.
     */
    public StateSnapshot resetCurrentProfile() {
        StateSnapshot snap;
        synchronized (mLock) {
            final DolbyState state = DolbyState.load(mContext);
            if (!ensureOpenLocked(state.master)) {
                return buildSnapshot(state, false);
            }
            mController.resetProfile(state.profile);
            if (mController.isOpen()) {
                state.syncProfileParams(mController, state.profile);
                state.customized = false;
                state.customMask = 0;
                state.initialized = true;
                enforceSpeakerBassPolicyLocked(state);
                state.save(mContext);
                syncVolumePregainLocked(true);
            }
            snap = buildSnapshot(state.copy(), mController.isOpen());
        }
        notifyTileChanged();
        notifyListeners(snap);
        return snap;
    }

    public void applySavedState() {
        boolean ok;
        StateSnapshot snap = null;
        synchronized (mLock) {
            ok = applySavedStateLocked();
            if (ok) {
                snap = buildSnapshot(DolbyState.load(mContext), mController.isOpen());
            }
        }
        if (ok) {
            notifyTileChanged();
            notifyListeners(snap);
        }
    }

    private boolean applySavedStateLocked() {
        final DolbyState state = DolbyState.load(mContext);
        if (!state.initialized) {
            if (!ensureOpenLocked(true)) {
                return false;
            }
            state.syncFromEngine(mController);
            state.master = true;
            state.initialized = true;
            state.customized = false;
            state.customMask = 0;
            enforceSpeakerBassPolicyLocked(state);
            mController.setMasterEnabled(true);
            syncVolumePregainLocked(true);
            syncDisplayRotationLocked(true);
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
        enforceSpeakerBassPolicyLocked(state);
        syncVolumePregainLocked(true);
        syncDisplayRotationLocked(true);
        return mController.isOpen();
    }

    private void notifyListeners(StateSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        for (StateListener listener : mListeners) {
            try {
                listener.onStateChanged(snapshot);
            } catch (Throwable t) {
                Log.w(TAG, "StateListener failed", t);
            }
        }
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
