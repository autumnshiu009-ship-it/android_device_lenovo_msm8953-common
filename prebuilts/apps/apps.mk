# build60/build61/build63/build64: preinstalled third-party apps.
# build65: Magisk manager removed from the image (owner decision; boot-level
# root enters 900e on this locked bootloader). The APK file stays in this
# directory only for the optional host-side boot-artifact script; it is not
# copied into /system and not installed.
#
# Inherited from device/lenovo/msm8953-common/msm8953.mk.
#
#   Via        mark.via                       7.5.0 (20261125)  system app, browser
#   PinyinIME  com.google.android.inputmethod.pinyin  4.5.2魔改版v1.7.0-arm64-v8a
#                                                                system app, IME
#   Douyin     com.ss.android.ugc.aweme       9.9.1504          user app preinstall
#   Legado     io.legado.app.release          3.24.022412       user app preinstall
#   Bilibili   com.bilibili.bilithings        2.7.20            user app preinstall
#   LocalSend  org.localsend.localsend_app    1.19.0            user app preinstall
#   Sonify     com.sonify.music               0.3.0 (22)        user app preinstall (build96)
#   (Magisk was a user app preinstall in build63/64; removed in build65.)
#
# Via and PinyinIME are android_app_import modules (product/app). The other
# five are prebuilt_etc modules that copy the APKs to /system/etc/p8-preinstall/;
# the p8-preinstall init service runs `pm install -r --user 0` on first boot
# after a factory reset, so they become /data/app user apps
# (updatable/uninstallable, not system apps). PinyinIME is a system app and is
# only enabled (never made default) by p8_preinstall.sh (the build65 default-IME
# repair was removed in build68). See
# prebuilts/apps/README.md for hashes, signatures and the PinyinIME native
# library layout.

PRODUCT_PACKAGES += \
    Via \
    PinyinIME \
    p8_preinstall_Douyin \
    p8_preinstall_Legado \
    p8_preinstall_Bilibili \
    p8_preinstall_LocalSend \
    p8_preinstall_Sonify \
    p8_preinstall_GeometricWeather \
    p8_preinstall_KernelSUNext
