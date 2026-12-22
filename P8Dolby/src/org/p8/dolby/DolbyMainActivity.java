package org.p8.dolby;

import android.Manifest;
import android.content.pm.PackageManager;
import android.media.audiofx.Visualizer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.slider.Slider;

import java.util.Locale;

/**
 * Android 15 Material 3 Dolby Atmos control app for Lenovo P8 (TB-8703F).
 *
 * <p>Runs directly in the persistent org.p8.dolby process (zero Binder lag),
 * featuring a live 20-band FFT audio spectrum visualizer with interactive EQ
 * curve sculpting, Intelligent Equalizer (IEQ), native profile reset (0x0c000000),
 * and adaptive two-pane tablet landscape layout.
 */
public class DolbyMainActivity extends AppCompatActivity {
    private static final String TAG = "DolbyMainActivity";
    private static final int REQ_RECORD_AUDIO = 1001;
    private static final long GEQ_DEBOUNCE_MS = 100L;
    private static final long DIALOG_DEBOUNCE_MS = 120L;
    private static final long IDLE_DECAY_INTERVAL_MS = 33L;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private DolbyEngine mEngine;
    private DolbyState mState = new DolbyState();
    private boolean mEngineOpen;
    private boolean mUpdatingUi;
    private String mOutputDeviceLabel = "双扬声器";
    private boolean mIsBuiltInSpeaker = true;

    private Visualizer mVisualizer;
    private int mVisualizerRateMhz = 48000000;
    private boolean mVisualizerRunning;
    private long mLastFftFrameMs;

    private MaterialToolbar mToolbar;
    private TextView mTvDeviceBadge;
    private MaterialButton mBtnReset;
    private MaterialSwitch mSwMaster;
    private TextView mTvMasterSub;

    private DolbySpectrumView mSpectrumView;
    private TextView mTvSpectrumStatus;
    private MaterialSwitch mSwGeq;
    private ChipGroup mCgGeqPresets;

    private ChipGroup mCgProfiles;
    private TextView mTvProfileDesc;
    private ChipGroup mCgIeq;

    private MaterialSwitch mSwLeveler;
    private MaterialSwitch mSwDialog;
    private View mDialogSliderRow;
    private Slider mSliderDialog;
    private TextView mTvDialogValue;
    private MaterialSwitch mSwSurround;
    private MaterialSwitch mSwBass;
    private TextView mTvBassSummary;

    private final int[] mProfileChipIds = {
            R.id.chip_profile_0, R.id.chip_profile_1, R.id.chip_profile_2,
            R.id.chip_profile_3, R.id.chip_profile_4
    };
    private final int[] mIeqChipIds = {
            R.id.chip_ieq_0, R.id.chip_ieq_1, R.id.chip_ieq_2, R.id.chip_ieq_3
    };
    private final int[] mGeqChipIds = {
            R.id.chip_geq_0, R.id.chip_geq_1, R.id.chip_geq_2,
            R.id.chip_geq_3, R.id.chip_geq_4
    };

    private final DolbyEngine.StateListener mEngineListener = snapshot ->
            mMainHandler.post(() -> {
                if (snapshot != null && !isFinishing() && !isDestroyed()) {
                    mState = snapshot.state.copy();
                    mEngineOpen = snapshot.engineOpen;
                    if (snapshot.outputDeviceLabel != null) {
                        mOutputDeviceLabel = snapshot.outputDeviceLabel;
                    }
                    mIsBuiltInSpeaker = snapshot.isBuiltInSpeaker;
                    bindUi();
                }
            });

    private final Runnable mCommitGeqRunnable = () -> commitState(mState.copy());
    private final Runnable mCommitDialogRunnable = () -> commitState(mState.copy());

