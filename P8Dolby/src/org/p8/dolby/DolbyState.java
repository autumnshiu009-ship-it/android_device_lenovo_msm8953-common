package org.p8.dolby;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Persisted UI/engine state.  The DAP engine itself also caches parameters in
 * /data/vendor/media/dax_sqlite3.db through the dms service, but keeping our
 * own copy lets the boot receiver restore the exact user configuration in a
 * few milliseconds without touching the tuning XML.
 */
public final class DolbyState {
    public static final int PROFILE_COUNT = 5;
    public static final int BAND_COUNT = 20;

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
    public boolean master = true;
    public int profile = 0;
    public boolean dialog;
    public int dialogAmount = 6;
    public boolean bass;
    public boolean surround;
    public boolean leveler;
    public boolean geq;
    public int geqPreset;
    public final int[] geqBands = new int[BAND_COUNT];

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
        s.master = p.getBoolean(K_MASTER, true);
        s.profile = clamp(p.getInt(K_PROFILE, 0), 0, PROFILE_COUNT - 1);
        s.dialog = p.getBoolean(K_DIALOG, false);
        s.dialogAmount = clamp(p.getInt(K_DIALOG_AMOUNT, 6), 0, 16);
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
        e.putBoolean(K_INIT, true);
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
