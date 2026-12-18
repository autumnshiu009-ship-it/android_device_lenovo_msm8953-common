package org.p8.display;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebView;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Framework-only management UI for Lenovo P8 display performance controls: the 90 Hz refresh
 * rate allowlist and the three-level render resolution overrides.
 *
 * Both settings live in Settings.Secure. The activity is intentionally non-persistent and owns
 * no background service.
 */
public class DisplayControlActivity extends AppCompatActivity {
    private static final String TAG = "P8DisplayControl";
    private static final String EXTRA_PACKAGE_NAME = "package_name";
    private static final String KEY_HIGH_REFRESH_ALLOWLIST = "p8_high_refresh_allowlist";
    private static final String KEY_RENDER_SCALE_OVERRIDES = "p8_render_scale_overrides";

    private static final int SCALE_DEFAULT = 80;
    private static final int SCALE_FAST = 70;
    private static final int SCALE_NATIVE = 100;

    private static final float LOW_REFRESH_RATE = 60f;
    private static final float REFRESH_RATE_TOLERANCE = 0.5f;
    private static final int REFRESH_MODE_HIGH_OFF = 0;
    private static final int REFRESH_MODE_LOCKED_90 = 1;
    private static final int REFRESH_MODE_DYNAMIC = 2;

    private static final Set<String> HARD_EXEMPT_PACKAGES = new HashSet<>();
    static {
        Collections.addAll(HARD_EXEMPT_PACKAGES,
                "com.android.systemui",
                "com.android.settings",
                "com.android.permissioncontroller",
                "com.android.packageinstaller",
                "com.google.android.packageinstaller",
                "org.lineageos.aperture",
                "com.android.camera2");
    }

    private static final String[] COMMON_WEBVIEW_PACKAGES = {
            "com.android.webview",
            "com.google.android.webview",
    };

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final Set<String> mHighRefreshAllowlist = new HashSet<>();
    private final LinkedHashMap<String, Integer> mRenderScaleOverrides = new LinkedHashMap<>();

    private PackageManager mPackageManager;
    private ActivityManager mActivityManager;
    private View mHeaderContainer;
    private TextInputEditText mSearchInput;
    private MaterialCheckBox mShowSystemApps;
    private RecyclerView mRecyclerView;
    private View mStateContainer;
    private ProgressBar mLoadingProgress;
    private TextView mEmptyView;
    private TextView mRefreshModeBanner;
    private AppAdapter mAdapter;
    private ContentObserver mRefreshSettingsObserver;
    private int mRefreshMode = REFRESH_MODE_DYNAMIC;

