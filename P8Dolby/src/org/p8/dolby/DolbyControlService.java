package org.p8.dolby;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

/**
 * Exported binding service for backward compatibility with Settings / external callers.
 */
public class DolbyControlService extends Service {
    public static final String ACTION_CONTROL = "org.p8.dolby.action.CONTROL";

    public static final String KEY_ENGINE_OPEN = "engine_open";
    public static final String KEY_INITIALIZED = "initialized";
    public static final String KEY_MASTER = "master";
    public static final String KEY_PROFILE = "profile";
    public static final String KEY_IEQ_PRESET = "ieq_preset";
    public static final String KEY_DIALOG = "dialog";
    public static final String KEY_DIALOG_AMOUNT = "dialog_amount";
    public static final String KEY_BASS = "bass";
    public static final String KEY_SURROUND = "surround";
    public static final String KEY_LEVELER = "leveler";
    public static final String KEY_GEQ = "geq";
    public static final String KEY_GEQ_PRESET = "geq_preset";
    public static final String KEY_GEQ_BANDS = "geq_bands";
    public static final String KEY_RESET_PROFILE = "reset_profile";

    private final IDolbyControl.Stub mBinder = new IDolbyControl.Stub() {
        @Override
        public Bundle getState() {
            return getStateLocked();
        }

        @Override
        public boolean applyState(Bundle state) {
            return applyStateLocked(state);
        }

        @Override
        public boolean isEngineOpen() {
            return isEngineOpenLocked();
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return mBinder;
    }

    private Bundle getStateLocked() {
        final DolbyEngine.StateSnapshot snapshot = DolbyEngine.get(this).getStateSnapshot();
        return stateToBundle(snapshot.state, snapshot.engineOpen);
    }

    private boolean applyStateLocked(Bundle bundle) {
        if (bundle != null && bundle.getBoolean(KEY_RESET_PROFILE, false)) {
            return DolbyEngine.get(this).resetCurrentProfile().engineOpen;
        }
        final DolbyState state = bundleToState(bundle);
        state.initialized = true;
        return DolbyEngine.get(this).applyState(state);
    }

    private boolean isEngineOpenLocked() {
        return DolbyEngine.get(this).isOpen();
    }

    private static Bundle stateToBundle(DolbyState state, boolean engineOpen) {
        final Bundle b = new Bundle();
        b.putBoolean(KEY_ENGINE_OPEN, engineOpen);
        b.putBoolean(KEY_INITIALIZED, state.initialized);
        b.putBoolean(KEY_MASTER, state.master);
        b.putInt(KEY_PROFILE, state.profile);
        b.putInt(KEY_IEQ_PRESET, state.ieqPreset);
        b.putBoolean(KEY_DIALOG, state.dialog);
        b.putInt(KEY_DIALOG_AMOUNT, state.dialogAmount);
        b.putBoolean(KEY_BASS, state.bass);
        b.putBoolean(KEY_SURROUND, state.surround);
        b.putBoolean(KEY_LEVELER, state.leveler);
        b.putBoolean(KEY_GEQ, state.geq);
        b.putInt(KEY_GEQ_PRESET, state.geqPreset);
        b.putIntArray(KEY_GEQ_BANDS, state.geqBands.clone());
        return b;
    }

    private static DolbyState bundleToState(Bundle bundle) {
        final DolbyState state = new DolbyState();
        if (bundle == null) {
            return state;
        }
        state.master = bundle.getBoolean(KEY_MASTER, state.master);
        state.profile = clamp(bundle.getInt(KEY_PROFILE, state.profile),
                0, DolbyState.PROFILE_COUNT - 1);
        state.ieqPreset = clamp(bundle.getInt(KEY_IEQ_PRESET, state.ieqPreset),
                0, DolbyState.IEQ_PRESET_NAMES.length - 1);
        state.dialog = bundle.getBoolean(KEY_DIALOG, state.dialog);
        state.dialogAmount = clamp(bundle.getInt(KEY_DIALOG_AMOUNT, state.dialogAmount), 0, 16);
        state.bass = bundle.getBoolean(KEY_BASS, state.bass);
        state.surround = bundle.getBoolean(KEY_SURROUND, state.surround);
        state.leveler = bundle.getBoolean(KEY_LEVELER, state.leveler);
        state.geq = bundle.getBoolean(KEY_GEQ, state.geq);
        state.initialized = bundle.getBoolean(KEY_INITIALIZED, true);
        state.geqPreset = clamp(bundle.getInt(KEY_GEQ_PRESET, state.geqPreset),
                0, DolbyState.GEQ_PRESET_NAMES.length - 1);
        final int[] preset = DolbyState.presetBands(state.geqPreset);
        System.arraycopy(preset, 0, state.geqBands, 0, DolbyState.BAND_COUNT);
        final int[] bands = bundle.getIntArray(KEY_GEQ_BANDS);
        if (bands != null && bands.length == DolbyState.BAND_COUNT) {
            for (int i = 0; i < DolbyState.BAND_COUNT; i++) {
                state.geqBands[i] = clamp(bands[i], -480, 480);
            }
        }
        return state;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
