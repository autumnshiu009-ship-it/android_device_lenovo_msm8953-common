package org.p8.appcontrol;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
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
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Framework-only management UI for Lenovo P8 app launch policy and display controls.
 *
 * Autostart and chain-start whitelists, the 90 Hz allowlist, and render scale overrides are
 * stored in Settings.Secure; background running permission is stored in the native
 * AppOpsManager ops OP_RUN_IN_BACKGROUND and OP_RUN_ANY_IN_BACKGROUND. The activity is
 * intentionally non-persistent and owns no background service.
 */
public class AppControlActivity extends Activity {
    private static final String TAG = "P8AppControl";
    private static final String EXTRA_PACKAGE_NAME = "package_name";
    private static final String KEY_AUTOSTART_ALLOWLIST = "p8_autostart_allowlist";
    private static final String KEY_CHAINSTART_ALLOWLIST = "p8_chainstart_allowlist";
    private static final String KEY_HIGH_REFRESH_ALLOWLIST = "p8_high_refresh_allowlist";
    private static final String KEY_RENDER_SCALE_OVERRIDES = "p8_render_scale_overrides";

    private static final int SCALE_DEFAULT = 80;
    private static final int SCALE_FAST = 70;
    private static final int SCALE_NATIVE = 100;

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
    private final Set<String> mAutoStartAllowlist = new HashSet<>();
    private final Set<String> mChainStartAllowlist = new HashSet<>();
    private final Set<String> mHighRefreshAllowlist = new HashSet<>();
    private final Map<String, Integer> mRenderScaleOverrides = new HashMap<>();

    private PackageManager mPackageManager;
    private AppOpsManager mAppOpsManager;
    private ActivityManager mActivityManager;
    private EditText mSearchInput;
    private CheckBox mShowSystemApps;
    private TextView mEmptyView;
    private AppListAdapter mAdapter;

