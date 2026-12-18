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
MARKER_KEY=p8_perf_done_v5
MARKER_FILE=/data/local/tmp/p8_perf_done_v5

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
    log_msg "already applied; skip"
    exit 0
fi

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
if [ "$cur" = "null" ] || [ -z "$cur" ] || [ "$cur" = "max_cached_processes=32" ]; then
    /system/bin/settings put --user 0 global activity_manager_constants \
        "max_cached_processes=24"
fi
# build85 P0-3: Android 15 updateMaxCachedProcesses() reads only
# DeviceConfig activity_manager:max_cached_processes (or the
# config_customizedMaxCachedProcesses overlay default), not the legacy
# Settings.Global activity_manager_constants string above. The overlay gives
# 24 from boot; pin DeviceConfig to 24 too so dirty flashes converge and the
# DeviceConfig listener updates CUR_MAX_CACHED_PROCESSES immediately.
/system/bin/cmd device_config put activity_manager max_cached_processes 24 \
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
# process_madvise). Default is true, but pin it explicitly when shell is
# allowed to write DeviceConfig.
/system/bin/cmd device_config put activity_manager use_compaction true \
    >/dev/null 2>&1 || log_msg "device_config use_compaction write failed"

# B60-06: dex2oat Via once (best effort; ART service may require root).
/system/bin/pm compile -m speed -f mark.via >/dev/null 2>&1 \
    || log_msg "pm compile mark.via failed (shell permission?)"

settings_rc=0
/system/bin/settings put --user 0 global "$MARKER_KEY" 1 || settings_rc=1
file_rc=0
: > "$MARKER_FILE" 2>/dev/null || file_rc=1
if [ "$settings_rc" -eq 0 ] || [ "$file_rc" -eq 0 ]; then
    log_msg "performance defaults applied (settings=$settings_rc file=$file_rc)"
    exit 0
fi
log_msg "performance defaults applied but both markers failed; will retry next boot"
exit 1
