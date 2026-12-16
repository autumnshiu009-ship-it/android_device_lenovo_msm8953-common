package org.p8.dolby;

import android.app.Activity;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;

/**
 * Single-screen, framework-only control panel.  The DAP effect is owned by the persistent
 * {@link DolbyEngine} so Dolby processing stays active after this activity closes.
 */
public class DolbySettingsActivity extends Activity {
    private static final int GEQ_RANGE = 192;   /* +/- 12 dB in 1/16 dB units */
    private static final int GEQ_MAX = GEQ_RANGE * 2;

    private DolbyController mController;
    private DolbyState mState;
    private boolean mEngineOk;
    private boolean mUpdatingUi;

    private Switch mSwMaster;
    private Switch mSwDialog;
    private Switch mSwBass;
    private Switch mSwSurround;
    private Switch mSwLeveler;
    private Switch mSwGeq;
    private RadioGroup mRgProfile;
    private SeekBar mSbDialogAmount;
    private Spinner mSpGeqPreset;
    private TextView mTvDialogAmount;
    private TextView mTvStatus;
    private final SeekBar[] mBandBars = new SeekBar[DolbyState.BAND_COUNT];
    private final TextView[] mBandValues = new TextView[DolbyState.BAND_COUNT];

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mState = DolbyState.load(this);
        setContentView(R.layout.activity_dolby);
        setTitle(R.string.app_name);

        mSwMaster = findViewById(R.id.sw_master);
        mSwDialog = findViewById(R.id.sw_dialog);
        mSwBass = findViewById(R.id.sw_bass);
        mSwSurround = findViewById(R.id.sw_surround);
        mSwLeveler = findViewById(R.id.sw_leveler);
        mSwGeq = findViewById(R.id.sw_geq);
        mRgProfile = findViewById(R.id.rg_profile);
        mSbDialogAmount = findViewById(R.id.sb_dialog_amount);
        mSpGeqPreset = findViewById(R.id.sp_geq_preset);
        mTvDialogAmount = findViewById(R.id.tv_dialog_amount);
        mTvStatus = findViewById(R.id.tv_status);

