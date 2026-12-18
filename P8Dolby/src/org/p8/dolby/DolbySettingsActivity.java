package org.p8.dolby;

import android.content.res.Configuration;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.slider.Slider;
import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.google.android.material.textfield.TextInputLayout;

import java.util.Locale;

/**
 * Single-screen Material 3 control panel matching LineageOS Settings. The DAP effect is owned by
 * the persistent {@link DolbyEngine} so Dolby processing stays active after this activity closes.
 */
public class DolbySettingsActivity extends AppCompatActivity {
    private static final float GEQ_STEP_DB = 1f / 16f;
    private static final float GEQ_MAX_DB = 12f;

    private DolbyController mController;
    private DolbyState mState;
    private boolean mEngineOk;
    private boolean mUpdatingUi;

    private MaterialSwitch mSwMaster;
    private MaterialSwitch mSwDialog;
    private MaterialSwitch mSwBass;
    private MaterialSwitch mSwSurround;
    private MaterialSwitch mSwLeveler;
    private MaterialSwitch mSwGeq;
    private RadioGroup mRgProfile;
    private Slider mSbDialogAmount;
    private MaterialAutoCompleteTextView mSpGeqPreset;
    private TextInputLayout mGeqPresetLayout;
    private TextView mTvDialogAmount;
    private TextView mTvStatus;
    private final Slider[] mBandBars = new Slider[DolbyState.BAND_COUNT];
    private final TextView[] mBandValues = new TextView[DolbyState.BAND_COUNT];

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        mState = DolbyState.load(this);
        setContentView(R.layout.activity_dolby);
        setupSystemBars();

        final MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationContentDescription(R.string.back);
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());

        mSwMaster = findViewById(R.id.sw_master);
        mSwDialog = findViewById(R.id.sw_dialog);
        mSwBass = findViewById(R.id.sw_bass);
        mSwSurround = findViewById(R.id.sw_surround);
        mSwLeveler = findViewById(R.id.sw_leveler);
        mSwGeq = findViewById(R.id.sw_geq);
        mRgProfile = findViewById(R.id.rg_profile);
        mSbDialogAmount = findViewById(R.id.sb_dialog_amount);
        mSpGeqPreset = findViewById(R.id.sp_geq_preset);
        mGeqPresetLayout = findViewById(R.id.geq_preset_layout);
        mTvDialogAmount = findViewById(R.id.tv_dialog_amount);
        mTvStatus = findViewById(R.id.tv_status);

        mSbDialogAmount.setValueFrom(0f);
        mSbDialogAmount.setValueTo(16f);
        mSbDialogAmount.setStepSize(1f);
        mSbDialogAmount.setValue(6f);

        buildBandRows();
        setupPresetDropdown();
        setupListeners();
        setupRowClicks();
        updateUiFromState();
    }

    private void setupSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        final View root = findViewById(R.id.root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            final Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        final boolean night = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        final WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null) {
            controller.setAppearanceLightStatusBars(!night);
            controller.setAppearanceLightNavigationBars(!night);
        }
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

            Slider bar = new Slider(this);
            bar.setValueFrom(-GEQ_MAX_DB);
            bar.setValueTo(GEQ_MAX_DB);
            bar.setStepSize(GEQ_STEP_DB);
            bar.setValue(0f);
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

            bar.addOnChangeListener((slider, sliderValue, fromUser) ->
                    mBandValues[band].setText(dbLabel(Math.round(sliderValue * 16f))));
            bar.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
                @Override
                public void onStartTrackingTouch(@NonNull Slider slider) {
                }

                @Override
                public void onStopTrackingTouch(@NonNull Slider slider) {
                    if (mUpdatingUi) {
                        return;
                    }
                    mState.geqBands[band] = Math.round(slider.getValue() * 16f);
                    mState.geqPreset = DolbyState.GEQ_PRESET_NAMES.length - 1;
                    mState.geq = true;
                    mUpdatingUi = true;
                    mSpGeqPreset.setText(
                            DolbyState.GEQ_PRESET_NAMES[mState.geqPreset], false);
                    mSwGeq.setChecked(true);
                    mUpdatingUi = false;
                    saveAndApply();
                }
            });
        }
    }

    private void setupPresetDropdown() {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1, DolbyState.GEQ_PRESET_NAMES);
        mSpGeqPreset.setAdapter(adapter);
        mSpGeqPreset.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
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

        mSbDialogAmount.addOnChangeListener((slider, value, fromUser) ->
                mTvDialogAmount.setText(String.format(Locale.US, "%d", Math.round(value))));
        mSbDialogAmount.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(@NonNull Slider slider) {
            }

            @Override
            public void onStopTrackingTouch(@NonNull Slider slider) {
                if (mUpdatingUi) {
                    return;
                }
                mState.dialogAmount = Math.round(slider.getValue());
                saveAndApply();
            }
        });

        View reset = findViewById(R.id.btn_reset);
        reset.setOnClickListener(v -> {
            DolbyState fresh = new DolbyState();
            fresh.initialized = true;
            mState = fresh;
            mState.save(this);
            updateUiFromState();
            saveAndApply();
        });
    }

    private void setupRowClicks() {
        bindRow(R.id.row_master, mSwMaster);
        bindRow(R.id.row_dialog, mSwDialog);
        bindRow(R.id.row_bass, mSwBass);
        bindRow(R.id.row_surround, mSwSurround);
        bindRow(R.id.row_leveler, mSwLeveler);
        bindRow(R.id.row_geq, mSwGeq);
    }

    private void bindRow(int rowId, MaterialSwitch sw) {
        final View row = findViewById(rowId);
        row.setOnClickListener(v -> {
            if (sw.isEnabled()) {
                sw.toggle();
            }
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
        mSbDialogAmount.setValue(mState.dialogAmount);
        mTvDialogAmount.setText(String.format(Locale.US, "%d", mState.dialogAmount));
        mSpGeqPreset.setText(DolbyState.GEQ_PRESET_NAMES[mState.geqPreset], false);
        refreshBandBars();
        mUpdatingUi = false;
        updateEnabledState();
    }

    private void refreshBandBars() {
        for (int i = 0; i < DolbyState.BAND_COUNT; i++) {
            mBandBars[i].setValue(mState.geqBands[i] / 16f);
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
        mGeqPresetLayout.setEnabled(on && mState.geq);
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