    private List<AppItem> mAllApps = new ArrayList<>();
    private String mSinglePackage;
    private boolean mShowSystemAppsChecked;
    private boolean mLoaded;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_display_control);
        setupSystemBars();

        mPackageManager = getPackageManager();
        mActivityManager = getSystemService(ActivityManager.class);

        final MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationContentDescription(R.string.back);
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());

        mHeaderContainer = findViewById(R.id.header_container);
        mSearchInput = findViewById(R.id.search_input);
        mShowSystemApps = findViewById(R.id.show_system_apps);
        mRecyclerView = findViewById(R.id.app_list);
        mStateContainer = findViewById(R.id.state_container);
        mLoadingProgress = findViewById(R.id.loading_progress);
        mEmptyView = findViewById(R.id.empty_view);
        mRefreshModeBanner = findViewById(R.id.refresh_mode_banner);
        mRefreshMode = readGlobalRefreshMode();
        mRefreshModeBanner.setText(getRefreshModeBannerRes(mRefreshMode));

        mRecyclerView.setLayoutManager(new LinearLayoutManager(this));
        mAdapter = new AppAdapter();
        mRecyclerView.setAdapter(mAdapter);

        mShowSystemAppsChecked = mShowSystemApps.isChecked();
        mShowSystemApps.setOnCheckedChangeListener((buttonView, isChecked) -> {
            mShowSystemAppsChecked = isChecked;
            applyFilter();
        });

        if (getIntent() != null) {
            mSinglePackage = getIntent().getStringExtra(EXTRA_PACKAGE_NAME);
        }
        if (isSingleMode()) {
            mHeaderContainer.setVisibility(View.GONE);
        } else {
            mSearchInput.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    applyFilter();
                }

                @Override
                public void afterTextChanged(Editable s) {
                }
            });
        }

        showLoadingState();
        loadAppsAndState();
    }

    @Override
    protected void onStart() {
        super.onStart();
        updateRefreshModeUi();
        if (mRefreshSettingsObserver == null) {
            mRefreshSettingsObserver = new ContentObserver(mMainHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    updateRefreshModeUi();
                }

                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    updateRefreshModeUi();
                }
            };
            final ContentResolver resolver = getContentResolver();
            resolver.registerContentObserver(
                    Settings.System.getUriFor(Settings.System.PEAK_REFRESH_RATE),
                    false, mRefreshSettingsObserver);
            resolver.registerContentObserver(
                    Settings.System.getUriFor(Settings.System.MIN_REFRESH_RATE),
                    false, mRefreshSettingsObserver);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (mRefreshSettingsObserver != null) {
            getContentResolver().unregisterContentObserver(mRefreshSettingsObserver);
            mRefreshSettingsObserver = null;
        }
    }

    @Override
    protected void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private int readGlobalRefreshMode() {
        final ContentResolver resolver = getContentResolver();
        final float peak = Settings.System.getFloatForUser(resolver,
                Settings.System.PEAK_REFRESH_RATE, -1f, UserHandle.USER_SYSTEM);
        final float min = Settings.System.getFloatForUser(resolver,
                Settings.System.MIN_REFRESH_RATE, 0f, UserHandle.USER_SYSTEM);
        final boolean highRefreshEnabled = peak <= 0f || Float.isInfinite(peak)
                || peak > LOW_REFRESH_RATE + REFRESH_RATE_TOLERANCE;
        if (!highRefreshEnabled) {
            return REFRESH_MODE_HIGH_OFF;
        }
        if (min > LOW_REFRESH_RATE + REFRESH_RATE_TOLERANCE) {
            return REFRESH_MODE_LOCKED_90;
        }
        return REFRESH_MODE_DYNAMIC;
    }

    private static int getRefreshModeBannerRes(int mode) {
        if (mode == REFRESH_MODE_HIGH_OFF) {
            return R.string.refresh_mode_banner_high_off;
        }
        if (mode == REFRESH_MODE_LOCKED_90) {
            return R.string.refresh_mode_banner_locked_90;
        }
        return R.string.refresh_mode_banner_dynamic;
    }

    private void updateRefreshModeUi() {
        final int mode = readGlobalRefreshMode();
        final boolean changed = mode != mRefreshMode;
        mRefreshMode = mode;
        mRefreshModeBanner.setText(getRefreshModeBannerRes(mode));
        if (changed && mAdapter != null) {
            mAdapter.notifyDataSetChanged();
        }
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

    private boolean isSingleMode() {
        return !TextUtils.isEmpty(mSinglePackage);
    }

    private void showLoadingState() {
        mStateContainer.setVisibility(View.VISIBLE);
        mLoadingProgress.setVisibility(View.VISIBLE);
        mEmptyView.setVisibility(View.GONE);
        mRecyclerView.setVisibility(View.GONE);
    }

    private void showEmptyState(int textResId) {
        mStateContainer.setVisibility(View.VISIBLE);
        mLoadingProgress.setVisibility(View.GONE);
        mEmptyView.setText(textResId);
        mEmptyView.setVisibility(View.VISIBLE);
        mRecyclerView.setVisibility(View.GONE);
    }

    private void showListState() {
        mStateContainer.setVisibility(View.GONE);
        mRecyclerView.setVisibility(View.VISIBLE);
    }

    private void loadAppsAndState() {
        mExecutor.execute(() -> {
            try {
                final Set<String> highRefresh = readAllowlist(KEY_HIGH_REFRESH_ALLOWLIST);
                final LinkedHashMap<String, Integer> scaleOverrides = readRenderScaleOverrides();
                final HardExemptContext hardExemptContext = resolveHardExemptContext();
                final List<ApplicationInfo> installed = mPackageManager.getInstalledApplications(0);
                final boolean singleMode = isSingleMode();
                final List<AppItem> items = new ArrayList<>();
                for (ApplicationInfo info : installed) {
                    final String pkg = info.packageName;
                    if (singleMode && !mSinglePackage.equals(pkg)) {
                        continue;
                    }
                    final boolean thirdParty = isThirdPartyApp(info);
                    final boolean hardExempt = isHardExempt(pkg, info.uid, hardExemptContext);
                    final boolean hasLauncher = !thirdParty && !hardExempt
                            && hasLauncherEntry(pkg);
                    final boolean managed = !hardExempt && (thirdParty || hasLauncher);
                    if (!singleMode && !managed) {
                        continue;
                    }
                    final AppItem item = new AppItem();
                    item.info = info;
                    item.packageName = pkg;
                    item.uid = info.uid;
                    item.isThirdParty = thirdParty;
                    item.hardExempt = hardExempt;
                    item.managed = managed;
                    final CharSequence label = info.loadLabel(mPackageManager);
                    item.label = label != null ? label.toString() : pkg;
                    item.highRefresh = managed && highRefresh.contains(pkg);
                    if (managed) {
                        final Integer override = scaleOverrides.get(pkg);
                        item.renderScale = override != null ? override : SCALE_DEFAULT;
                    } else {
                        // Hard-exempt or unmanaged system apps always stay at native resolution.
                        item.renderScale = SCALE_NATIVE;
                    }
                    items.add(item);
                }
                final Collator collator = Collator.getInstance();
                Collections.sort(items, (a, b) -> collator.compare(a.label, b.label));

                mMainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    mHighRefreshAllowlist.clear();
                    mHighRefreshAllowlist.addAll(highRefresh);
                    mRenderScaleOverrides.clear();
                    mRenderScaleOverrides.putAll(scaleOverrides);
                    mAllApps = items;
                    mLoaded = true;
                    applyFilter();
                });
            } catch (RuntimeException e) {
                Log.e(TAG, "Failed to load apps", e);
                mMainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    mAllApps = new ArrayList<>();
                    mLoaded = true;
                    showEmptyState(isSingleMode()
                            ? R.string.single_app_missing : R.string.empty_list);
                });
            }
        });
    }

    private HardExemptContext resolveHardExemptContext() {
        final HardExemptContext context = new HardExemptContext();
        context.homePackage = resolveDefaultHomePackage();
        context.imePackage = resolveDefaultImePackage();
        context.webViewPackages.addAll(resolveWebViewPackages());
        Log.d(TAG, "Hard-exempt context: home=" + context.homePackage
                + " ime=" + context.imePackage
                + " webview=" + context.webViewPackages);
        return context;
    }

    private String resolveDefaultHomePackage() {
        try {
            final Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_HOME);
            final ResolveInfo info = mPackageManager.resolveActivity(
                    intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (info != null && info.activityInfo != null) {
                return info.activityInfo.packageName;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to resolve default home", e);
        }
        return null;
    }

    private String resolveDefaultImePackage() {
        try {
            final String raw = Settings.Secure.getStringForUser(
                    getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD,
                    UserHandle.USER_SYSTEM);
            if (!TextUtils.isEmpty(raw)) {
                final int slash = raw.indexOf('/');
                final String pkg = (slash > 0 ? raw.substring(0, slash) : raw).trim();
                if (!pkg.isEmpty()) {
                    return pkg;
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to read default IME setting", e);
        }
        try {
            final InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) {
                final List<InputMethodInfo> imes = imm.getEnabledInputMethodList();
                if (imes != null && !imes.isEmpty()) {
                    return imes.get(0).getPackageName();
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to query enabled IMEs", e);
        }
        return null;
    }

    private Set<String> resolveWebViewPackages() {
        final Set<String> result = new HashSet<>();
        try {
            final PackageInfo webViewPackage = WebView.getCurrentWebViewPackage();
            if (webViewPackage != null && !TextUtils.isEmpty(webViewPackage.packageName)) {
                result.add(webViewPackage.packageName);
            }
        } catch (RuntimeException | LinkageError e) {
            Log.w(TAG, "Failed to get current WebView package", e);
        }
        if (result.isEmpty()) {
            for (String candidate : COMMON_WEBVIEW_PACKAGES) {
                if (isPackageInstalled(candidate)) {
                    result.add(candidate);
                }
            }
        }
        return result;
    }

    private boolean isPackageInstalled(String packageName) {
        try {
            mPackageManager.getPackageInfo(packageName, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to query package " + packageName, e);
            return false;
        }
    }

    private boolean hasLauncherEntry(String packageName) {
        try {
            final Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_LAUNCHER);
            intent.setPackage(packageName);
            final List<ResolveInfo> resolved = mPackageManager.queryIntentActivities(intent, 0);
            return resolved != null && !resolved.isEmpty();
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to query launcher entry for " + packageName, e);
            return false;
        }
    }

    private static boolean isHardExempt(String packageName, int uid,
            HardExemptContext context) {
        if (uid < Process.FIRST_APPLICATION_UID) {
            return true;
        }
        if (HARD_EXEMPT_PACKAGES.contains(packageName)) {
            return true;
        }
        if (packageName.startsWith("org.p8.")) {
            return true;
        }
        if (context.homePackage != null && context.homePackage.equals(packageName)) {
            return true;
        }
        if (context.imePackage != null && context.imePackage.equals(packageName)) {
            return true;
        }
        return context.webViewPackages.contains(packageName);
    }

    private static boolean isThirdPartyApp(ApplicationInfo info) {
        if (info.uid < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        return (info.flags & (ApplicationInfo.FLAG_SYSTEM
                | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0;
    }

    private Set<String> readAllowlist(String key) {
        final String raw = Settings.Secure.getStringForUser(
                getContentResolver(), key, UserHandle.USER_SYSTEM);
        return parseAllowlist(raw);
    }

    private static Set<String> parseAllowlist(String raw) {
        final Set<String> result = new HashSet<>();
        if (TextUtils.isEmpty(raw)) {
            return result;
        }
        for (String token : raw.split(",")) {
            final String pkg = token.trim();
            if (!pkg.isEmpty()) {
                result.add(pkg);
            }
        }
        return result;
    }

    private LinkedHashMap<String, Integer> readRenderScaleOverrides() {
        final String raw = Settings.Secure.getStringForUser(
                getContentResolver(), KEY_RENDER_SCALE_OVERRIDES, UserHandle.USER_SYSTEM);
        return parseRenderScaleOverrides(raw);
    }

    private static LinkedHashMap<String, Integer> parseRenderScaleOverrides(String raw) {
        final LinkedHashMap<String, Integer> result = new LinkedHashMap<>();
        if (TextUtils.isEmpty(raw)) {
            return result;
        }
        for (String token : raw.split(",")) {
            final String entry = token.trim();
            if (entry.isEmpty()) {
                continue;
            }
            final int eq = entry.indexOf('=');
            if (eq <= 0 || eq >= entry.length() - 1) {
                continue;
            }
            final String pkg = entry.substring(0, eq).trim();
            final String levelText = entry.substring(eq + 1).trim();
            if (pkg.isEmpty()) {
                continue;
            }
            final int level;
            try {
                level = Integer.parseInt(levelText);
            } catch (NumberFormatException e) {
                continue;
            }
            if (level == SCALE_FAST || level == SCALE_NATIVE) {
                result.put(pkg, level);
            } else if (level == SCALE_DEFAULT) {
                result.remove(pkg);
            }
        }
        return result;
    }

    private static String joinRenderScaleOverrides(Map<String, Integer> overrides) {
        if (overrides.isEmpty()) {
            return "";
        }
        final List<String> entries = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : overrides.entrySet()) {
            final Integer level = entry.getValue();
            if (level == null) {
                continue;
            }
            if (level == SCALE_FAST || level == SCALE_NATIVE) {
                entries.add(entry.getKey() + "=" + level);
            }
        }
        return TextUtils.join(",", entries);
    }

    private static String joinAllowlist(Set<String> allowlist) {
        if (allowlist.isEmpty()) {
            return "";
        }
        final List<String> sorted = new ArrayList<>(allowlist);
        Collections.sort(sorted);
        return TextUtils.join(",", sorted);
    }

    private boolean updateAllowlist(Set<String> allowlist, String key,
            String packageName, boolean allow) {
        final boolean wasPresent = allowlist.contains(packageName);
        if (allow) {
            allowlist.add(packageName);
        } else {
            allowlist.remove(packageName);
        }
        final String value = joinAllowlist(allowlist);
        try {
            final boolean ok = Settings.Secure.putStringForUser(
                    getContentResolver(), key, value, UserHandle.USER_SYSTEM);
            if (!ok) {
                throw new IllegalStateException("Settings.Secure.putStringForUser returned false");
            }
            return true;
        } catch (RuntimeException e) {
            if (wasPresent) {
                allowlist.add(packageName);
            } else {
                allowlist.remove(packageName);
            }
            Log.w(TAG, "Failed to update " + key + " for " + packageName, e);
            Toast.makeText(this, R.string.update_failed, Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    private boolean updateRenderScaleOverride(String packageName, int level) {
        if (level != SCALE_DEFAULT && level != SCALE_FAST && level != SCALE_NATIVE) {
            return false;
        }
        final LinkedHashMap<String, Integer> snapshot = new LinkedHashMap<>(mRenderScaleOverrides);
        if (level == SCALE_DEFAULT) {
            mRenderScaleOverrides.remove(packageName);
        } else {
            mRenderScaleOverrides.put(packageName, level);
        }
        final String value = joinRenderScaleOverrides(mRenderScaleOverrides);
        try {
            final boolean ok = Settings.Secure.putStringForUser(
                    getContentResolver(), KEY_RENDER_SCALE_OVERRIDES, value,
                    UserHandle.USER_SYSTEM);
            if (!ok) {
                throw new IllegalStateException("Settings.Secure.putStringForUser returned false");
            }
            return true;
        } catch (RuntimeException e) {
            mRenderScaleOverrides.clear();
            mRenderScaleOverrides.putAll(snapshot);
            Log.w(TAG, "Failed to update " + KEY_RENDER_SCALE_OVERRIDES
                    + " for " + packageName, e);
            Toast.makeText(this, R.string.update_failed, Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    private String getSearchQuery() {
        if (mSearchInput == null || mSearchInput.getText() == null) {
            return "";
        }
        return mSearchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
    }

    private static boolean matchesQuery(AppItem item, String query) {
        return item.label.toLowerCase(Locale.ROOT).contains(query)
                || item.packageName.toLowerCase(Locale.ROOT).contains(query);
    }

    private void applyFilter() {
        if (isSingleMode()) {
            final List<AppItem> filtered = new ArrayList<>(mAllApps);
            mAdapter.setItems(filtered);
            if (!mLoaded) {
                return;
            }
            if (filtered.isEmpty()) {
                showEmptyState(R.string.single_app_missing);
            } else {
                showListState();
            }
            return;
        }
        final String query = getSearchQuery();
        final List<AppItem> filtered = new ArrayList<>();
        for (AppItem item : mAllApps) {
            if (!mShowSystemAppsChecked && !item.isThirdParty) {
                continue;
            }
            if (TextUtils.isEmpty(query) || matchesQuery(item, query)) {
                filtered.add(item);
            }
        }
        mAdapter.setItems(filtered);
        if (!mLoaded) {
            return;
        }
        if (filtered.isEmpty()) {
            showEmptyState(mShowSystemAppsChecked
                    ? R.string.empty_list_all : R.string.empty_list);
        } else {
            showListState();
        }
    }

    private void stopApp(AppItem item) {
        try {
            mActivityManager.forceStopPackage(item.packageName);
            Toast.makeText(this, getString(R.string.stop_done, item.label),
                    Toast.LENGTH_SHORT).show();
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to force stop " + item.packageName, e);
            Toast.makeText(this, R.string.stop_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void refreshHolder(AppViewHolder holder) {
        final int position = holder.getBindingAdapterPosition();
        if (position != RecyclerView.NO_POSITION) {
            mAdapter.notifyItemChanged(position);
        }
    }

    private static int scaleToRadioId(int scale) {
        if (scale == SCALE_FAST) {
            return R.id.radio_scale_70;
        }
        if (scale == SCALE_NATIVE) {
            return R.id.radio_scale_100;
        }
        return R.id.radio_scale_80;
    }

    private static int radioIdToScale(int radioId) {
        if (radioId == R.id.radio_scale_70) {
            return SCALE_FAST;
        }
        if (radioId == R.id.radio_scale_100) {
            return SCALE_NATIVE;
        }
        if (radioId == R.id.radio_scale_80) {
            return SCALE_DEFAULT;
        }
        return 0;
    }

    private static final class HardExemptContext {
        String homePackage;
        String imePackage;
        final Set<String> webViewPackages = new HashSet<>();
    }

    private static final class AppItem {
        ApplicationInfo info;
        String label;
        String packageName;
        int uid;
        boolean isThirdParty;
        boolean hardExempt;
        boolean managed;
        boolean highRefresh;
        int renderScale;
        Drawable icon;
    }

    private interface SwitchToggle {
        void onChanged(boolean checked);
    }

    private final class AppViewHolder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name;
        final TextView packageName;
        final MaterialButton stopButton;
        final TextView readonlyNotice;
        final View rowHighRefresh;
        final MaterialSwitch highRefresh;
        final RadioGroup scaleGroup;
        final RadioButton scale80;
        final RadioButton scale70;
        final RadioButton scale100;

        AppViewHolder(@NonNull View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.app_icon);
            name = itemView.findViewById(R.id.app_name);
            packageName = itemView.findViewById(R.id.app_package);
            stopButton = itemView.findViewById(R.id.stop_button);
            readonlyNotice = itemView.findViewById(R.id.readonly_notice);
            rowHighRefresh = itemView.findViewById(R.id.row_high_refresh);
            highRefresh = itemView.findViewById(R.id.switch_high_refresh);
            scaleGroup = itemView.findViewById(R.id.scale_group);
            scale80 = itemView.findViewById(R.id.radio_scale_80);
            scale70 = itemView.findViewById(R.id.radio_scale_70);
            scale100 = itemView.findViewById(R.id.radio_scale_100);
        }

        void bind(AppItem item) {
            if (item.icon == null) {
                try {
                    item.icon = item.info.loadIcon(mPackageManager);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Failed to load icon for " + item.packageName, e);
                }
            }
            icon.setImageDrawable(item.icon);
            name.setText(item.label);
            packageName.setText(item.packageName);
            readonlyNotice.setVisibility(item.managed ? View.GONE : View.VISIBLE);

            final boolean scaleEnabled = item.managed;
            final boolean refreshToggleEnabled =
                    item.managed && mRefreshMode == REFRESH_MODE_DYNAMIC;

            highRefresh.setOnCheckedChangeListener(null);
            highRefresh.setChecked(item.highRefresh);
            highRefresh.setEnabled(refreshToggleEnabled);
            rowHighRefresh.setEnabled(refreshToggleEnabled);
            rowHighRefresh.setClickable(refreshToggleEnabled);
            rowHighRefresh.setAlpha(refreshToggleEnabled ? 1f : 0.6f);
            rowHighRefresh.setOnClickListener(v -> {
                if (refreshToggleEnabled && highRefresh.isEnabled()) {
                    highRefresh.toggle();
                }
            });
            highRefresh.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (!refreshToggleEnabled) {
                    refreshHolder(AppViewHolder.this);
                    return;
                }
                final boolean previous = item.highRefresh;
                item.highRefresh = isChecked;
                if (!updateAllowlist(mHighRefreshAllowlist, KEY_HIGH_REFRESH_ALLOWLIST,
                        item.packageName, isChecked)) {
                    item.highRefresh = previous;
                    refreshHolder(AppViewHolder.this);
                }
            });

            scaleGroup.setOnCheckedChangeListener(null);
            scaleGroup.check(scaleToRadioId(item.renderScale));
            scaleGroup.setEnabled(scaleEnabled);
            scale80.setEnabled(scaleEnabled);
            scale70.setEnabled(scaleEnabled);
            scale100.setEnabled(scaleEnabled);
            scaleGroup.setOnCheckedChangeListener((group, checkedId) -> {
                if (!scaleEnabled) {
                    refreshHolder(AppViewHolder.this);
                    return;
                }
                final int level = radioIdToScale(checkedId);
                if (level == 0 || level == item.renderScale) {
                    return;
                }
                if (updateRenderScaleOverride(item.packageName, level)) {
                    item.renderScale = level;
                    Toast.makeText(DisplayControlActivity.this,
                            R.string.scale_restart_hint, Toast.LENGTH_SHORT).show();
                } else {
                    refreshHolder(AppViewHolder.this);
                }
            });

            stopButton.setOnClickListener(v -> stopApp(item));
        }
    }

    private final class AppAdapter extends RecyclerView.Adapter<AppViewHolder> {
        private final List<AppItem> mItems = new ArrayList<>();

        void setItems(List<AppItem> items) {
            mItems.clear();
            mItems.addAll(items);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public AppViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            final View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_display_control, parent, false);
            return new AppViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull AppViewHolder holder, int position) {
            holder.bind(mItems.get(position));
        }

        @Override
        public int getItemCount() {
            return mItems.size();
        }
    }
}