    private final Runnable mIdleDecayRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mVisualizerRunning) {
                return;
            }
            if (android.os.SystemClock.uptimeMillis() - mLastFftFrameMs > 180L) {
                mSpectrumView.decaySpectrum();
                updateSpectrumStatus(false);
            }
            mMainHandler.postDelayed(this, IDLE_DECAY_INTERVAL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_dolby_main);

        mEngine = DolbyEngine.get(this);
        mEngine.start();

        View root = findViewById(R.id.dolby_root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        bindViews();
        wireListeners();
    }

    @Override
    protected void onStart() {
        super.onStart();
        mEngine.addStateListener(mEngineListener);
        refreshFromEngine();
        startVisualizerIfPermitted();
    }

    @Override
    protected void onStop() {
        super.onStop();
        mEngine.removeStateListener(mEngineListener);
        mMainHandler.removeCallbacks(mCommitGeqRunnable);
        mMainHandler.removeCallbacks(mCommitDialogRunnable);
        stopVisualizer();
    }

    private void bindViews() {
        mToolbar = findViewById(R.id.toolbar);
        mTvDeviceBadge = findViewById(R.id.tv_device_badge);
        mBtnReset = findViewById(R.id.btn_reset);
        mSwMaster = findViewById(R.id.sw_master);
        mTvMasterSub = findViewById(R.id.tv_master_sub);

        mSpectrumView = findViewById(R.id.spectrum_view);
        mTvSpectrumStatus = findViewById(R.id.tv_spectrum_status);
        mSwGeq = findViewById(R.id.sw_geq);
        mCgGeqPresets = findViewById(R.id.cg_geq_presets);

        mCgProfiles = findViewById(R.id.cg_profiles);
        mTvProfileDesc = findViewById(R.id.tv_profile_desc);
        mCgIeq = findViewById(R.id.cg_ieq);

        mSwLeveler = findViewById(R.id.sw_leveler);
        mSwDialog = findViewById(R.id.sw_dialog);
        mDialogSliderRow = findViewById(R.id.dialog_slider_row);
        mSliderDialog = findViewById(R.id.slider_dialog);
        mTvDialogValue = findViewById(R.id.tv_dialog_value);
        mSwSurround = findViewById(R.id.sw_surround);
        mSwBass = findViewById(R.id.sw_bass);
        mTvBassSummary = findViewById(R.id.tv_bass_summary);
    }

    private void wireListeners() {
        mToolbar.setNavigationOnClickListener(v -> finish());

        mBtnReset.setOnClickListener(v -> mEngine.postTask(() -> {
            final DolbyEngine.StateSnapshot snap = mEngine.resetCurrentProfile();
            mMainHandler.post(() -> {
                mState = snap.state.copy();
                mEngineOpen = snap.engineOpen;
                if (snap.outputDeviceLabel != null) {
                    mOutputDeviceLabel = snap.outputDeviceLabel;
                }
                mIsBuiltInSpeaker = snap.isBuiltInSpeaker;
                bindUi();
                Toast.makeText(this, R.string.toast_reset_done, Toast.LENGTH_SHORT).show();
            });
        }));

        mSwMaster.setOnCheckedChangeListener((btn, checked) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.master = checked;
            bindUi();
            mEngine.postTask(() -> mEngine.setMasterOnly(checked));
        });

        mCgProfiles.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (mUpdatingUi || checkedIds.isEmpty()) {
                return;
            }
            int id = checkedIds.get(0);
            for (int i = 0; i < mProfileChipIds.length; i++) {
                if (mProfileChipIds[i] == id && mState.profile != i) {
                    DolbyState next = mState.copy();
                    next.profile = i;
                    mState = next;
                    bindUi();
                    commitState(next);
                    return;
                }
            }
        });

        mCgIeq.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (mUpdatingUi || checkedIds.isEmpty()) {
                return;
            }
            int id = checkedIds.get(0);
            for (int i = 0; i < mIeqChipIds.length; i++) {
                if (mIeqChipIds[i] == id && mState.ieqPreset != i) {
                    mState.ieqPreset = i;
                    mSpectrumView.setDolbyState(mState.master, mState.geq,
                            mState.geqBands, mState.ieqPreset);
                    commitState(mState.copy());
                    return;
                }
            }
        });

        mSwGeq.setOnCheckedChangeListener((btn, checked) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.geq = checked;
            mSpectrumView.setDolbyState(mState.master, mState.geq,
                    mState.geqBands, mState.ieqPreset);
            commitState(mState.copy());
        });

        mCgGeqPresets.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (mUpdatingUi || checkedIds.isEmpty()) {
                return;
            }
            int id = checkedIds.get(0);
            for (int i = 0; i < mGeqChipIds.length; i++) {
                if (mGeqChipIds[i] == id) {
                    mState.geqPreset = i;
                    if (i < DolbyState.GEQ_PRESET_NAMES.length - 1) {
                        int[] bands = DolbyState.presetBands(i);
                        System.arraycopy(bands, 0, mState.geqBands, 0, DolbyState.BAND_COUNT);
                    }
                    mState.geq = true;
                    bindUi();
                    commitState(mState.copy());
                    return;
                }
            }
        });

        mSpectrumView.setOnBandsChangedListener(new DolbySpectrumView.OnBandsChangedListener() {
            @Override
            public void onBandDragging(int[] bands) {
                System.arraycopy(bands, 0, mState.geqBands, 0, DolbyState.BAND_COUNT);
                mState.geq = true;
                mState.geqPreset = DolbyState.detectGeqPreset(mState.geqBands);
                mUpdatingUi = true;
                mSwGeq.setChecked(true);
                selectChip(mGeqChipIds, mState.geqPreset);
                mUpdatingUi = false;
                mMainHandler.removeCallbacks(mCommitGeqRunnable);
                mMainHandler.postDelayed(mCommitGeqRunnable, GEQ_DEBOUNCE_MS);
            }

            @Override
            public void onBandsCommitted(int[] bands) {
                System.arraycopy(bands, 0, mState.geqBands, 0, DolbyState.BAND_COUNT);
                mState.geq = true;
                mState.geqPreset = DolbyState.detectGeqPreset(mState.geqBands);
                mMainHandler.removeCallbacks(mCommitGeqRunnable);
                commitState(mState.copy());
            }
        });

        mSwLeveler.setOnCheckedChangeListener((btn, checked) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.leveler = checked;
            commitState(mState.copy());
        });

        mSwDialog.setOnCheckedChangeListener((btn, checked) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.dialog = checked;
            mDialogSliderRow.setVisibility(checked ? View.VISIBLE : View.GONE);
            commitState(mState.copy());
        });

        mSliderDialog.addOnChangeListener((slider, value, fromUser) -> {
            if (!fromUser || mUpdatingUi) {
                return;
            }
            int amt = Math.round(value);
            mState.dialogAmount = amt;
            mTvDialogValue.setText(String.format(Locale.US, "%d / 16", amt));
            mMainHandler.removeCallbacks(mCommitDialogRunnable);
            mMainHandler.postDelayed(mCommitDialogRunnable, DIALOG_DEBOUNCE_MS);
        });

        mSwSurround.setOnCheckedChangeListener((btn, checked) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.surround = checked;
            commitState(mState.copy());
        });

        mSwBass.setOnCheckedChangeListener((btn, checked) -> {
            if (mUpdatingUi || mIsBuiltInSpeaker) {
                return;
            }
            mState.bass = checked;
            commitState(mState.copy());
        });
    }

    private void refreshFromEngine() {
        mEngine.postTask(() -> {
            final DolbyEngine.StateSnapshot snap = mEngine.getStateSnapshot();
            mMainHandler.post(() -> {
                mState = snap.state.copy();
                mEngineOpen = snap.engineOpen;
                if (snap.outputDeviceLabel != null) {
                    mOutputDeviceLabel = snap.outputDeviceLabel;
                }
                mIsBuiltInSpeaker = snap.isBuiltInSpeaker;
                bindUi();
            });
        });
    }

    private void commitState(DolbyState target) {
        mEngine.postTask(() -> mEngine.applyState(target));
    }

    private void bindUi() {
        mUpdatingUi = true;
        try {
            mTvDeviceBadge.setText(mOutputDeviceLabel);
            mSwMaster.setChecked(mState.master);

            int p = Math.max(0, Math.min(DolbyState.PROFILE_COUNT - 1, mState.profile));
            if (!mEngineOpen) {
                mTvMasterSub.setText(R.string.status_engine_connecting);
            } else if (mState.master) {
                mTvMasterSub.setText(getString(R.string.status_active_fmt,
                        DolbyState.PROFILE_NAMES[p], mOutputDeviceLabel));
            } else {
                mTvMasterSub.setText(R.string.status_off);
            }

            selectChip(mProfileChipIds, p);
            mTvProfileDesc.setText(DolbyState.PROFILE_DESCS[p]);

            selectChip(mIeqChipIds, mState.ieqPreset);
            selectChip(mGeqChipIds, mState.geqPreset);

            mSwGeq.setChecked(mState.geq);
            mSwLeveler.setChecked(mState.leveler);
            mSwDialog.setChecked(mState.dialog);
            mDialogSliderRow.setVisibility(mState.dialog ? View.VISIBLE : View.GONE);
            mSliderDialog.setValue(Math.max(0, Math.min(16, mState.dialogAmount)));
            mTvDialogValue.setText(String.format(Locale.US, "%d / 16", mState.dialogAmount));
            mSwSurround.setChecked(mState.surround);
            mSwBass.setChecked(!mIsBuiltInSpeaker && mState.bass);
            if (mTvBassSummary != null) {
                mTvBassSummary.setText(mIsBuiltInSpeaker
                        ? R.string.bass_summary_speaker_disabled
                        : R.string.bass_summary);
            }

            final boolean controlsEnabled = mEngineOpen && mState.master;
            setGroupEnabled(mCgProfiles, controlsEnabled);
            setGroupEnabled(mCgIeq, controlsEnabled);
            setGroupEnabled(mCgGeqPresets, controlsEnabled);
            mSwGeq.setEnabled(controlsEnabled);
            mSwLeveler.setEnabled(controlsEnabled);
            mSwDialog.setEnabled(controlsEnabled);
            mSliderDialog.setEnabled(controlsEnabled && mState.dialog);
            mSwSurround.setEnabled(controlsEnabled);
            mSwBass.setEnabled(controlsEnabled && !mIsBuiltInSpeaker);
            mBtnReset.setEnabled(controlsEnabled);

            mSpectrumView.setDolbyState(mState.master, mState.geq,
                    mState.geqBands, mState.ieqPreset);
        } finally {
            mUpdatingUi = false;
        }
    }

    private void selectChip(int[] chipIds, int index) {
        if (index < 0 || index >= chipIds.length) {
            return;
        }
        Chip chip = findViewById(chipIds[index]);
        if (chip != null && !chip.isChecked()) {
            chip.setChecked(true);
        }
    }

    private static void setGroupEnabled(ChipGroup group, boolean enabled) {
        group.setEnabled(enabled);
        for (int i = 0; i < group.getChildCount(); i++) {
            group.getChildAt(i).setEnabled(enabled);
        }
    }

    /* ---------------- Live 20-Band Visualizer Lifecycle ---------------- */

    private void startVisualizerIfPermitted() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            updateSpectrumStatus(false);
            return;
        }
        startVisualizer();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD_AUDIO
                && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVisualizer();
        }
    }

    private void startVisualizer() {
        stopVisualizer();
        try {
            Visualizer vis = new Visualizer(0);
            int[] range = Visualizer.getCaptureSizeRange();
            int captureSize = Math.min(1024, range[1]);
            captureSize = Math.max(range[0], captureSize);
            vis.setCaptureSize(captureSize);
            vis.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED);
            mVisualizerRateMhz = vis.getSamplingRate();
            int rate = Math.min(Visualizer.getMaxCaptureRate(), 30000); /* 30 Hz */
            vis.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override
                public void onWaveFormDataCapture(Visualizer visualizer, byte[] waveform,
                                                  int samplingRate) {
                }

                @Override
                public void onFftDataCapture(Visualizer visualizer, byte[] fft,
                                             int samplingRate) {
                    final byte[] copy = fft.clone();
                    final int rateMhz = samplingRate > 0 ? samplingRate : mVisualizerRateMhz;
                    mMainHandler.post(() -> {
                        if (!mVisualizerRunning) {
                            return;
                        }
                        mLastFftFrameMs = android.os.SystemClock.uptimeMillis();
                        boolean active = mSpectrumView.updateFft(copy, rateMhz);
                        updateSpectrumStatus(active);
                    });
                }
            }, rate, false, true);
            vis.setEnabled(true);
            mVisualizer = vis;
            mVisualizerRunning = true;
            mLastFftFrameMs = android.os.SystemClock.uptimeMillis();
            mMainHandler.postDelayed(mIdleDecayRunnable, IDLE_DECAY_INTERVAL_MS);
        } catch (Throwable t) {
            Log.w(TAG, "Unable to start Visualizer(0)", t);
            updateSpectrumStatus(false);
        }
    }

    private void stopVisualizer() {
        mVisualizerRunning = false;
        mMainHandler.removeCallbacks(mIdleDecayRunnable);
        if (mVisualizer != null) {
            try {
                mVisualizer.setEnabled(false);
            } catch (Throwable ignored) {
            }
            try {
                mVisualizer.release();
            } catch (Throwable ignored) {
            }
            mVisualizer = null;
        }
    }

    private void updateSpectrumStatus(boolean active) {
        if (mTvSpectrumStatus == null) {
            return;
        }
        if (active) {
            mTvSpectrumStatus.setText(R.string.spectrum_live);
            mTvSpectrumStatus.setAlpha(1.0f);
        } else {
            mTvSpectrumStatus.setText(R.string.spectrum_idle);
            mTvSpectrumStatus.setAlpha(0.7f);
        }
    }
}
