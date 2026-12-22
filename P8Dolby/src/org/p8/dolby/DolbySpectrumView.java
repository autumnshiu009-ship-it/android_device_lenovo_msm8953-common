package org.p8.dolby;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Locale;

/**
 * Material 3 real-time 20-band audio spectrum analyzer & interactive EQ curve canvas.
 *
 * <p>Maps Visualizer FFT bins onto Dolby's exact 20 center frequencies (47 Hz .. 19.6 kHz)
 * with smooth attack/release bars, falling peak-hold caps, an overlaid cubic Bezier EQ/IEQ
 * curve, and direct finger-drag sculpting across all 20 bands (inspired by stock Ds2UI).
 */
public class DolbySpectrumView extends View {
    public static final int BAND_COUNT = DolbyState.BAND_COUNT;
    private static final float MAX_DB = 12f;
    private static final float STEP_DB = 1f / 16f;
    private static final int MAX_RAW_GAIN = 192; /* +12.0 dB in 1/16 dB */

    public interface OnBandsChangedListener {
        void onBandDragging(int[] bands);
        void onBandsCommitted(int[] bands);
    }

    private final float[] mLevels = new float[BAND_COUNT];
    private final float[] mPeaks = new float[BAND_COUNT];
    private final float[] mPeakVel = new float[BAND_COUNT];
    private final int[] mGeqBands = new int[BAND_COUNT];
    private final int[] mIeqBands = new int[BAND_COUNT];

    private boolean mMasterEnabled = true;
    private boolean mGeqEnabled;
    private boolean mIeqActive;
    private boolean mAudioActive;
    private int mDragBand = -1;
    private int mLastDragBand = -1;

    @Nullable
    private OnBandsChangedListener mListener;

    private final Paint mGridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mZeroLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mPeakPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mCurveFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mCurveStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mIeqStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mNodePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mNodeRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mPillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mPillTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path mCurvePath = new Path();
    private final Path mCurveFillPath = new Path();
    private final Path mIeqPath = new Path();
    private final RectF mBarRect = new RectF();
    private final RectF mPillRect = new RectF();

    private int mColorPrimary;
    private int mColorTertiary;
    private int mColorOnSurface;
    private int mColorOnSurfaceVariant;
    private int mColorOutlineVariant;
    private int mColorSurfaceContainer;
    private int mColorOnPrimary;

    private float mDensity;
    private float mPlotLeft;
    private float mPlotTop;
    private float mPlotRight;
    private float mPlotBottom;

    private static final int[] AXIS_INDICES = {0, 2, 7, 12, 16, 19};
    private static final String[] AXIS_LABELS = {"47", "234", "1k", "3.7k", "9k", "19k"};

    public DolbySpectrumView(Context context) {
        this(context, null);
    }

    public DolbySpectrumView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public DolbySpectrumView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        mDensity = getResources().getDisplayMetrics().density;

