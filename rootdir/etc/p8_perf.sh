#!/system/bin/sh
# build60/build62/current: one-shot performance defaults.
#
# Runs once at sys.boot_completed=1. The marker (Settings.Global.p8_perf_done_v5,
# plus /data/local/tmp/p8_perf_done_v5) makes sure the defaults are applied only
# on the first boot after a factory reset / dirty flash and never override the
# user's later choices. The v3 marker made a dirty flash re-run the freezer
# setup after the kernel gained cgroup v2 freezer + BINDER_FREEZE support; v4
# migrated the old max_cached_processes=32 default to 24 for stage 3; v5
# (build85 P0-3) also writes DeviceConfig activity_manager:max_cached_processes,
# the value Android 15 ActivityManagerConstants actually reads (the legacy
# Settings.Global activity_manager_constants key is not parsed for this limit).
#
# B60-03: window/transition animation scales are already 50% from the
#         SettingsProvider overlay defaults on a fresh database; the script
#         only fills in animator_duration_scale (which has no default
#         resource) and covers dirty flashes.
# B60-07/build62 P1-7/stage3: max_cached_processes=24 (was 32);
#         cached_apps_freezer is now enabled again because the kernel has the
#         cgroup v2 freezer and BINDER_FREEZE ioctl backported, and the vendor
#         task_profiles maps Frozen/Unfrozen to cgroup2's cgroup.freeze.
# B60-06: best-effort `pm compile -m speed` for Via (system app); the three
#         startup preinstalled user apps are compiled by p8_preinstall.sh after
#         they are installed. If the shell UID is denied by the ART service,
#         the log line records it and the manual command in the report is used.

TAG=p8_perf
MARKER_KEY=p8_perf_done_v7
MARKER_FILE=/data/local/tmp/p8_perf_done_v7

PATH=/system/bin:/system/xbin
export PATH

log_msg() {
    /system/bin/log -t "$TAG" "$*"
}

# Wait for SettingsProvider (up to 60 s).
ready=0
i=0
while [ "$i" -lt 30 ]; do
    if /system/bin/settings get --user 0 global "$MARKER_KEY" >/dev/null 2>&1; then
        ready=1
        break
    fi
    i=$((i + 1))
    sleep 2
done
if [ "$ready" -ne 1 ]; then
    log_msg "settings service not reachable; giving up"
    exit 1
fi

if [ "$(/system/bin/settings get --user 0 global "$MARKER_KEY" 2>/dev/null)" = "1" ] \
        || [ -f "$MARKER_FILE" ]; then
    log_msg "base performance defaults already applied; running per-boot launcher checks"
