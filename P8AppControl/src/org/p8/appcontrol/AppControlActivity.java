package org.p8.appcontrol;

import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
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
import android.widget.ImageView;
import android.widget.ProgressBar;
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
import com.google.android.material.color.DynamicColors;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Framework-only management UI for Lenovo P8 background and startup policies.
 *
 * Autostart and chain-start whitelists live in Settings.Secure; background running permission
 * is stored in the native AppOpsManager ops OP_RUN_IN_BACKGROUND and
 * OP_RUN_ANY_IN_BACKGROUND. The activity is intentionally non-persistent and owns no
 * background service.
 */
public class AppControlActivity extends AppCompatActivity {
    private static final String TAG = "P8AppControl";
    private static final String EXTRA_PACKAGE_NAME = "package_name";
    private static final String KEY_AUTOSTART_ALLOWLIST = "p8_autostart_allowlist";
    private static final String KEY_CHAINSTART_ALLOWLIST = "p8_chainstart_allowlist";

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final Set<String> mAutoStartAllowlist = new HashSet<>();
    private final Set<String> mChainStartAllowlist = new HashSet<>();

    private PackageManager mPackageManager;
    private AppOpsManager mAppOpsManager;
    private ActivityManager mActivityManager;
    private View mHeaderContainer;
    private TextInputEditText mSearchInput;
    private RecyclerView mRecyclerView;
    private View mStateContainer;
    private ProgressBar mLoadingProgress;
    private TextView mEmptyView;
    private AppAdapter mAdapter;

