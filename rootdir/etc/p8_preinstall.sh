#!/system/bin/sh
# build60/build61/build62/build63/build64: first-boot provisioning.
# build65: Magisk manager removed from the image (boot-level root enters 900e
# on this locked bootloader); this script no longer installs or upgrades it.
#
# User apps (shipped as raw APKs in /system/etc/p8-preinstall/ by prebuilt_etc
# modules and installed with `pm install -r --user 0`):
#   Douyin, Legado, Bilibili (build60), LocalSend (build61), Sonify (build64)
# They become /data/app user apps: the user can update or uninstall them, and
# they are not scanned from the system image.
#
# System apps (already in /product/app):
#   Via (browser role) and PinyinIME (build61, yvfng Google Pinyin mod).
# PinyinIME only needs `ime enable`: this script never writes
# default_input_method, so a clean boot keeps AOSP LatinIME
# (com.android.inputmethod.latin/.LatinIME). The build65 one-shot default-IME
# repair was removed in build68; the user can switch IME freely.
#
# build62 P0-4: the install marker is now p8_preinstall_done_v2 and every app
# has its own ever-installed marker (Settings.Global.p8_pkg_<package> and
# /data/local/tmp/p8_pkg_<package>). The old single p8_preinstall_done marker
# made a dirty flash over build60 skip all new work.
#
# Per-package semantics:
#   - marker set -> never install again, even if the user uninstalled the app
#     (uninstall is final; it is not resurrected);
#   - marker absent and app already installed -> seed the marker without
#     reinstalling, preserving the user's updated version;
#   - marker absent and app missing -> install it, then write the marker only
#     after the package is actually listed by pm.
# Dirty-flash migration from build60/build61 (old p8_preinstall_done present,
# no per-package markers): a missing Douyin/Legado/Bilibili is treated as a
# user uninstall and gets a marker without reinstalling; LocalSend is new in
# the build61+ preinstall list, so it is installed if missing. A clean flash
# (no old marker) installs all four.
#
# The IME marker p8_ime_enabled is independent: if enabling fails it is retried
# on later boots, and once enabled it is never re-enabled (so a user who
# disables PinyinIME keeps it disabled). The build65 one-shot default-IME
# repair was removed in build68.

TAG=p8_preinstall
MARKER_KEY=p8_preinstall_done_v3
MARKER_FILE=/data/local/tmp/p8_preinstall_done_v3
V1_MARKER_KEY=p8_preinstall_done
V1_MARKER_FILE=/data/local/tmp/p8_preinstall_done
PKG_MARKER_PREFIX=p8_pkg_
IME_MARKER_KEY=p8_ime_enabled
IME_MARKER_FILE=/data/local/tmp/p8_ime_enabled
NLP_PERM_KEY=p8_nlp_perms_v1
NLP_PERM_FILE=/data/local/tmp/p8_nlp_perms_v1
NLP_PKG=org.p8.location.network
PREINSTALL_DIR=/system/etc/p8-preinstall
PINYIN_PKG=com.google.android.inputmethod.pinyin
PINYIN_IME=$PINYIN_PKG/.PinyinIME
# pkg:apk:is_new (1 = introduced after build60's preinstall list, so a dirty
# flash may install it even if it is currently missing).
PACKAGES="
com.ss.android.ugc.aweme:Douyin.apk:0
io.legado.app.release:Legado.apk:0
com.bilibili.bilithings:Bilibili.apk:0
org.localsend.localsend_app:LocalSend.apk:1
com.sonify.music:Sonify.apk:1
wangdaye.com.geometricweather:GeometricWeather.apk:1
com.rifsxd.ksunext:KernelSUNext.apk:1
"

PATH=/system/bin:/system/xbin
export PATH

log_msg() {
    /system/bin/log -t "$TAG" "$*"
}

pkg_installed() {
    /system/bin/pm list packages --user 0 2>/dev/null | grep -qxF "package:$1"
}

pkg_marker_set() {
    key="${PKG_MARKER_PREFIX}$1"
    [ "$(/system/bin/settings get --user 0 global "$key" 2>/dev/null)" = "1" ] \
        || [ -f "/data/local/tmp/$key" ]
}

