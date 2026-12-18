package org.p8.dolby;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

/**
 * Exported binding service used by the embedded Settings UI.
 *
 * <p>The persistent {@link DolbyEngine} owns the DAP AudioEffect; this service only exposes
 * snapshots of the persisted {@link DolbyState} and applies new snapshots to the shared engine
 * so Settings never opens a second AudioEffect instance.
 */
public class DolbyControlService extends Service {
    public static final String ACTION_CONTROL = "org.p8.dolby.action.CONTROL";

    public static final String KEY_ENGINE_OPEN = "engine_open";
    public static final String KEY_INITIALIZED = "initialized";
    public static final String KEY_MASTER = "master";
    public static final String KEY_PROFILE = "profile";
    public static final String KEY_DIALOG = "dialog";
    public static final String KEY_DIALOG_AMOUNT = "dialog_amount";
    public static final String KEY_BASS = "bass";
    public static final String KEY_SURROUND = "surround";
    public static final String KEY_LEVELER = "leveler";
    public static final String KEY_GEQ = "geq";
    public static final String KEY_GEQ_PRESET = "geq_preset";
    public static final String KEY_GEQ_BANDS = "geq_bands";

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

    private synchronized Bundle getStateLocked() {
        final DolbyEngine engine = DolbyEngine.get(this);
        boolean open = engine.ensureOpen();
        if (!open) {
            engine.start();
        }
        final DolbyState state = DolbyState.load(this);
        if (open) {
            if (!state.initialized) {
                syncFromEngine(state, engine.controller());
                state.save(this);
            }
            state.apply(engine.controller());
            open = engine.isOpen();
        }
        return stateToBundle(state, open);
    }

    private synchronized boolean applyStateLocked(Bundle bundle) {
        final DolbyState state = bundleToState(bundle);
        state.initialized = true;
        state.save(this);
        return DolbyEngine.get(this).apply(state);
    }

    private synchronized boolean isEngineOpenLocked() {
        return DolbyEngine.get(this).isOpen();
    }

    private static void syncFromEngine(DolbyState state, DolbyController controller) {
        final int profile = controller.getProfile();
        if (profile >= 0 && profile < DolbyState.PROFILE_COUNT) {
            state.profile = profile;
        }
        state.master = controller.getMasterEnabled();
        state.dialog = controller.getDialogEnhancerEnabled(state.profile);
        state.dialogAmount = clamp(controller.getDialogEnhancerAmount(state.profile), 0, 16);
        state.bass = controller.getBassEnhancer(state.profile);
        state.surround = controller.getSurroundVirtualizer(state.profile);
        state.leveler = controller.getVolumeLeveler(state.profile);
        state.geq = controller.getGraphicEqEnabled(state.profile);
        final int[] bands = controller.getGraphicEqBands(state.profile);
        if (bands != null && bands.length == DolbyState.BAND_COUNT) {
            System.arraycopy(bands, 0, state.geqBands, 0, DolbyState.BAND_COUNT);
        }
        state.initialized = true;
    }

    private static Bundle stateToBundle(DolbyState state, boolean engineOpen) {
        final Bundle b = new Bundle();
        b.putBoolean(KEY_ENGINE_OPEN, engineOpen);
        b.putBoolean(KEY_INITIALIZED, state.initialized);
        b.putBoolean(KEY_MASTER, state.master);
        b.putInt(KEY_PROFILE, state.profile);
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