        mColorPrimary = resolveThemeColor(context, com.google.android.material.R.attr.colorPrimary, 0xFF1A73E8);
        mColorTertiary = resolveThemeColor(context, com.google.android.material.R.attr.colorTertiary, 0xFF00ACC1);
        mColorOnSurface = resolveThemeColor(context, com.google.android.material.R.attr.colorOnSurface, 0xFF1F1F1F);
        mColorOnSurfaceVariant = resolveThemeColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF5F6368);
        mColorOutlineVariant = resolveThemeColor(context, com.google.android.material.R.attr.colorOutlineVariant, 0x33888888);
        mColorSurfaceContainer = resolveThemeColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFFF1F3F4);
        mColorOnPrimary = resolveThemeColor(context, com.google.android.material.R.attr.colorOnPrimary, 0xFFFFFFFF);

        mGridPaint.setStyle(Paint.Style.STROKE);
        mGridPaint.setStrokeWidth(1f * mDensity);
        mGridPaint.setColor(withAlpha(mColorOutlineVariant, 110));

        mZeroLinePaint.setStyle(Paint.Style.STROKE);
        mZeroLinePaint.setStrokeWidth(1.25f * mDensity);
        mZeroLinePaint.setColor(withAlpha(mColorOnSurfaceVariant, 95));
        mZeroLinePaint.setPathEffect(new DashPathEffect(new float[]{5f * mDensity, 4f * mDensity}, 0));

        mLabelPaint.setTextSize(10f * mDensity);
        mLabelPaint.setColor(withAlpha(mColorOnSurfaceVariant, 185));
        mLabelPaint.setTextAlign(Paint.Align.CENTER);

        mBarPaint.setStyle(Paint.Style.FILL);
        mPeakPaint.setStyle(Paint.Style.FILL);
        mPeakPaint.setColor(mColorTertiary);

        mCurveFillPaint.setStyle(Paint.Style.FILL);

        mCurveStrokePaint.setStyle(Paint.Style.STROKE);
        mCurveStrokePaint.setStrokeWidth(2.5f * mDensity);
        mCurveStrokePaint.setStrokeCap(Paint.Cap.ROUND);
        mCurveStrokePaint.setStrokeJoin(Paint.Join.ROUND);
        mCurveStrokePaint.setColor(mColorPrimary);

        mIeqStrokePaint.setStyle(Paint.Style.STROKE);
        mIeqStrokePaint.setStrokeWidth(1.8f * mDensity);
        mIeqStrokePaint.setStrokeCap(Paint.Cap.ROUND);
        mIeqStrokePaint.setColor(withAlpha(mColorTertiary, 170));
        mIeqStrokePaint.setPathEffect(new DashPathEffect(new float[]{6f * mDensity, 5f * mDensity}, 0));

        mNodePaint.setStyle(Paint.Style.FILL);
        mNodePaint.setColor(mColorPrimary);

        mNodeRingPaint.setStyle(Paint.Style.FILL);
        mNodeRingPaint.setColor(mColorSurfaceContainer);

        mPillBgPaint.setStyle(Paint.Style.FILL);
        mPillBgPaint.setColor(mColorPrimary);

        mPillTextPaint.setTextSize(11f * mDensity);
        mPillTextPaint.setColor(mColorOnPrimary);
        mPillTextPaint.setTextAlign(Paint.Align.CENTER);
        mPillTextPaint.setFakeBoldText(true);
    }

    public void setOnBandsChangedListener(@Nullable OnBandsChangedListener listener) {
        mListener = listener;
    }

    public void setDolbyState(boolean masterEnabled, boolean geqEnabled, int[] geqBands,
                              int ieqPreset) {
        mMasterEnabled = masterEnabled;
        mGeqEnabled = geqEnabled;
        if (geqBands != null && geqBands.length == BAND_COUNT) {
            System.arraycopy(geqBands, 0, mGeqBands, 0, BAND_COUNT);
        }
        mIeqActive = ieqPreset > 0 && ieqPreset < DolbyState.IEQ_PREVIEW_BANDS.length;
        if (mIeqActive) {
            System.arraycopy(DolbyState.IEQ_PREVIEW_BANDS[ieqPreset], 0, mIeqBands, 0, BAND_COUNT);
        } else {
            Arrays.fill(mIeqBands, 0);
        }
        invalidate();
    }

    /**
     * Feeds raw Visualizer FFT bytes and maps them logarithmically onto Dolby's
     * 20 center frequencies (47 Hz .. 19.6 kHz). Returns true if live audio energy is present.
     */
    public boolean updateFft(byte[] fft, int samplingRateMhz) {
        if (fft == null || fft.length < 4) {
            decaySpectrum();
            return false;
        }
        final int n = fft.length;
        final int binCount = n / 2;
        final float sampleRateHz = samplingRateMhz > 0 ? samplingRateMhz / 1000f : 48000f;
        final float binHz = sampleRateHz / n;

        boolean hasSignal = false;
        for (int b = 0; b < BAND_COUNT; b++) {
            float fc = DolbyState.BAND_FREQS[b];
            float fLo = (b == 0) ? 24f : (float) Math.sqrt(DolbyState.BAND_FREQS[b - 1] * fc);
            float fHi = (b == BAND_COUNT - 1)
                    ? Math.min(sampleRateHz * 0.48f, 22000f)
                    : (float) Math.sqrt(fc * DolbyState.BAND_FREQS[b + 1]);

            int k0 = Math.max(1, Math.min(binCount - 1, (int) Math.floor(fLo / binHz)));
            int k1 = Math.max(k0, Math.min(binCount - 1, (int) Math.ceil(fHi / binHz)));

            float maxMag = 0f;
            float sumSq = 0f;
            int cnt = 0;
            for (int k = k0; k <= k1; k++) {
                float re = fft[2 * k];
                float im = (2 * k + 1 < n) ? fft[2 * k + 1] : 0f;
                float mag = (float) Math.hypot(re, im);
                if (mag > maxMag) {
                    maxMag = mag;
                }
                sumSq += mag * mag;
                cnt++;
            }
            float rms = cnt > 0 ? (float) Math.sqrt(sumSq / cnt) : 0f;
            float blended = 0.65f * maxMag + 0.35f * rms;

            // Gentle pink-noise tilt compensation so treble bands visually match bass energy
            float tilt = 1.0f + (b / (float) (BAND_COUNT - 1)) * 0.85f;
            float magComp = blended * tilt;

            float norm;
            if (magComp < 0.8f) {
                norm = 0f;
            } else {
                // Map ~0.8..130 into 0..1 logarithmically
                float db = (float) (20.0 * Math.log10(magComp + 1.0));
                norm = clamp((db - 4f) / 38f, 0f, 1f);
            }
            if (norm > 0.03f) {
                hasSignal = true;
            }

            // Smooth attack / release
            float cur = mLevels[b];
            if (norm > cur) {
                mLevels[b] = cur + (norm - cur) * 0.58f;
            } else {
                mLevels[b] = cur + (norm - cur) * 0.16f;
                if (mLevels[b] < 0.004f) {
                    mLevels[b] = 0f;
                }
            }

            // Peak hold with gentle gravity falloff
            if (mLevels[b] >= mPeaks[b]) {
                mPeaks[b] = mLevels[b];
                mPeakVel[b] = 0f;
            } else {
                mPeakVel[b] += 0.0022f;
                mPeaks[b] = Math.max(mLevels[b], mPeaks[b] - mPeakVel[b]);
            }
        }
        mAudioActive = hasSignal;
        invalidate();
        return hasSignal;
    }

    public void decaySpectrum() {
        boolean any = false;
        for (int b = 0; b < BAND_COUNT; b++) {
            mLevels[b] *= 0.82f;
            if (mLevels[b] < 0.004f) {
                mLevels[b] = 0f;
            } else {
                any = true;
            }
            mPeaks[b] = Math.max(0f, mPeaks[b] - 0.025f);
            if (mPeaks[b] > 0.004f) {
                any = true;
            }
        }
        mAudioActive = false;
        if (any) {
            invalidate();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        mPlotLeft = 32f * mDensity;
        mPlotTop = 26f * mDensity;
        mPlotRight = w - 14f * mDensity;
        mPlotBottom = h - 24f * mDensity;
        updateShaders();
    }

    private void updateShaders() {
        if (mPlotBottom <= mPlotTop) {
            return;
        }
        mBarPaint.setShader(new LinearGradient(
                0, mPlotBottom, 0, mPlotTop,
                new int[]{
                        withAlpha(mColorPrimary, 75),
                        withAlpha(mColorPrimary, 175),
                        withAlpha(mColorTertiary, 235)
                },
                new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP));

        mCurveFillPaint.setShader(new LinearGradient(
                0, mPlotTop, 0, mPlotBottom,
                new int[]{
                        withAlpha(mColorPrimary, 64),
                        withAlpha(mColorPrimary, 10)
                },
                null,
                Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (mPlotRight <= mPlotLeft || mPlotBottom <= mPlotTop) {
            return;
        }

        final float plotW = mPlotRight - mPlotLeft;
        final float plotH = mPlotBottom - mPlotTop;
        final float midY = mPlotTop + plotH * 0.5f;

        // 1. Horizontal dB gridlines (+12, +6, 0, -6, -12 dB)
        mLabelPaint.setTextAlign(Paint.Align.RIGHT);
        for (int i = 0; i <= 4; i++) {
            float frac = i / 4f;
            float y = mPlotTop + plotH * frac;
            if (i == 2) {
                canvas.drawLine(mPlotLeft, y, mPlotRight, y, mZeroLinePaint);
            } else {
                canvas.drawLine(mPlotLeft, y, mPlotRight, y, mGridPaint);
            }
            if (i == 0 || i == 2 || i == 4) {
                String lbl = (i == 0) ? "+12" : (i == 2 ? "0" : "-12");
                canvas.drawText(lbl, mPlotLeft - 6f * mDensity, y + 3.5f * mDensity, mLabelPaint);
            }
        }

        // 2. Frequency X-axis ticks
        mLabelPaint.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < AXIS_INDICES.length; i++) {
            float x = bandCenterX(AXIS_INDICES[i]);
            canvas.drawText(AXIS_LABELS[i], x, mPlotBottom + 15f * mDensity, mLabelPaint);
        }

        // 3. Live 20-band spectrum bars + peak caps
        final float slotW = plotW / BAND_COUNT;
        final float barW = Math.max(3f * mDensity, slotW * 0.58f);
        final float barRadius = barW * 0.45f;
        final int barAlpha = mMasterEnabled ? 255 : 90;
        mBarPaint.setAlpha(barAlpha);
        mPeakPaint.setAlpha(mMasterEnabled ? 235 : 80);

        for (int b = 0; b < BAND_COUNT; b++) {
            float cx = bandCenterX(b);
            float level = mLevels[b];
            float barH = Math.max(2.5f * mDensity, level * plotH * 0.94f);
            float top = mPlotBottom - barH;

            mBarRect.set(cx - barW * 0.5f, top, cx + barW * 0.5f, mPlotBottom);
            canvas.drawRoundRect(mBarRect, barRadius, barRadius, mBarPaint);

            if (mPeaks[b] > 0.02f) {
                float py = mPlotBottom - mPeaks[b] * plotH * 0.94f;
                float capH = 2.6f * mDensity;
                mBarRect.set(cx - barW * 0.5f, py - capH, cx + barW * 0.5f, py);
                canvas.drawRoundRect(mBarRect, capH * 0.5f, capH * 0.5f, mPeakPaint);
            }
        }

        // 4. Translucent dashed IEQ response curve preview (when IEQ active)
        if (mMasterEnabled && mIeqActive) {
            buildSmoothCurve(mIeqPath, null, mIeqBands, midY, plotH);
            mIeqStrokePaint.setAlpha(mGeqEnabled ? 95 : 195);
            canvas.drawPath(mIeqPath, mIeqStrokePaint);
        }

        // 5. Graphic EQ interactive spline curve
        if (mGeqEnabled || mDragBand >= 0) {
            buildSmoothCurve(mCurvePath, mCurveFillPath, mGeqBands, midY, plotH);
            mCurveFillPaint.setAlpha(mMasterEnabled ? 255 : 80);
            mCurveStrokePaint.setAlpha(mMasterEnabled ? 255 : 110);
            canvas.drawPath(mCurveFillPath, mCurveFillPaint);
            canvas.drawPath(mCurvePath, mCurveStrokePaint);

            float dotR = 3.2f * mDensity;
            float activeR = 6.2f * mDensity;
            mNodePaint.setAlpha(mMasterEnabled ? 255 : 120);
            for (int b = 0; b < BAND_COUNT; b++) {
                float cx = bandCenterX(b);
                float cy = gainToY(mGeqBands[b], midY, plotH);
                if (b == mDragBand) {
                    canvas.drawCircle(cx, cy, activeR + 2.5f * mDensity, mNodeRingPaint);
                    canvas.drawCircle(cx, cy, activeR, mNodePaint);
                } else {
                    canvas.drawCircle(cx, cy, dotR, mNodePaint);
                }
            }
        }

        // 6. Floating readout pill while dragging a band
        if (mDragBand >= 0 && mDragBand < BAND_COUNT) {
            float db = mGeqBands[mDragBand] * STEP_DB;
            int hz = DolbyState.BAND_FREQS[mDragBand];
            String freqText = hz >= 1000
                    ? String.format(Locale.US, "%.1fkHz", hz / 1000f)
                    : hz + "Hz";
            String label = String.format(Locale.US, "%s  %+.1fdB", freqText, db);
            float textW = mPillTextPaint.measureText(label);
            float pillW = textW + 18f * mDensity;
            float pillH = 22f * mDensity;
            float cx = clamp(bandCenterX(mDragBand), mPlotLeft + pillW * 0.5f,
                    mPlotRight - pillW * 0.5f);
            float cy = Math.max(pillH * 0.5f + 2f * mDensity,
                    gainToY(mGeqBands[mDragBand], midY, plotH) - 22f * mDensity);
            mPillRect.set(cx - pillW * 0.5f, cy - pillH * 0.5f,
                    cx + pillW * 0.5f, cy + pillH * 0.5f);
            canvas.drawRoundRect(mPillRect, pillH * 0.5f, pillH * 0.5f, mPillBgPaint);
            canvas.drawText(label, cx, cy + 4f * mDensity, mPillTextPaint);
        }
    }

    private void buildSmoothCurve(Path strokePath, @Nullable Path fillPath, int[] bands,
                                  float midY, float plotH) {
        strokePath.reset();
        if (fillPath != null) {
            fillPath.reset();
        }
        float x0 = bandCenterX(0);
        float y0 = gainToY(bands[0], midY, plotH);
        strokePath.moveTo(x0, y0);
        if (fillPath != null) {
            fillPath.moveTo(x0, midY);
            fillPath.lineTo(x0, y0);
        }
        for (int b = 0; b < BAND_COUNT - 1; b++) {
            float x1 = bandCenterX(b);
            float y1 = gainToY(bands[b], midY, plotH);
            float x2 = bandCenterX(b + 1);
            float y2 = gainToY(bands[b + 1], midY, plotH);
            float cx = (x1 + x2) * 0.5f;
            strokePath.cubicTo(cx, y1, cx, y2, x2, y2);
            if (fillPath != null) {
                fillPath.cubicTo(cx, y1, cx, y2, x2, y2);
            }
        }
        if (fillPath != null) {
            fillPath.lineTo(bandCenterX(BAND_COUNT - 1), midY);
            fillPath.close();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!mMasterEnabled || mPlotRight <= mPlotLeft || mPlotBottom <= mPlotTop) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                mLastDragBand = -1;
                applyTouch(event.getX(), event.getY());
                return true;
            case MotionEvent.ACTION_MOVE:
                applyTouch(event.getX(), event.getY());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                mDragBand = -1;
                mLastDragBand = -1;
                invalidate();
                if (mListener != null) {
                    mListener.onBandsCommitted(mGeqBands.clone());
                }
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private void applyTouch(float x, float y) {
        float fracX = clamp((x - mPlotLeft) / (mPlotRight - mPlotLeft), 0f, 1f);
        int band = Math.max(0, Math.min(BAND_COUNT - 1, Math.round(fracX * (BAND_COUNT - 1))));
        float fracY = clamp((y - mPlotTop) / (mPlotBottom - mPlotTop), 0f, 1f);
        float db = (0.5f - fracY) * (2f * MAX_DB);
        // Snap to 0.5 dB (8/16 dB) steps for crisp control
        int raw = Math.round(db * 2f) * 8;
        raw = Math.max(-MAX_RAW_GAIN, Math.min(MAX_RAW_GAIN, raw));

        if (mLastDragBand >= 0 && Math.abs(band - mLastDragBand) > 1) {
            int start = mLastDragBand;
            int startVal = mGeqBands[start];
            int step = band > start ? 1 : -1;
            int dist = Math.abs(band - start);
            for (int i = start + step; i != band; i += step) {
                float t = Math.abs(i - start) / (float) dist;
                mGeqBands[i] = Math.round(startVal + (raw - startVal) * t);
            }
        }
        mGeqBands[band] = raw;
        mDragBand = band;
        mLastDragBand = band;
        mGeqEnabled = true;
        invalidate();

        if (mListener != null) {
            mListener.onBandDragging(mGeqBands.clone());
        }
    }

    private float bandCenterX(int band) {
        float slotW = (mPlotRight - mPlotLeft) / BAND_COUNT;
        return mPlotLeft + slotW * (band + 0.5f);
    }

    private float gainToY(int rawGain, float midY, float plotH) {
        float db = rawGain * STEP_DB;
        float norm = clamp(db / MAX_DB, -1f, 1f);
        return midY - norm * (plotH * 0.48f);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static int resolveThemeColor(Context ctx, int attr, int fallback) {
        TypedValue tv = new TypedValue();
        if (ctx.getTheme().resolveAttribute(attr, tv, true)) {
            if (tv.resourceId != 0) {
                return ctx.getColor(tv.resourceId);
            }
            return tv.data;
        }
        TypedArray ta = ctx.obtainStyledAttributes(new int[]{attr});
        int color = ta.getColor(0, fallback);
        ta.recycle();
        return color;
    }
}