set_pkg_marker() {
    key="${PKG_MARKER_PREFIX}$1"
    s_rc=0
    /system/bin/settings put --user 0 global "$key" 1 >/dev/null 2>&1 || s_rc=1
    f_rc=0
    : > "/data/local/tmp/$key" 2>/dev/null || f_rc=1
    if [ "$s_rc" -ne 0 ] && [ "$f_rc" -ne 0 ]; then
        log_msg "WARNING: could not persist marker for $1"
        return 1
    fi
    return 0
}

# Wait for SettingsProvider (up to 60 s); `settings get` returns "null" when
# the key is absent, which is fine.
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

# build70: early short-circuit on subsequent boots once both the IME marker and
# the v2 preinstall marker are set, avoiding redundant `pm list` + `settings put`.
ime_done=0
if [ "$(/system/bin/settings get --user 0 global "$IME_MARKER_KEY" 2>/dev/null)" = "1" ] \
        || [ -f "$IME_MARKER_FILE" ]; then
    ime_done=1
fi
preinstall_done=0
if [ "$(/system/bin/settings get --user 0 global "$MARKER_KEY" 2>/dev/null)" = "1" ] \
        || [ -f "$MARKER_FILE" ]; then
    preinstall_done=1
fi
nlp_perms_done=0
if [ "$(/system/bin/settings get --user 0 global "$NLP_PERM_KEY" 2>/dev/null)" = "1" ] \
        || [ -f "$NLP_PERM_FILE" ]; then
    nlp_perms_done=1
fi
if [ "$ime_done" -eq 1 ] && [ "$preinstall_done" -eq 1 ] && [ "$nlp_perms_done" -eq 1 ]; then
    log_msg "already provisioned; skip"
    exit 0
fi

# build77: Ensure built-in P8NetworkLocation holds runtime location permissions
# on both clean and dirty flashes (DefaultPermissionGrantPolicy may not re-run
# on dirty flashes when ro.build.fingerprint is unchanged).
if [ "$nlp_perms_done" -ne 1 ]; then
    if pkg_installed "$NLP_PKG"; then
        if /system/bin/pm grant --user 0 "$NLP_PKG" android.permission.ACCESS_FINE_LOCATION >/dev/null 2>&1 \
                && /system/bin/pm grant --user 0 "$NLP_PKG" android.permission.ACCESS_COARSE_LOCATION >/dev/null 2>&1 \
                && /system/bin/pm grant --user 0 "$NLP_PKG" android.permission.ACCESS_BACKGROUND_LOCATION >/dev/null 2>&1; then
            log_msg "granted location permissions to $NLP_PKG"
            /system/bin/settings put --user 0 global "$NLP_PERM_KEY" 1 >/dev/null 2>&1 || true
            : > "$NLP_PERM_FILE" 2>/dev/null || true
        else
            log_msg "WARNING: failed granting location permissions to $NLP_PKG; will retry next boot"
        fi
    fi
fi

# build61: PinyinIME is a system app; enable it once, but never set
# default_input_method here. On a clean boot AOSP LatinIME is already the
# default. (The build65 one-shot default-IME repair was removed in build68.)
if [ "$(/system/bin/settings get --user 0 global "$IME_MARKER_KEY" 2>/dev/null)" != "1" ] \
        && [ ! -f "$IME_MARKER_FILE" ]; then
    if pkg_installed "$PINYIN_PKG"; then
        ime_ok=0
        n=0
        while [ "$n" -lt 3 ]; do
            if /system/bin/ime enable "$PINYIN_IME"; then
                log_msg "enabled IME $PINYIN_IME (default IME unchanged)"
                ime_ok=1
                break
            fi
            n=$((n + 1))
            log_msg "ime enable failed for $PINYIN_IME (attempt $n); retrying"
            sleep 3
        done
        if [ "$ime_ok" -eq 1 ]; then
            /system/bin/settings put --user 0 global "$IME_MARKER_KEY" 1 >/dev/null 2>&1 || true
            : > "$IME_MARKER_FILE" 2>/dev/null || true
        else
            log_msg "PinyinIME could not be enabled; will retry next boot"
        fi
    else
        log_msg "PinyinIME package not found; skip ime enable"
    fi
fi

