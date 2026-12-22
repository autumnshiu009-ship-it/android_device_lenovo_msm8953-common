/*
 * Dolby DAX3 (DAPv2 2.7.0.6) controller for Lenovo P8 / TB-8703F.
 *
 * The Moto dms@1.0 service exposes the standard Dolby DAP parameter block
 * through the "dap" AudioEffect (UUID 9d4921da-8225-4f29-aefa-39537a04bcaa):
 *
 *   set:    AudioEffect.setParameter(5, [0x01000000, count, profile, paramId, v0..vN])
 *   get:    AudioEffect.getParameter(0x01000005 | (profile << 8) | (paramId << 16), buf)
 *   global: setParameter(5, [paramId, 1, value]) / getParameter(paramId + 5, buf)
 *   pregain:  setParameter(16, [volumeQ24])        -> EffectContext::setPregain()
 *   rotation: setParameter(5, [0x0e000000, 1, deg]) -> EffectDap::setRotation()
 *   reset:    setParameter(5, [0x0c000000, 1, prof]) -> DsManager::resetProfile()
 */
package org.p8.dolby;

import android.media.audiofx.AudioEffect;
import android.util.Log;

import java.util.UUID;

public final class DolbyController implements AutoCloseable {
    private static final String TAG = "P8Dolby";

    private static final UUID DAP_IMPL_UUID =
            UUID.fromString("9d4921da-8225-4f29-aefa-39537a04bcaa");
    private static final int CMD_SET_PARAM = 5;
    private static final int CMD_SET_PREGAIN = 16;
    private static final int DAP_BLOCK_MAGIC = 0x01000000;
    private static final int DAP_GET_BASE = 0x01000005;

    /* DsParams (daxService 04.03.01 / libdlbdsservice.so) */
    public static final int P_DAP_ENABLE = 0x00;        /* global */
    public static final int P_HP_VIRTUALIZER = 0x65;
    public static final int P_SPK_VIRTUALIZER = 0x66;
    public static final int P_VOLUME_LEVELER = 0x67;
    public static final int P_IEQ_PRESET = 0x68;        /* 0=off, 1=detailed(focused), 2=balanced(open), 3=warm(rich) */
    public static final int P_DE_ENABLE = 0x69;
    public static final int P_GEQ_ENABLE = 0x6a;
    public static final int P_IEQ_AMOUNT = 0x6b;        /* 0..16 */
    public static final int P_DE_AMOUNT = 0x6c;         /* 0..16 */
    public static final int P_DE_DUCKING = 0x6d;        /* 0..16 */
    public static final int P_GEQ_BANDS = 0x6e;         /* 20 x 1/16 dB */
    public static final int P_BASS_ENABLE = 0x6f;
    public static final int P_NUM_PROFILES = 0x03000000; /* global */
    public static final int P_PROFILE = 0x0a000000;      /* global */
    public static final int P_RESET_PROFILE = 0x0c000000;/* global */
    public static final int P_ROTATION = 0x0e000000;     /* libswdap local: 0/90/180/270 */

    private AudioEffect mEffect;
    private boolean mOpen;
    private AudioEffect.OnControlStatusChangeListener mControlStatusListener;

    public synchronized void setControlStatusListener(
            AudioEffect.OnControlStatusChangeListener listener) {
        mControlStatusListener = listener;
        if (mEffect != null) {
            try {
                mEffect.setControlStatusListener(listener);
            } catch (Throwable t) {
                Log.w(TAG, "setControlStatusListener failed", t);
            }
        }
    }

    public synchronized boolean open() {
        return open(false);
    }

