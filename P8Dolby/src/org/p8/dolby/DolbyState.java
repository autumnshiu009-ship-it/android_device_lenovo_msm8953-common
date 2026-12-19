package org.p8.dolby;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Arrays;

/**
 * Persisted UI/engine state.  The DAP engine itself also caches parameters in
 * /data/vendor/media/dax_sqlite3.db through the dms service, but keeping our
 * own copy lets the boot receiver restore the exact user configuration in a
 * few milliseconds without touching the tuning XML.
 */
public final class DolbyState {
    public static final int PROFILE_COUNT = 5;
    public static final int BAND_COUNT = 20;

    public static final int MASK_DIALOG = 1 << 0;
    public static final int MASK_BASS = 1 << 1;
    public static final int MASK_SURROUND = 1 << 2;
    public static final int MASK_LEVELER = 1 << 3;
    public static final int MASK_GEQ = 1 << 4;
    public static final int MASK_GEQ_BANDS = 1 << 5;

    /** Centre frequencies used by the DAX3 graphic equalizer / audio optimizer. */
    public static final int[] BAND_FREQS = {
            47, 141, 234, 328, 469, 656, 844, 1031, 1313, 1688,
            2250, 3000, 3750, 4688, 5813, 7125, 9000, 11250, 13875, 19688
    };

    /** Order matches the profile ids in dax-default.xml: 3=Custom, 4=Game. */
    public static final String[] PROFILE_NAMES = {
            "动态", "电影", "音乐", "自定义", "游戏"
    };

    /* GEQ presets, values in 1/16 dB (same unit as dax-default.xml). */
    public static final String[] GEQ_PRESET_NAMES = {
            "平直", "低音增强", "人声", "摇滚", "自定义"
    };