# Detect the build60/build61 single marker for the dirty-flash migration.
v1_marker=0
if [ "$(/system/bin/settings get --user 0 global "$V1_MARKER_KEY" 2>/dev/null)" = "1" ] \
        || [ -f "$V1_MARKER_FILE" ]; then
    v1_marker=1
fi

install_apk() {
    apk="$PREINSTALL_DIR/$1"
    pkg="$2"
    if [ ! -f "$apk" ]; then
        log_msg "apk not bundled ($apk); skipping $pkg"
        return 2
    fi
    n=0
    while [ "$n" -lt 3 ]; do
        if /system/bin/pm install -r --user 0 "$apk"; then
            log_msg "installed $pkg"
            return 0
        fi
        n=$((n + 1))
        log_msg "install failed for $pkg (attempt $n); retrying"
        sleep 5
    done
    log_msg "giving up on $pkg"
    return 1
}

rc=0
installed_any=0
for entry in $PACKAGES; do
    pkg=${entry%%:*}
    rest=${entry#*:}
    apk=${rest%%:*}
    is_new=${rest##*:}

    # Installed apps: keep them without reinstalling. A marker does not block
    # anything here; uninstall (package absent) remains final below.
    if pkg_installed "$pkg"; then
        log_msg "$pkg already present; seed marker without reinstall"
        set_pkg_marker "$pkg" || rc=1
        continue
    fi

    if pkg_marker_set "$pkg"; then
        log_msg "marker present; keep $pkg (uninstall is final)"
        continue
    fi

    if [ "$v1_marker" -eq 1 ] && [ "$is_new" -ne 1 ]; then
        # Dirty flash from build60/build61: this app was in the old preinstall
        # list but is now missing, so the user uninstalled it. Seed the marker
        # so it is not resurrected, but do not install it.
        log_msg "$pkg missing under old marker; treat as user uninstall, seed marker"
        set_pkg_marker "$pkg" || rc=1
        continue
    fi

    install_apk "$apk" "$pkg"
    inst_rc=$?
    if [ "$inst_rc" -eq 0 ]; then
        installed_any=1
        if pkg_installed "$pkg"; then
            set_pkg_marker "$pkg" || rc=1
        else
            log_msg "package missing after install: $pkg; marker not set"
            rc=1
        fi
    elif [ "$inst_rc" -eq 2 ]; then
        set_pkg_marker "$pkg" || rc=1
    else
        rc=1
    fi
done

# Verify every package has an ever-installed marker before writing the v2
# aggregate marker. A failed install leaves its marker unset, so the next boot
# retries only that package.
all_marked=1
for entry in $PACKAGES; do
    pkg=${entry%%:*}
    pkg_marker_set "$pkg" || all_marked=0
done

if [ "$rc" -ne 0 ] || [ "$all_marked" -ne 1 ]; then
    log_msg "provisioning incomplete (rc=$rc all_marked=$all_marked); will retry next boot"
    exit 1
fi

# build60 B60-06 / build70: dex2oat the freshly installed startup-facing user
# apps with the speed-profile filter (rather than full `speed` AOT, to avoid
# bloating the 16GB /data partition with large user-app OAT images). Best
# effort; the ART service may reject the shell UID - the report documents the
# manual `adb shell cmd package compile` fallback.
# LocalSend is not precompiled: it is a large Flutter APK and not startup
# critical, so it is left to the background dexopt job.
if [ "$installed_any" -eq 1 ]; then
    for pkg in com.ss.android.ugc.aweme io.legado.app.release com.bilibili.bilithings; do
        if pkg_installed "$pkg"; then
            /system/bin/pm compile -m speed-profile -f "$pkg" >/dev/null 2>&1 \
                || log_msg "pm compile failed for $pkg (shell permission?)"
        fi
    done
fi

settings_rc=0
/system/bin/settings put --user 0 global "$MARKER_KEY" 1 || settings_rc=1
file_rc=0
: > "$MARKER_FILE" 2>/dev/null || file_rc=1
if [ "$settings_rc" -eq 0 ] || [ "$file_rc" -eq 0 ]; then
    log_msg "preinstall complete; v2 marker set (settings=$settings_rc file=$file_rc)"
    exit 0
fi
log_msg "installs done but both v2 markers failed; will retry next boot"
exit 1