    private List<AppItem> mAllApps = new ArrayList<>();
    private String mSinglePackage;
    private boolean mShowSystemAppsChecked;
    private boolean mLoaded;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.app_name);
        setContentView(R.layout.activity_app_control);

        mPackageManager = getPackageManager();
        mAppOpsManager = getSystemService(AppOpsManager.class);
        mActivityManager = getSystemService(ActivityManager.class);

        mSearchInput = findViewById(R.id.search_input);
        mShowSystemApps = findViewById(R.id.show_system_apps);
        mEmptyView = findViewById(R.id.empty_view);
        ListView listView = findViewById(R.id.app_list);
        listView.setEmptyView(mEmptyView);
        listView.setItemsCanFocus(true);

        mAdapter = new AppListAdapter();
        listView.setAdapter(mAdapter);

        mShowSystemAppsChecked = mShowSystemApps.isChecked();
        mShowSystemApps.setOnCheckedChangeListener((buttonView, isChecked) -> {
            mShowSystemAppsChecked = isChecked;
            applyFilter();
        });

        if (getIntent() != null) {
            mSinglePackage = getIntent().getStringExtra(EXTRA_PACKAGE_NAME);
        }
        if (!TextUtils.isEmpty(mSinglePackage)) {
            View header = findViewById(R.id.header_container);
            if (header != null) {
                header.setVisibility(View.GONE);
            }
            mSearchInput.setVisibility(View.GONE);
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

        loadAppsAndState();
    }

    @Override
    protected void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
    }

    private void loadAppsAndState() {
        mExecutor.execute(() -> {
            final Set<String> autoStart = readAllowlist(KEY_AUTOSTART_ALLOWLIST);
            final Set<String> chainStart = readAllowlist(KEY_CHAINSTART_ALLOWLIST);
            final Set<String> highRefresh = readAllowlist(KEY_HIGH_REFRESH_ALLOWLIST);
            final Map<String, Integer> scaleOverrides = readRenderScaleOverrides();
            final HardExemptContext hardExemptContext = resolveHardExemptContext();
            final List<ApplicationInfo> installed = mPackageManager.getInstalledApplications(
                    PackageManager.GET_META_DATA);
            final boolean singleMode = !TextUtils.isEmpty(mSinglePackage);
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
                if (!singleMode && !thirdParty && !managed) {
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
                item.autoStart = autoStart.contains(pkg);
                item.chainStart = chainStart.contains(pkg);
                item.runInBackground = isBackgroundAllowed(item.uid, pkg);
                item.highRefresh = highRefresh.contains(pkg);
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
                mAutoStartAllowlist.clear();
                mAutoStartAllowlist.addAll(autoStart);
                mChainStartAllowlist.clear();
                mChainStartAllowlist.addAll(chainStart);
                mHighRefreshAllowlist.clear();
                mHighRefreshAllowlist.addAll(highRefresh);
                mRenderScaleOverrides.clear();
                mRenderScaleOverrides.putAll(scaleOverrides);
                mAllApps = items;
                mLoaded = true;
                applyFilter();
            });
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

    private Map<String, Integer> readRenderScaleOverrides() {
        final String raw = Settings.Secure.getStringForUser(
                getContentResolver(), KEY_RENDER_SCALE_OVERRIDES, UserHandle.USER_SYSTEM);
        return parseRenderScaleOverrides(raw);
    }

    private static Map<String, Integer> parseRenderScaleOverrides(String raw) {
        final Map<String, Integer> result = new HashMap<>();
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

    private static boolean isThirdPartyApp(ApplicationInfo info) {
        if (info.uid < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        return (info.flags & (ApplicationInfo.FLAG_SYSTEM
                | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0;
    }

    private boolean isBackgroundAllowed(int uid, String packageName) {
        return isOpAllowed(AppOpsManager.OP_RUN_IN_BACKGROUND, uid, packageName)
                && isOpAllowed(AppOpsManager.OP_RUN_ANY_IN_BACKGROUND, uid, packageName);
    }

    private boolean isOpAllowed(int op, int uid, String packageName) {
        final int mode = mAppOpsManager.checkOpNoThrow(op, uid, packageName);
        return mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT;
    }

    private boolean setBackgroundAllowed(AppItem item, boolean allowed) {
        final int mode = allowed ? AppOpsManager.MODE_ALLOWED : AppOpsManager.MODE_IGNORED;
        try {
            mAppOpsManager.setMode(AppOpsManager.OP_RUN_IN_BACKGROUND,
                    item.uid, item.packageName, mode);
            mAppOpsManager.setMode(AppOpsManager.OP_RUN_ANY_IN_BACKGROUND,
                    item.uid, item.packageName, mode);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to set background mode for " + item.packageName, e);
            Toast.makeText(this, R.string.update_failed, Toast.LENGTH_SHORT).show();
            return false;
        }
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

    private static String joinAllowlist(Set<String> allowlist) {
        if (allowlist.isEmpty()) {
            return "";
        }
        final List<String> sorted = new ArrayList<>(allowlist);
        Collections.sort(sorted);
        return TextUtils.join(",", sorted);
    }

    private boolean updateRenderScaleOverride(String packageName, int level) {
        if (level != SCALE_DEFAULT && level != SCALE_FAST && level != SCALE_NATIVE) {
            return false;
        }
        final Integer previous = mRenderScaleOverrides.get(packageName);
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
            if (previous == null) {
                mRenderScaleOverrides.remove(packageName);
            } else {
                mRenderScaleOverrides.put(packageName, previous);
            }
            Log.w(TAG, "Failed to update " + KEY_RENDER_SCALE_OVERRIDES
                    + " for " + packageName, e);
            Toast.makeText(this, R.string.update_failed, Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    private static String joinRenderScaleOverrides(Map<String, Integer> overrides) {
        if (overrides.isEmpty()) {
            return "";
        }
        final List<String> packages = new ArrayList<>(overrides.keySet());
        Collections.sort(packages);
        final List<String> entries = new ArrayList<>();
        for (String pkg : packages) {
            final Integer level = overrides.get(pkg);
            if (level == null) {
                continue;
            }
            if (level == SCALE_FAST || level == SCALE_NATIVE) {
                entries.add(pkg + "=" + level);
            }
        }
        return TextUtils.join(",", entries);
    }

    private void applyFilter() {
        final boolean singleMode = !TextUtils.isEmpty(mSinglePackage);
        final String query = singleMode
                ? null
                : mSearchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        final List<AppItem> filtered = new ArrayList<>();
        for (AppItem item : mAllApps) {
            if (singleMode) {
                if (mSinglePackage.equals(item.packageName)) {
                    filtered.add(item);
                }
            } else {
                if (!mShowSystemAppsChecked && !item.isThirdParty) {
                    continue;
                }
                if (TextUtils.isEmpty(query)
                        || item.label.toLowerCase(Locale.ROOT).contains(query)
                        || item.packageName.toLowerCase(Locale.ROOT).contains(query)) {
                    filtered.add(item);
                }
            }
        }
        mAdapter.setItems(filtered);
        if (mLoaded && filtered.isEmpty()) {
            if (singleMode) {
                mEmptyView.setText(R.string.single_app_missing);
            } else {
                mEmptyView.setText(mShowSystemAppsChecked
                        ? R.string.empty_list_all : R.string.empty_list);
            }
        }
    }

    private void stopApp(AppItem item) {
        try {
            mActivityManager.forceStopPackage(item.packageName);
            Toast.makeText(this, getString(R.string.stop_done, item.label),
                    Toast.LENGTH_SHORT).show();
        } catch (SecurityException e) {
            Log.w(TAG, "Failed to force stop " + item.packageName, e);
            Toast.makeText(this, R.string.stop_failed, Toast.LENGTH_SHORT).show();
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
        boolean autoStart;
        boolean chainStart;
        boolean runInBackground;
        boolean highRefresh;
        int renderScale;
        Drawable icon;
    }

    private static final class ViewHolder {
        ImageView icon;
        TextView name;
        TextView packageName;
        Button stop;
        TextView readonlyNotice;
        View rowThirdParty;
        Switch autoStart;
        Switch chainStart;
        Switch background;
        Switch highRefresh;
        RadioGroup scaleGroup;
        RadioButton scale80;
        RadioButton scale70;
        RadioButton scale100;
    }

    private final class AppListAdapter extends BaseAdapter {
        private final List<AppItem> mItems = new ArrayList<>();

        void setItems(List<AppItem> items) {
            mItems.clear();
            mItems.addAll(items);
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return mItems.size();
        }

        @Override
        public AppItem getItem(int position) {
            return mItems.get(position);
        }

        @Override
        public long getItemId(int position) {
            return mItems.get(position).uid;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            final ViewHolder holder;
            if (convertView == null) {
                convertView = LayoutInflater.from(AppControlActivity.this)
                        .inflate(R.layout.item_app_control, parent, false);
                holder = new ViewHolder();
                holder.icon = convertView.findViewById(R.id.app_icon);
                holder.name = convertView.findViewById(R.id.app_name);
                holder.packageName = convertView.findViewById(R.id.app_package);
                holder.stop = convertView.findViewById(R.id.stop_button);
                holder.readonlyNotice = convertView.findViewById(R.id.readonly_notice);
                holder.rowThirdParty = convertView.findViewById(R.id.row_third_party);
                holder.autoStart = convertView.findViewById(R.id.switch_autostart);
                holder.chainStart = convertView.findViewById(R.id.switch_chainstart);
                holder.background = convertView.findViewById(R.id.switch_background);
                holder.highRefresh = convertView.findViewById(R.id.switch_high_refresh);
                holder.scaleGroup = convertView.findViewById(R.id.scale_group);
                holder.scale80 = convertView.findViewById(R.id.radio_scale_80);
                holder.scale70 = convertView.findViewById(R.id.radio_scale_70);
                holder.scale100 = convertView.findViewById(R.id.radio_scale_100);
                convertView.setTag(holder);
            } else {
                holder = (ViewHolder) convertView.getTag();
            }

            final AppItem item = getItem(position);
            if (item.icon == null) {
                item.icon = item.info.loadIcon(mPackageManager);
            }
            holder.icon.setImageDrawable(item.icon);
            holder.name.setText(item.label);
            holder.packageName.setText(item.packageName);
            holder.readonlyNotice.setVisibility(item.managed ? View.GONE : View.VISIBLE);
            holder.rowThirdParty.setVisibility(item.isThirdParty ? View.VISIBLE : View.GONE);

            holder.autoStart.setOnCheckedChangeListener(null);
            holder.autoStart.setChecked(item.autoStart);
            holder.autoStart.setEnabled(item.managed);
            holder.autoStart.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (!item.managed) {
                    return;
                }
                item.autoStart = isChecked;
                if (!updateAllowlist(mAutoStartAllowlist, KEY_AUTOSTART_ALLOWLIST,
                        item.packageName, isChecked)) {
                    item.autoStart = !isChecked;
                    mMainHandler.post(() -> mAdapter.notifyDataSetChanged());
                }
            });

            holder.chainStart.setOnCheckedChangeListener(null);
            holder.chainStart.setChecked(item.chainStart);
            holder.chainStart.setEnabled(item.managed);
            holder.chainStart.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (!item.managed) {
                    return;
                }
                item.chainStart = isChecked;
                if (!updateAllowlist(mChainStartAllowlist, KEY_CHAINSTART_ALLOWLIST,
                        item.packageName, isChecked)) {
                    item.chainStart = !isChecked;
                    mMainHandler.post(() -> mAdapter.notifyDataSetChanged());
                }
            });

            holder.background.setOnCheckedChangeListener(null);
            holder.background.setChecked(item.runInBackground);
            holder.background.setEnabled(item.managed);
            holder.background.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (!item.managed) {
                    return;
                }
                item.runInBackground = isChecked;
                if (!setBackgroundAllowed(item, isChecked)) {
                    item.runInBackground = !isChecked;
                    mMainHandler.post(() -> mAdapter.notifyDataSetChanged());
                }
            });

            holder.highRefresh.setOnCheckedChangeListener(null);
            holder.highRefresh.setChecked(item.highRefresh);
            holder.highRefresh.setEnabled(item.managed);
            holder.highRefresh.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (!item.managed) {
                    return;
                }
                item.highRefresh = isChecked;
                if (!updateAllowlist(mHighRefreshAllowlist, KEY_HIGH_REFRESH_ALLOWLIST,
                        item.packageName, isChecked)) {
                    item.highRefresh = !isChecked;
                    mMainHandler.post(() -> mAdapter.notifyDataSetChanged());
                }
            });

            holder.scale80.setEnabled(item.managed);
            holder.scale70.setEnabled(item.managed);
            holder.scale100.setEnabled(item.managed);
            holder.scaleGroup.setOnCheckedChangeListener(null);
            holder.scaleGroup.check(scaleToRadioId(item.renderScale));
            holder.scaleGroup.setOnCheckedChangeListener((group, checkedId) -> {
                if (!item.managed) {
                    return;
                }
                final int level = radioIdToScale(checkedId);
                if (level == 0 || level == item.renderScale) {
                    return;
                }
                if (updateRenderScaleOverride(item.packageName, level)) {
                    item.renderScale = level;
                    Toast.makeText(AppControlActivity.this,
                            R.string.scale_restart_hint, Toast.LENGTH_SHORT).show();
                } else {
                    mMainHandler.post(() -> mAdapter.notifyDataSetChanged());
                }
            });

            holder.stop.setOnClickListener(v -> stopApp(item));
            return convertView;
        }
    }
}