    public synchronized boolean open(boolean enableImmediately) {
        if (mOpen) {
            return true;
        }
        AudioEffect effect = null;
        try {
            effect = new AudioEffect(AudioEffect.EFFECT_TYPE_NULL, DAP_IMPL_UUID, 0, 0);
            if (mControlStatusListener != null) {
                effect.setControlStatusListener(mControlStatusListener);
            }
            if (enableImmediately) {
                int rc = effect.setEnabled(true);
                if (rc == AudioEffect.ERROR_DEAD_OBJECT) {
                    Log.w(TAG, "Dolby DAP effect died during open()");
                    releaseQuietly(effect);
                    return false;
                }
            } else {
                byte[] probe = new byte[12];
                putInt(probe, 0, P_DAP_ENABLE);
                int rc = effect.getParameter(P_DAP_ENABLE + 5, probe);
                if (rc == AudioEffect.ERROR_DEAD_OBJECT) {
                    Log.w(TAG, "Dolby DAP effect died during open() probe");
                    releaseQuietly(effect);
                    return false;
                }
            }
            mEffect = effect;
            mOpen = true;
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Unable to open Dolby DAP effect", t);
            releaseQuietly(effect);
            mEffect = null;
            mOpen = false;
            return false;
        }
    }

    /** Probes the underlying AudioEffect via IPC to detect audioserver restarts. */
    public synchronized boolean isAlive() {
        if (!mOpen || mEffect == null) {
            return false;
        }
        int val = getIntParam(P_DAP_ENABLE, -1);
        return mOpen && val >= 0;
    }

    private static void releaseQuietly(AudioEffect effect) {
        if (effect != null) {
            try {
                effect.release();
            } catch (Throwable t) {
                Log.w(TAG, "release failed", t);
            }
        }
    }

    public synchronized boolean isOpen() {
        return mOpen;
    }

    @Override
    public synchronized void close() {
        if (mEffect != null) {
            try {
                mEffect.release();
            } catch (Throwable t) {
                Log.w(TAG, "release failed", t);
            }
        }
        mEffect = null;
        mOpen = false;
    }

    public synchronized int getProfile() {
        return getIntParam(P_PROFILE, 0);
    }

    public synchronized void setProfile(int profile) {
        setIntParam(P_PROFILE, profile);
    }

    public synchronized void resetProfile(int profile) {
        setIntParam(P_RESET_PROFILE, clamp(profile, 0, DolbyState.PROFILE_COUNT - 1));
    }

    public synchronized int getNumProfiles() {
        return getIntParam(P_NUM_PROFILES, 5);
    }

    /**
     * Pushes external AudioMixer volume (Q24 linear: 16777216 = 0 dB) into
     * libswdap.so EffectContext::setPregain() (paramId 16 -> dap_cpdp_pregain_set),
     * matching stock Android 6.0 EffectDapController so Volume Leveler and
     * Audio Regulator track true acoustic output headroom.
     */
    public synchronized void setPregain(int volumeQ24) {
        if (!mOpen) {
            return;
        }
        byte[] buf = new byte[4];
        putInt(buf, 0, clamp(volumeQ24, 0, 1 << 24));
        try {
            int rc = mEffect.setParameter(CMD_SET_PREGAIN, buf);
            if (rc == AudioEffect.ERROR_DEAD_OBJECT) {
                Log.w(TAG, "setPregain returned ERROR_DEAD_OBJECT, closing effect");
                close();
            }
        } catch (Throwable t) {
            Log.w(TAG, "setPregain failed", t);
        }
    }

    /**
     * Reports display rotation (0 / 90 / 180 / 270 degrees) to libswdap.so
     * EffectDap::setRotation() so stereo speaker L/R swap activates cleanly on 270°.
     */
    public synchronized void setRotation(int degrees) {
        int normalized = ((degrees % 360) + 360) % 360;
        setIntParam(P_ROTATION, normalized);
    }

