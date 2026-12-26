#!/system/bin/sh
# build85 P0-2: APQ8053 (Wi-Fi-only TB-8703F) one-shot package trim.
#
# Runs once at sys.boot_completed=1 on ro.boot.baseband=apq. Disables the
# unused cellular/IMS/CNE/DPM applications for user 0 with `pm disable-user`
# (packages are never removed; TB-8703N/MSM8953 is untouched because the init
# trigger is APQ-only and this script re-checks ro.boot.baseband).
#
# The marker (Settings.Global.p8_apq_trim_v1 + /data/local/tmp/p8_apq_trim_v1)
# is written only after every package is confirmed disabled, so a failed boot
# retries and a dirty flash from an older build executes the trim once.
#
# com.android.phone is included: on the APQ image the telephony feature XMLs
# are removed, and disabling it did not crash Settings' Network & internet /
# Device info pages or SystemUI in on-device testing; ro.radio.noril=yes
# (init_msm8953.cpp) additionally keeps RIL from being brought up.
#
# com.android.se (SecureElement) only serves SIM/eSE OMAPI (ISecureElement/SIM1
# via qcrild on LTE TB-8703N); Keymaster and Widevine DRM do not use it. On
# Wi-Fi-only APQ8053 where qcrild is disabled, leaving com.android.se enabled
# causes a 60s ANR loop waiting for ISecureElement/SIM1 (1440 ANRs/day).

TAG=p8_apq_trim
MARKER_KEY=p8_apq_trim_v4
MARKER_FILE=/data/local/tmp/p8_apq_trim_v4

PACKAGES="
com.qualcomm.qti.cne
com.qti.dpmserviceapp
org.codeaurora.ims
com.qualcomm.qti.telephonyservice
com.qualcomm.qcrilmsgtunnel
com.android.ons
com.android.stk
com.android.phone
com.android.imsserviceentitlement
com.android.se
com.android.cellbroadcastreceiver.module
com.android.cellbroadcastreceiver
com.android.cellbroadcastservice
com.android.carrierconfig
com.android.carrierdefaultapp
com.android.simappdialog
com.android.emergency
"

PATH=/system/bin:/system/xbin
export PATH

log_msg() {
    /system/bin/log -t "$TAG" "$*"
}

# APQ8053 only (defensive; the init trigger is already APQ-gated).
if [ "$(getprop ro.boot.baseband)" != "apq" ]; then
    log_msg "baseband=$(getprop ro.boot.baseband); skip"
    exit 0
fi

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

log_msg "trim start: baseband=apq ro.radio.noril=$(getprop ro.radio.noril)"

rc=0
for pkg in $PACKAGES; do
    out=$(/system/bin/pm disable-user --user 0 "$pkg" 2>&1)
    prc=$?
    if [ "$prc" -eq 0 ]; then
        log_msg "disabled $pkg"
    else
        log_msg "WARNING: failed to disable $pkg (rc=$prc): $out"
        rc=1
    fi
done

# Verify every package is actually listed as disabled before writing markers.
disabled_list=$(/system/bin/pm list packages --user 0 -d 2>/dev/null)
for pkg in $PACKAGES; do
    case "$disabled_list" in
        *"package:$pkg"*) ;;
        *)
            log_msg "WARNING: $pkg not in disabled package list"
            rc=1
            ;;
    esac
done

if [ "$rc" -ne 0 ]; then
    log_msg "apq trim incomplete (rc=$rc); will retry next boot"
    exit 1
fi

settings_rc=0
/system/bin/settings put --user 0 global "$MARKER_KEY" 1 || settings_rc=1
file_rc=0
: > "$MARKER_FILE" 2>/dev/null || file_rc=1
if [ "$settings_rc" -eq 0 ] || [ "$file_rc" -eq 0 ]; then
    log_msg "APQ telephony packages disabled (settings=$settings_rc file=$file_rc)"
    exit 0
fi
log_msg "packages disabled but both markers failed; will retry next boot"
exit 1
