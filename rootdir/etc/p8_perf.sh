#!/system/bin/sh
# build60/build62: one-shot performance defaults.
#
# Runs once at sys.boot_completed=1. The marker (Settings.Global.p8_perf_done_v2,
# plus /data/local/tmp/p8_perf_done_v2) makes sure the defaults are applied only
# on the first boot after a factory reset / dirty flash and never override the
# user's later choices. build62 bumps the marker from p8_perf_done to
# p8_perf_done_v2 so a dirty flash over build60 actually runs the new freezer
# fix; every value is still guarded by its current setting.
#
# B60-03: window/transition animation scales are already 50% from the
#         SettingsProvider overlay defaults on a fresh database; the script
#         only fills in animator_duration_scale (which has no default
#         resource) and covers dirty flashes.
# B60-07/build62 P1-7: max_cached_processes=32; cached_apps_freezer is written
#         to the literal "disabled" because this 4.9 kernel only has cgroup v1
#         freezer and the enabled value caused repeated failed freeze/binder
#         calls.
# B60-06: best-effort `pm compile -m speed` for Via (system app); the three
#         startup preinstalled user apps are compiled by p8_preinstall.sh after
#         they are installed. If the shell UID is denied by the ART service,
#         the log line records it and the manual command in the report is used.

TAG=p8_perf
MARKER_KEY=p8_perf_done_v2
MARKER_FILE=/data/local/tmp/p8_perf_done_v2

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

# B60-07/build62 P1-7: cached process limit; freezer must be literally
# "disabled" on this kernel. build60 wrote "enabled", but Linux 4.9 only has
# cgroup v1 freezer and logcat showed repeated "Failed to apply Frozen process
# profile" / binder -32; the setting was a no-op with overhead. Write only if
# the current value is not already "disabled" (v2 runs once, so a user's later
# choice on a newer kernel is not overwritten on every boot).
cur=$(/system/bin/settings get --user 0 global activity_manager_constants 2>/dev/null)
if [ "$cur" = "null" ] || [ -z "$cur" ]; then
    /system/bin/settings put --user 0 global activity_manager_constants \
        "max_cached_processes=32"
fi
cur=$(/system/bin/settings get --user 0 global cached_apps_freezer 2>/dev/null)
if [ "$cur" != "disabled" ]; then
    /system/bin/settings put --user 0 global cached_apps_freezer disabled
fi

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
