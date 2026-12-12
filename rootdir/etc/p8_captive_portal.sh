#!/system/bin/sh
# build59 / build70: China captive portal defaults.
#
# Runs on every sys.boot_completed=1 via init.p8.rc. Uses the same mechanism
# as `adb shell settings put global ...` (shell UID + WRITE_SECURE_SETTINGS),
# waits for SettingsProvider and retries writes when needed. Only writes a URL
# if the current value is empty, "null", or points to google.com / gstatic.com,
# so custom user overrides are preserved and redundant writes on subsequent
# boots are skipped.

TAG=p8_captive_portal
HTTP_URL=http://connect.rom.miui.com/generate_204
HTTPS_URL=https://connect.rom.miui.com/generate_204
FALLBACK_URL=http://wifi.vivo.com.cn/generate_204

# init services start with a minimal environment; make sure the shell can
# resolve settings/cmd/sleep/log.
PATH=/system/bin:/system/xbin
export PATH

log_msg() {
    /system/bin/log -t "$TAG" "$*"
}

# Wait up to 60 s for the settings shell command to answer.
ready=0
i=0
while [ "$i" -lt 30 ]; do
    if settings get --user 0 global captive_portal_http_url >/dev/null 2>&1; then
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

put_setting() {
    key="$1"
    value="$2"
    n=0
    while [ "$n" -lt 10 ]; do
        if settings put --user 0 global "$key" "$value" >/dev/null 2>&1; then
            return 0
        fi
        n=$((n + 1))
        sleep 2
    done
    log_msg "failed to set $key after retries"
    return 1
}

ensure_setting() {
    key="$1"
    value="$2"
    cur="$(settings get --user 0 global "$key" 2>/dev/null)"
    case "$cur" in
        ""|"null"|*google.com*|*gstatic.com*)
            put_setting "$key" "$value" || return 1
            applied=$((applied + 1))
            ;;
        *)
            ;;
    esac
    return 0
}

rc=0
applied=0
ensure_setting captive_portal_http_url "$HTTP_URL" || rc=1
ensure_setting captive_portal_https_url "$HTTPS_URL" || rc=1
ensure_setting captive_portal_fallback_url "$FALLBACK_URL" || rc=1

if [ "$rc" -eq 0 ]; then
    if [ "$applied" -gt 0 ]; then
        log_msg "captive portal URLs applied ($applied updated)"
    else
        log_msg "captive portal URLs already configured; skip"
    fi
else
    log_msg "one or more captive portal URLs failed"
fi
exit "$rc"