        buildBandRows();
        setupPresetSpinner();
        setupListeners();
        updateUiFromState();
    }

    @Override
    protected void onStart() {
        super.onStart();
        DolbyEngine engine = DolbyEngine.get(this);
        mEngineOk = engine.ensureOpen();
        mController = engine.controller();
        if (mEngineOk) {
            if (!mState.initialized) {
                syncFromEngine();
            }
            mState.apply(mController);
            mTvStatus.setText(R.string.status_connected);
        } else {
            engine.start();
            mTvStatus.setText(R.string.status_failed);
        }
        updateUiFromState();
    }

    @Override
    protected void onStop() {
        /* Keep the shared engine alive so headphone/speaker Dolby is not lost when the UI
         * closes.  DolbyEngine releases it only when the process dies. */
        mController = null;
        mEngineOk = false;
        super.onStop();
    }

    /* ------------------------------------------------------------------ */

    private void buildBandRows() {
        LinearLayout container = findViewById(R.id.ll_geq_bands);
        for (int i = 0; i < DolbyState.BAND_COUNT; i++) {
            final int band = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            TextView freq = new TextView(this);
            freq.setText(freqLabel(DolbyState.BAND_FREQS[i]));
            freq.setTextSize(12);
            freq.setAlpha(0.75f);
            freq.setWidth(dp(56));

            SeekBar bar = new SeekBar(this);
            bar.setMax(GEQ_MAX);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            bar.setLayoutParams(barLp);

            TextView value = new TextView(this);
            value.setTextSize(12);
            value.setWidth(dp(64));
            value.setGravity(Gravity.END);

            row.addView(freq);
            row.addView(bar);
            row.addView(value);
            container.addView(row);

            mBandBars[i] = bar;
            mBandValues[i] = value;

            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    mBandValues[band].setText(dbLabel(progress - GEQ_RANGE));
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                    if (mUpdatingUi) {
                        return;
                    }
                    mState.geqBands[band] = seekBar.getProgress() - GEQ_RANGE;
                    mState.geqPreset = DolbyState.GEQ_PRESET_NAMES.length - 1;
                    mState.geq = true;
                    mUpdatingUi = true;
                    mSpGeqPreset.setSelection(mState.geqPreset);
                    mSwGeq.setChecked(true);
                    mUpdatingUi = false;
                    saveAndApply();
                }
            });
        }
    }

    private void setupPresetSpinner() {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, DolbyState.GEQ_PRESET_NAMES);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mSpGeqPreset.setAdapter(adapter);
        mSpGeqPreset.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                /* Spinner callbacks can arrive asynchronously after a
                 * programmatic setSelection(); comparing with the stored
                 * value makes those no-ops while still reacting to real
                 * user picks. */
                if (mUpdatingUi || position == mState.geqPreset) {
                    return;
                }
                mState.geqPreset = position;
                if (position < DolbyState.GEQ_PRESET_NAMES.length - 1) {
                    int[] bands = DolbyState.presetBands(position);
                    System.arraycopy(bands, 0, mState.geqBands, 0, bands.length);
                    mState.geq = true;
                    mUpdatingUi = true;
                    mSwGeq.setChecked(true);
                    refreshBandBars();
                    mUpdatingUi = false;
                }
                saveAndApply();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    private void setupListeners() {
        mSwMaster.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.master = isChecked;
            saveAndApply();
            updateEnabledState();
        });

        mRgProfile.setOnCheckedChangeListener((group, checkedId) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.profile = group.indexOfChild(group.findViewById(checkedId));
            saveAndApply();
        });

        mSwDialog.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.dialog = isChecked;
            saveAndApply();
            updateEnabledState();
        });

        mSwBass.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.bass = isChecked;
            saveAndApply();
        });

        mSwSurround.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.surround = isChecked;
            saveAndApply();
        });

        mSwLeveler.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.leveler = isChecked;
            saveAndApply();
        });

        mSwGeq.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mUpdatingUi) {
                return;
            }
            mState.geq = isChecked;
            saveAndApply();
            updateEnabledState();
        });

        mSbDialogAmount.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                mTvDialogAmount.setText(String.format(Locale.US, "%d", progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (mUpdatingUi) {
                    return;
                }
                mState.dialogAmount = seekBar.getProgress();
                saveAndApply();
            }
        });

        Button reset = findViewById(R.id.btn_reset);
        reset.setOnClickListener(v -> {
            DolbyState fresh = new DolbyState();
            fresh.initialized = true;
            mState = fresh;
            mState.save(this);
            updateUiFromState();
            saveAndApply();
        });
    }

    /* ------------------------------------------------------------------ */

    private void syncFromEngine() {
        int profile = mController.getProfile();
        if (profile >= 0 && profile < DolbyState.PROFILE_COUNT) {
            mState.profile = profile;
        }
        mState.master = mController.getMasterEnabled();
        mState.dialog = mController.getDialogEnhancerEnabled(mState.profile);
        mState.dialogAmount = clamp(mController.getDialogEnhancerAmount(mState.profile), 0, 16);
        mState.bass = mController.getBassEnhancer(mState.profile);
        mState.surround = mController.getSurroundVirtualizer(mState.profile);
        mState.leveler = mController.getVolumeLeveler(mState.profile);
        mState.geq = mController.getGraphicEqEnabled(mState.profile);
        int[] bands = mController.getGraphicEqBands(mState.profile);
        if (bands != null && bands.length == DolbyState.BAND_COUNT) {
            System.arraycopy(bands, 0, mState.geqBands, 0, DolbyState.BAND_COUNT);
        }
        mState.initialized = true;
        mState.save(this);
    }

    private void saveAndApply() {
        mState.save(this);
        mEngineOk = DolbyEngine.get(this).apply(mState);
    }

    private void updateUiFromState() {
        mUpdatingUi = true;
        mSwMaster.setChecked(mState.master);
        mSwDialog.setChecked(mState.dialog);
        mSwBass.setChecked(mState.bass);
        mSwSurround.setChecked(mState.surround);
        mSwLeveler.setChecked(mState.leveler);
        mSwGeq.setChecked(mState.geq);
        ((RadioGroup) findViewById(R.id.rg_profile)).check(
                mRgProfile.getChildAt(mState.profile).getId());
        mSbDialogAmount.setProgress(mState.dialogAmount);
        mTvDialogAmount.setText(String.format(Locale.US, "%d", mState.dialogAmount));
        mSpGeqPreset.setSelection(mState.geqPreset);
        refreshBandBars();
        mUpdatingUi = false;
        updateEnabledState();
    }

    private void refreshBandBars() {
        for (int i = 0; i < DolbyState.BAND_COUNT; i++) {
            mBandBars[i].setProgress(mState.geqBands[i] + GEQ_RANGE);
            mBandValues[i].setText(dbLabel(mState.geqBands[i]));
        }
    }

    private void updateEnabledState() {
        boolean on = mEngineOk && mState.master;
        mSwMaster.setEnabled(mEngineOk);
        mSwDialog.setEnabled(on);
        mSwBass.setEnabled(on);
        mSwSurround.setEnabled(on);
        mSwLeveler.setEnabled(on);
        mSwGeq.setEnabled(on);
        mSbDialogAmount.setEnabled(on && mState.dialog);
        mSpGeqPreset.setEnabled(on && mState.geq);
        for (int i = 0; i < DolbyState.BAND_COUNT; i++) {
            mBandBars[i].setEnabled(on && mState.geq);
            mBandValues[i].setAlpha(on && mState.geq ? 1f : 0.4f);
        }
        findViewById(R.id.btn_reset).setEnabled(mEngineOk);
    }

    /* ------------------------------------------------------------------ */

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private static String freqLabel(int f) {
        if (f >= 1000) {
            return String.format(Locale.US, "%.1fk", f / 1000f);
        }
        return f + "Hz";
    }

    private static String dbLabel(int raw) {
        return String.format(Locale.US, "%+.1f dB", raw / 16f);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