    public synchronized void setMasterEnabled(boolean enabled) {
        if (!mOpen) {
            return;
        }
        setIntParam(P_DAP_ENABLE, enabled ? 1 : 0);
        if (!mOpen) {
            return;
        }
        try {
            int rc = mEffect.setEnabled(enabled);
            if (rc == AudioEffect.ERROR_DEAD_OBJECT) {
                Log.w(TAG, "setEnabled returned ERROR_DEAD_OBJECT, closing effect");
                close();
            }
        } catch (Throwable t) {
            Log.w(TAG, "setEnabled failed", t);
        }
    }

    public synchronized boolean getMasterEnabled() {
        return getIntParam(P_DAP_ENABLE, 0) > 0;
    }

    public synchronized void setDialogEnhancer(int profile, boolean enabled, int amount) {
        setDapInt(profile, P_DE_ENABLE, enabled ? 1 : 0);
        setDapInt(profile, P_DE_AMOUNT, clamp(amount, 0, 16));
    }

    public synchronized boolean getDialogEnhancerEnabled(int profile) {
        int[] v = getDapInts(profile, P_DE_ENABLE, 1);
        return v != null && v[0] > 0;
    }

    public synchronized int getDialogEnhancerAmount(int profile) {
        int[] v = getDapInts(profile, P_DE_AMOUNT, 1);
        return v == null ? 7 : v[0];
    }

    public synchronized void setBassEnhancer(int profile, boolean enabled) {
        setDapInt(profile, P_BASS_ENABLE, enabled ? 1 : 0);
    }

    public synchronized boolean getBassEnhancer(int profile) {
        int[] v = getDapInts(profile, P_BASS_ENABLE, 1);
        return v != null && v[0] > 0;
    }

    public synchronized void setSurroundVirtualizer(int profile, boolean enabled) {
        /* Match stock Lenovo P8 tuning: keep speaker virtualizer OFF, control headphone only. */
        setDapInt(profile, P_SPK_VIRTUALIZER, 0);
        setDapInt(profile, P_HP_VIRTUALIZER, enabled ? 1 : 0);
    }

    public synchronized boolean getSurroundVirtualizer(int profile) {
        int[] hp = getDapInts(profile, P_HP_VIRTUALIZER, 1);
        return hp != null && hp[0] > 0;
    }

    public synchronized void setVolumeLeveler(int profile, boolean enabled) {
        setDapInt(profile, P_VOLUME_LEVELER, enabled ? 1 : 0);
    }

    public synchronized boolean getVolumeLeveler(int profile) {
        int[] v = getDapInts(profile, P_VOLUME_LEVELER, 1);
        return v != null && v[0] > 0;
    }

    public synchronized void setIeqPreset(int profile, int preset) {
        setDapInt(profile, P_IEQ_PRESET, clamp(preset, 0, 3));
    }

    public synchronized int getIeqPreset(int profile) {
        int[] v = getDapInts(profile, P_IEQ_PRESET, 1);
        return v == null ? 0 : clamp(v[0], 0, 3);
    }

    public synchronized void setIeqAmount(int profile, int amount) {
        setDapInt(profile, P_IEQ_AMOUNT, clamp(amount, 0, 16));
    }

    public synchronized int getIeqAmount(int profile) {
        int[] v = getDapInts(profile, P_IEQ_AMOUNT, 1);
        return v == null ? 10 : clamp(v[0], 0, 16);
    }

    public synchronized void setGraphicEqEnabled(int profile, boolean enabled) {
        setDapInt(profile, P_GEQ_ENABLE, enabled ? 1 : 0);
    }

    public synchronized boolean getGraphicEqEnabled(int profile) {
        int[] v = getDapInts(profile, P_GEQ_ENABLE, 1);
        return v != null && v[0] > 0;
    }

    public synchronized void setGraphicEqBands(int profile, int[] gains) {
        if (gains == null || gains.length != 20) {
            Log.w(TAG, "GEQ needs exactly 20 bands");
            return;
        }
        int[] clamped = new int[20];
        for (int i = 0; i < 20; i++) {
            clamped[i] = clamp(gains[i], -480, 480);
        }
        setDap(profile, P_GEQ_BANDS, clamped);
    }