else
    # B60-03: animation scales (only if the user/DB has no value yet).
    for key in window_animation_scale transition_animation_scale animator_duration_scale; do
        cur=$(/system/bin/settings get --user 0 global "$key" 2>/dev/null)
        if [ "$cur" = "null" ] || [ -z "$cur" ]; then
            /system/bin/settings put --user 0 global "$key" 0.5
        fi
    done

    # B60-07/build62 P1-7/stage3: cached process limit; enable Cached Apps Freezer
    # now that the kernel has cgroup v2 freezer and BINDER_FREEZE. Write only if
    # the current value is empty or the previous 32 default; the marker prevents
    # overriding a user's later choice on every boot.
    cur=$(/system/bin/settings get --user 0 global activity_manager_constants 2>/dev/null)
    if [ "$cur" = "null" ] || [ -z "$cur" ] || [ "$cur" = "max_cached_processes=32" ] \
            || [ "$cur" = "max_cached_processes=24" ]; then
        /system/bin/settings put --user 0 global activity_manager_constants \
            "max_cached_processes=16"
    fi
    # build95: pin DeviceConfig max_cached_processes=16 on 3 GB RAM to cut
    # ZRAM/compaction churn while keeping recent apps resident.
    /system/bin/cmd device_config put activity_manager max_cached_processes 16 \
        >/dev/null 2>&1 || log_msg "device_config max_cached_processes write failed"
    cur=$(/system/bin/settings get --user 0 global cached_apps_freezer 2>/dev/null)
    if [ "$cur" != "enabled" ]; then
        /system/bin/settings put --user 0 global cached_apps_freezer enabled
    fi
    # Best effort: also set the DeviceConfig native_boot flag used by
    # CachedAppOptimizer.updateUseFreezer(); the Settings value above is enough to
    # enable the freezer, so ignore failures if shell lacks device_config access.
    /system/bin/cmd device_config put activity_manager_native_boot use_freezer true \
        >/dev/null 2>&1 || true
    # Enable CachedAppOptimizer active compaction (MADV_COLD/PAGEOUT through
    # process_madvise). Raise full-compaction RSS/throttle thresholds (build100)
    # so tiny cached processes (<24 MB, ~3-4% yield) stop burning 20-29 ms/MB
    # of A53 CPU and causing early ZRAM churn while heavy apps still compact.
    /system/bin/cmd device_config put activity_manager use_compaction true \
        >/dev/null 2>&1 || log_msg "device_config use_compaction write failed"
    /system/bin/cmd device_config put activity_manager compact_full_rss_throttle_kb 24576 \
        >/dev/null 2>&1 || true
    /system/bin/cmd device_config put activity_manager compact_full_delta_rss_throttle_kb 12288 \
        >/dev/null 2>&1 || true
    /system/bin/cmd device_config put activity_manager compact_throttle_1 10000 \
        >/dev/null 2>&1 || true
    /system/bin/cmd device_config put activity_manager compact_throttle_2 20000 \
        >/dev/null 2>&1 || true
    /system/bin/cmd device_config put activity_manager compact_throttle_4 30000 \
        >/dev/null 2>&1 || true

    # build100: one-shot disable unused background backup/diagnostics packages
    # (~31 MB resident RAM + warning spam on 3 GB tablet; non-destructive,
    # user can re-enable anytime with `pm enable`).
    for bloat_pkg in com.stevesoltys.seedvault com.android.devicediagnostics; do
        if /system/bin/pm disable-user --user 0 "$bloat_pkg" >/dev/null 2>&1; then
            log_msg "disabled background package $bloat_pkg"
        fi
    done

    settings_rc=0
    /system/bin/settings put --user 0 global "$MARKER_KEY" 1 || settings_rc=1
    file_rc=0
    : > "$MARKER_FILE" 2>/dev/null || file_rc=1
    log_msg "performance defaults applied (settings=$settings_rc file=$file_rc)"
fi

# build99/build100: Guard core hot-path system apps with AOT `speed` compilation
# across OTA / odrefresh updates. When odrefresh regenerates boot.art in
# /data/misc/apexdata, preopted /system/*/*.odex files become stale and ART
# silently falls back to verify (interpreter/JIT), causing severe SystemUI
# shade/WMShell jank and 2x slower Settings/Via cold launches. Verify on each
# boot and recompile to speed in /data/dalvik-cache only when not already speed.
CORE_SPEED_PKGS="
app.lawnchair.nightly
com.android.systemui
com.android.settings
mark.via
com.google.android.inputmethod.pinyin
org.lineageos.aperture
com.android.documentsui
org.p8.performance
"
launcher_aot_status="unknown"
for pkg in $CORE_SPEED_PKGS; do
    pkg_status=$(/system/bin/dumpsys package "$pkg" 2>/dev/null \
        | /system/bin/grep -A 4 "Dexopt state:" \
        | /system/bin/sed -n 's/.*\[status=\([^]]*\)\].*/\1/p' | /system/bin/head -n 1)
    if [ -z "$pkg_status" ]; then
        continue
    fi
    if [ "$pkg_status" != "speed" ]; then
        log_msg "$pkg dexopt status=${pkg_status}; compiling with -m speed -f"
        if /system/bin/pm compile -m speed -f "$pkg" >/dev/null 2>&1; then
            pkg_status="speed"
            log_msg "$pkg compiled to speed"
        else
            log_msg "pm compile -m speed -f $pkg failed"
        fi
    fi
    if [ "$pkg" = "app.lawnchair.nightly" ]; then
        launcher_aot_status="$pkg_status"
    fi
done
/system/bin/settings put --user 0 global p8_launcher_aot_status "${launcher_aot_status:-unknown}" \
    >/dev/null 2>&1 || true

exit 0