    private static final int[][] GEQ_PRESETS = {
            {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
            {96, 96, 80, 64, 32, 16, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
            {-32, -16, 0, 0, 0, 0, 32, 32, 32, 32, 48, 48, 32, 16, 0, 0, 0, 0, 0, 0},
            {80, 64, 48, 32, 0, 0, 0, 0, -16, -16, 0, 16, 32, 48, 48, 32, 32, 16, 0, 0},
            {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}
    };

    private static final String PREFS = "p8_dolby";
    private static final String K_INIT = "initialized";
    private static final String K_CUSTOMIZED = "customized";
    private static final String K_CUSTOM_MASK = "custom_mask";
    private static final String K_MASTER = "master";
    private static final String K_PROFILE = "profile";
    private static final String K_DIALOG = "dialog";
    private static final String K_DIALOG_AMOUNT = "dialog_amount";
    private static final String K_BASS = "bass";
    private static final String K_SURROUND = "surround";
    private static final String K_LEVELER = "leveler";
    private static final String K_GEQ = "geq";
    private static final String K_GEQ_PRESET = "geq_preset";
    private static final String K_GEQ_BAND = "geq_band_";

    public boolean initialized;
    public boolean customized;
    public int customMask;
    public boolean master = true;
    public int profile = 0;
    public boolean dialog;
    public int dialogAmount = 7;
    public boolean bass;
    public boolean surround;
    public boolean leveler;
    public boolean geq;
    public int geqPreset;
    public final int[] geqBands = new int[BAND_COUNT];

    public DolbyState copy() {
        DolbyState c = new DolbyState();
        c.initialized = initialized;
        c.customized = customized;
        c.customMask = customMask;
        c.master = master;
        c.profile = profile;
        c.dialog = dialog;
        c.dialogAmount = dialogAmount;
        c.bass = bass;
        c.surround = surround;
        c.leveler = leveler;
        c.geq = geq;
        c.geqPreset = geqPreset;
        System.arraycopy(geqBands, 0, c.geqBands, 0, BAND_COUNT);
        return c;
    }

    public static DolbyState load(Context context) {
        SharedPreferences p;
        try {
            p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        } catch (IllegalStateException locked) {
            /* User storage is still locked; use in-memory defaults until the boot receiver runs. */
            return new DolbyState();
        }
        DolbyState s = new DolbyState();
        s.initialized = p.getBoolean(K_INIT, false);
        s.customMask = p.getInt(K_CUSTOM_MASK, 0);
        s.customized = p.getBoolean(K_CUSTOMIZED, s.customMask != 0);
        s.master = p.getBoolean(K_MASTER, true);
        s.profile = clamp(p.getInt(K_PROFILE, 0), 0, PROFILE_COUNT - 1);
        s.dialog = p.getBoolean(K_DIALOG, false);
        s.dialogAmount = clamp(p.getInt(K_DIALOG_AMOUNT, 7), 0, 16);
        s.bass = p.getBoolean(K_BASS, false);
        s.surround = p.getBoolean(K_SURROUND, false);
        s.leveler = p.getBoolean(K_LEVELER, false);
        s.geq = p.getBoolean(K_GEQ, false);
        s.geqPreset = clamp(p.getInt(K_GEQ_PRESET, 0), 0, GEQ_PRESET_NAMES.length - 1);
        System.arraycopy(GEQ_PRESETS[s.geqPreset], 0, s.geqBands, 0, BAND_COUNT);
        for (int i = 0; i < BAND_COUNT; i++) {
            s.geqBands[i] = clamp(p.getInt(K_GEQ_BAND + i, s.geqBands[i]), -480, 480);
        }
        return s;
    }

    public void save(Context context) {
        SharedPreferences.Editor e;
        try {
            e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        } catch (IllegalStateException locked) {
            return;
        }
        e.putBoolean(K_INIT, initialized);
        e.putBoolean(K_CUSTOMIZED, customized);
        e.putInt(K_CUSTOM_MASK, customMask);
        e.putBoolean(K_MASTER, master);
        e.putInt(K_PROFILE, profile);
        e.putBoolean(K_DIALOG, dialog);
        e.putInt(K_DIALOG_AMOUNT, dialogAmount);
        e.putBoolean(K_BASS, bass);
        e.putBoolean(K_SURROUND, surround);
        e.putBoolean(K_LEVELER, leveler);
        e.putBoolean(K_GEQ, geq);
        e.putInt(K_GEQ_PRESET, geqPreset);
        for (int i = 0; i < BAND_COUNT; i++) {
            e.putInt(K_GEQ_BAND + i, geqBands[i]);
        }
        e.apply();
    }

    public static int[] presetBands(int preset) {
        int p = clamp(preset, 0, GEQ_PRESETS.length - 1);
        return GEQ_PRESETS[p].clone();
    }

    /**
     * Reads the active profile's live parameters from DMS without writing anything.
     * Caller must hold the engine lock and have the controller open.
     */
    public void syncFromEngine(DolbyController c) {
        final int activeProfile = c.getProfile();
        if (activeProfile >= 0 && activeProfile < PROFILE_COUNT) {
            profile = activeProfile;
        }
        syncProfileParams(c, profile);
    }

    /**
     * Reads a specific profile's live DSP parameters from DMS without modifying {@link #master}.
     */
    public void syncProfileParams(DolbyController c, int targetProfile) {
        profile = clamp(targetProfile, 0, PROFILE_COUNT - 1);
        dialog = c.getDialogEnhancerEnabled(profile);
        dialogAmount = clamp(c.getDialogEnhancerAmount(profile), 0, 16);
        bass = c.getBassEnhancer(profile);
        surround = c.getSurroundVirtualizer(profile);
        leveler = c.getVolumeLeveler(profile);
        geq = c.getGraphicEqEnabled(profile);
        final int[] bands = c.getGraphicEqBands(profile);
        if (bands != null && bands.length == BAND_COUNT) {
            for (int i = 0; i < BAND_COUNT; i++) {
                geqBands[i] = clamp(bands[i], -480, 480);
            }
        }
        geqPreset = detectGeqPreset(geqBands);
    }

    private static int detectGeqPreset(int[] bands) {
        for (int i = 0; i < GEQ_PRESETS.length - 1; i++) {
            if (Arrays.equals(GEQ_PRESETS[i], bands)) {
                return i;
            }
        }
        return GEQ_PRESETS.length - 1;
    }

    /**
     * Applies only the persisted profile + explicitly customized DSP parameters on boot or
     * audioserver recovery, preserving stock dax-default.xml endpoint separation for untouched
     * parameters.
     */
    public void applyConfigured(DolbyController c) {
        c.setProfile(profile);
        if (customized) {
            final int mask = customMask;
            if ((mask & MASK_DIALOG) != 0) {
                c.setDialogEnhancer(profile, dialog, dialogAmount);
            }
            if ((mask & MASK_BASS) != 0) {
                c.setBassEnhancer(profile, bass);
            }
            if ((mask & MASK_SURROUND) != 0) {
                c.setSurroundVirtualizer(profile, surround);
            }
            if ((mask & MASK_LEVELER) != 0) {
                c.setVolumeLeveler(profile, leveler);
            }
            if ((mask & MASK_GEQ_BANDS) != 0) {
                c.setGraphicEqBands(profile, geqBands);
            }
            if ((mask & MASK_GEQ) != 0) {
                c.setGraphicEqEnabled(profile, geq);
            }
        }
        c.setMasterEnabled(master);
    }

    /**
     * Applies only what changed between {@code prev} and {@code target}.
     *
     * <p>When the profile changes, switches profile and reloads that profile's actual DMS values
     * into {@code target} instead of stamping the previous profile's settings across profiles.
     * When only {@code master} changes, sends only {@code setMasterEnabled}.
     */
    public static void applyDiff(DolbyState prev, DolbyState target, DolbyController c) {
        final boolean profileChanged = target.profile != prev.profile;
        final boolean masterChanged = target.master != prev.master;

        if (profileChanged) {
            c.setProfile(target.profile);
            if (c.isOpen()) {
                target.syncProfileParams(c, target.profile);
            }
            target.customMask = 0;
            target.customized = false;
            if (masterChanged) {
                c.setMasterEnabled(target.master);
            }
            target.initialized = true;
            return;
        }

        int mask = prev.customMask;
        boolean changedDsp = false;
        if (target.dialog != prev.dialog || target.dialogAmount != prev.dialogAmount) {
            c.setDialogEnhancer(target.profile, target.dialog, target.dialogAmount);
            mask |= MASK_DIALOG;
            changedDsp = true;
        }
        if (target.bass != prev.bass) {
            c.setBassEnhancer(target.profile, target.bass);
            mask |= MASK_BASS;
            changedDsp = true;
        }
        if (target.surround != prev.surround) {
            c.setSurroundVirtualizer(target.profile, target.surround);
            mask |= MASK_SURROUND;
            changedDsp = true;
        }
        if (target.leveler != prev.leveler) {
            c.setVolumeLeveler(target.profile, target.leveler);
            mask |= MASK_LEVELER;
            changedDsp = true;
        }
        if (!Arrays.equals(target.geqBands, prev.geqBands)) {
            c.setGraphicEqBands(target.profile, target.geqBands);
            mask |= MASK_GEQ_BANDS;
            changedDsp = true;
        }
        if (target.geq != prev.geq) {
            c.setGraphicEqEnabled(target.profile, target.geq);
            mask |= MASK_GEQ;
            changedDsp = true;
        }

        target.customMask = mask;
        target.customized = prev.customized || changedDsp;
        if (masterChanged || !prev.initialized) {
            c.setMasterEnabled(target.master);
        }
        target.initialized = true;
    }

    /** Push the whole state into the DAP engine. Must be called with the effect open. */
    public void apply(DolbyController c) {
        c.setProfile(profile);
        c.setDialogEnhancer(profile, dialog, dialogAmount);
        c.setBassEnhancer(profile, bass);
        c.setSurroundVirtualizer(profile, surround);
        c.setVolumeLeveler(profile, leveler);
        c.setGraphicEqBands(profile, geqBands);
        c.setGraphicEqEnabled(profile, geq);
        c.setMasterEnabled(master);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