    public synchronized int[] getGraphicEqBands(int profile) {
        return getDapInts(profile, P_GEQ_BANDS, 20);
    }

    /* ------------------------------------------------------------------ */

    private void setDapInt(int profile, int paramId, int value) {
        setDap(profile, paramId, new int[]{value});
    }

    private void setDap(int profile, int paramId, int[] values) {
        if (!mOpen) {
            return;
        }
        byte[] buf = new byte[(values.length + 4) * 4];
        int o = 0;
        o += putInt(buf, o, DAP_BLOCK_MAGIC);
        o += putInt(buf, o, values.length + 1);
        o += putInt(buf, o, profile);
        o += putInt(buf, o, paramId);
        for (int v : values) {
            o += putInt(buf, o, v);
        }
        try {
            int rc = mEffect.setParameter(CMD_SET_PARAM, buf);
            if (rc == AudioEffect.ERROR_DEAD_OBJECT) {
                Log.w(TAG, "setParameter returned ERROR_DEAD_OBJECT, closing effect");
                close();
            } else if (rc < 0 && rc != AudioEffect.ERROR_INVALID_OPERATION) {
                Log.w(TAG, "setParameter(param=" + Integer.toHexString(paramId)
                        + ", profile=" + profile + ") rc=" + rc);
            }
        } catch (Throwable t) {
            Log.w(TAG, "setParameter failed", t);
        }
    }

    private int[] getDapInts(int profile, int paramId, int count) {
        if (!mOpen) {
            return null;
        }
        byte[] buf = new byte[(count + 2) * 4];
        int key = DAP_GET_BASE + (profile << 8) + (paramId << 16);
        try {
            int rc = mEffect.getParameter(key, buf);
            if (rc == AudioEffect.ERROR_DEAD_OBJECT) {
                Log.w(TAG, "getParameter returned ERROR_DEAD_OBJECT, closing effect");
                close();
                return null;
            }
            if (rc < 0) {
                return null;
            }
        } catch (Throwable t) {
            return null;
        }
        int[] out = new int[count];
        for (int i = 0; i < count; i++) {
            out[i] = readInt(buf, i * 4);
        }
        return out;
    }

    private int getIntParam(int paramId, int def) {
        if (!mOpen) {
            return def;
        }
        byte[] buf = new byte[12];
        putInt(buf, 0, paramId);
        try {
            int rc = mEffect.getParameter(paramId + 5, buf);
            if (rc == AudioEffect.ERROR_DEAD_OBJECT) {
                Log.w(TAG, "getIntParam returned ERROR_DEAD_OBJECT, closing effect");
                close();
                return def;
            }
            if (rc < 0) {
                return def;
            }
            return readInt(buf, 0);
        } catch (Throwable t) {
            return def;
        }
    }

    private void setIntParam(int paramId, int value) {
        if (!mOpen) {
            return;
        }
        byte[] buf = new byte[12];
        int o = 0;
        o += putInt(buf, o, paramId);
        o += putInt(buf, o, 1);
        putInt(buf, o, value);
        try {
            int rc = mEffect.setParameter(CMD_SET_PARAM, buf);
            if (rc == AudioEffect.ERROR_DEAD_OBJECT) {
                Log.w(TAG, "setIntParam returned ERROR_DEAD_OBJECT, closing effect");
                close();
            }
        } catch (Throwable t) {
            Log.w(TAG, "setIntParam failed", t);
        }
    }

    private static int putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
        b[off + 2] = (byte) ((v >> 16) & 0xff);
        b[off + 3] = (byte) ((v >> 24) & 0xff);
        return 4;
    }

    private static int readInt(byte[] b, int off) {
        return (b[off] & 0xff)
                | ((b[off + 1] & 0xff) << 8)
                | ((b[off + 2] & 0xff) << 16)
                | ((b[off + 3] & 0xff) << 24);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