    private List<AppItem> mAllApps = new ArrayList<>();
    private String mSinglePackage;
    private boolean mLoaded;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_app_control);
        setupSystemBars();

        mPackageManager = getPackageManager();
        mAppOpsManager = getSystemService(AppOpsManager.class);
        mActivityManager = getSystemService(ActivityManager.class);

        final MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationContentDescription(R.string.back);
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());

        mHeaderContainer = findViewById(R.id.header_container);
        mSearchInput = findViewById(R.id.search_input);
        mRecyclerView = findViewById(R.id.app_list);
        mStateContainer = findViewById(R.id.state_container);
        mLoadingProgress = findViewById(R.id.loading_progress);
        mEmptyView = findViewById(R.id.empty_view);

        mRecyclerView.setLayoutManager(new LinearLayoutManager(this));
        mAdapter = new AppAdapter();
        mRecyclerView.setAdapter(mAdapter);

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
    protected void onDestroy() {
        mExecutor.shutdownNow();
        super.onDestroy();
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
                final Set<String> autoStart = readAllowlist(KEY_AUTOSTART_ALLOWLIST);
                final Set<String> chainStart = readAllowlist(KEY_CHAINSTART_ALLOWLIST);
                final List<ApplicationInfo> installed = mPackageManager.getInstalledApplications(0);
                final boolean singleMode = isSingleMode();
                final List<AppItem> items = new ArrayList<>();
                for (ApplicationInfo info : installed) {
                    final String pkg = info.packageName;
                    if (singleMode && !mSinglePackage.equals(pkg)) {
                        continue;
                    }
                    final boolean thirdParty = isThirdPartyApp(info);
                    if (!singleMode && !thirdParty) {
                        continue;
                    }
                    final AppItem item = new AppItem();
                    item.info = info;
                    item.packageName = pkg;
                    item.uid = info.uid;
                    item.isThirdParty = thirdParty;
                    item.readOnly = !thirdParty;
                    final CharSequence label = info.loadLabel(mPackageManager);
                    item.label = label != null ? label.toString() : pkg;
                    item.autoStart = autoStart.contains(pkg);
                    item.chainStart = chainStart.contains(pkg);
                    item.runInBackground = isBackgroundAllowed(item.uid, pkg);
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
        try {
            final int mode = mAppOpsManager.checkOpNoThrow(op, uid, packageName);
            return mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT;
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to check op " + op + " for " + packageName, e);
            return true;
        }
    }

    private boolean setBackgroundAllowed(AppItem item, boolean allowed) {
        final int oldIn;
        final int oldAny;
        try {
            oldIn = mAppOpsManager.checkOpNoThrow(
                    AppOpsManager.OP_RUN_IN_BACKGROUND, item.uid, item.packageName);
            oldAny = mAppOpsManager.checkOpNoThrow(
                    AppOpsManager.OP_RUN_ANY_IN_BACKGROUND, item.uid, item.packageName);
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to read background modes for " + item.packageName, e);
            Toast.makeText(this, R.string.update_failed, Toast.LENGTH_SHORT).show();
            return false;
        }
        final int mode = allowed ? AppOpsManager.MODE_ALLOWED : AppOpsManager.MODE_IGNORED;
        try {
            mAppOpsManager.setMode(AppOpsManager.OP_RUN_IN_BACKGROUND,
                    item.uid, item.packageName, mode);
            mAppOpsManager.setMode(AppOpsManager.OP_RUN_ANY_IN_BACKGROUND,
                    item.uid, item.packageName, mode);
            return true;
        } catch (RuntimeException e) {
            try {
                mAppOpsManager.setMode(AppOpsManager.OP_RUN_IN_BACKGROUND,
                        item.uid, item.packageName, oldIn);
                mAppOpsManager.setMode(AppOpsManager.OP_RUN_ANY_IN_BACKGROUND,
                        item.uid, item.packageName, oldAny);
            } catch (RuntimeException rollbackError) {
                Log.w(TAG, "Failed to roll back background modes for " + item.packageName,
                        rollbackError);
            }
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
            if (TextUtils.isEmpty(query) || matchesQuery(item, query)) {
                filtered.add(item);
            }
        }
        mAdapter.setItems(filtered);
        if (!mLoaded) {
            return;
        }
        if (filtered.isEmpty()) {
            showEmptyState(R.string.empty_list);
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

    private static final class AppItem {
        ApplicationInfo info;
        String label;
        String packageName;
        int uid;
        boolean isThirdParty;
        boolean readOnly;
        boolean autoStart;
        boolean chainStart;
        boolean runInBackground;
        Drawable icon;
    }

    private final class AppViewHolder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name;
        final TextView packageName;
        final MaterialButton stopButton;
        final TextView readonlyNotice;
        final View rowAutoStart;
        final View rowChainStart;
        final View rowBackground;
        final MaterialSwitch autoStart;
        final MaterialSwitch chainStart;
        final MaterialSwitch background;

        AppViewHolder(@NonNull View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.app_icon);
            name = itemView.findViewById(R.id.app_name);
            packageName = itemView.findViewById(R.id.app_package);
            stopButton = itemView.findViewById(R.id.stop_button);
            readonlyNotice = itemView.findViewById(R.id.readonly_notice);
            rowAutoStart = itemView.findViewById(R.id.row_autostart);
            rowChainStart = itemView.findViewById(R.id.row_chainstart);
            rowBackground = itemView.findViewById(R.id.row_background);
            autoStart = itemView.findViewById(R.id.switch_autostart);
            chainStart = itemView.findViewById(R.id.switch_chainstart);
            background = itemView.findViewById(R.id.switch_background);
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
            readonlyNotice.setVisibility(item.readOnly ? View.VISIBLE : View.GONE);

            final boolean enabled = !item.readOnly;

            bindSwitch(autoStart, rowAutoStart, item.autoStart, enabled, checked -> {
                final boolean previous = item.autoStart;
                item.autoStart = checked;
                if (!updateAllowlist(mAutoStartAllowlist, KEY_AUTOSTART_ALLOWLIST,
                        item.packageName, checked)) {
                    item.autoStart = previous;
                    refreshHolder(AppViewHolder.this);
                }
            });
            bindSwitch(chainStart, rowChainStart, item.chainStart, enabled, checked -> {
                final boolean previous = item.chainStart;
                item.chainStart = checked;
                if (!updateAllowlist(mChainStartAllowlist, KEY_CHAINSTART_ALLOWLIST,
                        item.packageName, checked)) {
                    item.chainStart = previous;
                    refreshHolder(AppViewHolder.this);
                }
            });
            bindSwitch(background, rowBackground, item.runInBackground, enabled, checked -> {
                final boolean previous = item.runInBackground;
                item.runInBackground = checked;
                if (!setBackgroundAllowed(item, checked)) {
                    item.runInBackground = previous;
                    refreshHolder(AppViewHolder.this);
                }
            });

            stopButton.setOnClickListener(v -> stopApp(item));
        }

        private void bindSwitch(MaterialSwitch view, View row, boolean checked,
                boolean enabled, SwitchToggle toggle) {
            view.setOnCheckedChangeListener(null);
            view.setChecked(checked);
            view.setEnabled(enabled);
            row.setEnabled(enabled);
            row.setClickable(enabled);
            row.setOnClickListener(v -> {
                if (enabled && view.isEnabled()) {
                    view.toggle();
                }
            });
            view.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (!enabled) {
                    refreshHolder(AppViewHolder.this);
                    return;
                }
                toggle.onChanged(isChecked);
            });
        }
    }

    private interface SwitchToggle {
        void onChanged(boolean checked);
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
                    .inflate(R.layout.item_app_control, parent, false);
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
