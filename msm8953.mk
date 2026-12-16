#
# Copyright (C) 2017-2019 The LineageOS Project
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

$(call inherit-product, vendor/lenovo/msm8953-common/msm8953-common-vendor.mk)

# Inherit from those products. Most specific first.
$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit.mk)
# build76: unified TB-8703F (WiFi-only APQ8053) + TB-8703N (LTE MSM8953) build.
# Inherit aosp_base.mk + telephony.mk directly (rather than full_base_telephony.mk)
# so handheld_core_hardware.xml does not conflict with tablet_core_hardware.xml;
# android.hardware.telephony.{gsm,cdma}.xml provide android.software.telecom and
# all telephony sub-features on TB-8703N (msm) and are stripped by move_files.sh
# on TB-8703F (apq).
$(call inherit-product, $(SRC_TARGET_DIR)/product/aosp_base.mk)
$(call inherit-product, $(SRC_TARGET_DIR)/product/telephony.mk)

# Keep no-SIM keyguard and default data roaming behavior from full_base_telephony.mk.
PRODUCT_VENDOR_PROPERTIES += \
    keyguard.no_require_sim=true \
    ro.com.android.dataroaming?=true

# build60 B60-01: AudioFX (org.lineageos.audiofx) is a phone-oriented effects
# app; its process is part of the Dolby/audio effects idle load. Exclude it
# before common_mobile_full.mk is inherited so PRODUCT_PACKAGES never gets it.
TARGET_EXCLUDES_AUDIOFX := true

# Inherit some common LineageOS stuff (full tablet with telephony/messaging/APNs).
$(call inherit-product, vendor/lineage/config/common_full_tablet.mk)

# Windows extensions
$(call inherit-product, $(SRC_TARGET_DIR)/product/window_extensions.mk)

TARGET_BOARD_PLATFORM := msm8953
TARGET_BOARD_SUFFIX := _64

# Device is a Tablet
PRODUCT_CHARACTERISTICS := tablet

# Android 15 VINTF: the LOS20-era device manifest lists many vendor HALs that
# are not part of the Android 15 framework compatibility matrix. Skip the
# build-time check (manual `checkvintf` verification is a bring-up TODO).
PRODUCT_ENFORCE_VINTF_MANIFEST_OVERRIDE := false

# Apex
PRODUCT_COMPRESSED_APEX := false

# Overlays
DEVICE_PACKAGE_OVERLAYS += $(LOCAL_PATH)/overlay
DEVICE_PACKAGE_OVERLAYS += $(LOCAL_PATH)/overlay-lineage

# Screen density
PRODUCT_AAPT_CONFIG := normal
PRODUCT_AAPT_PREF_CONFIG := xhdpi

# RRO (Runtime Resource Overlay)
PRODUCT_ENFORCE_RRO_TARGETS := *
PRODUCT_ENFORCE_RRO_EXCLUDED_OVERLAYS += $(LOCAL_PATH)/overlay/packages/apps/CarrierConfig

# Soong namespaces
PRODUCT_SOONG_NAMESPACES += \
    $(LOCAL_PATH) \
    hardware/lineage/interfaces/power-libperfmgr \
    hardware/google/pixel \
    hardware/google/interfaces
    
QCOM_SOONG_NAMESPACE := \
    $(LOCAL_PATH)/qcom-caf

# Permissions
# Tablet hardware features are declared via tablet_core_hardware.xml below;
# handheld_core_hardware.xml is omitted so it does not conflict with tablet
# core features. android.hardware.telephony.{cdma,gsm,ims}.xml are copied for
# LTE TB-8703N (androidboot.baseband=msm) and removed at flash time by
# configs/move_files.sh on WiFi-only TB-8703F (androidboot.baseband=apq).
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.hardware.audio.low_latency.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.audio.low_latency.xml \
    frameworks/native/data/etc/android.hardware.bluetooth.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.bluetooth.xml \
    frameworks/native/data/etc/android.hardware.bluetooth_le.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.bluetooth_le.xml \
    frameworks/native/data/etc/android.hardware.camera.flash-autofocus.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.camera.flash-autofocus.xml \
    frameworks/native/data/etc/android.hardware.camera.front.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.camera.front.xml \
    frameworks/native/data/etc/android.hardware.camera.full.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.camera.full.xml \
    frameworks/native/data/etc/android.hardware.camera.raw.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.camera.raw.xml \
    frameworks/native/data/etc/android.hardware.location.gps.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.location.gps.xml \
    frameworks/native/data/etc/android.hardware.opengles.aep.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.opengles.aep.xml \
    frameworks/native/data/etc/android.hardware.sensor.accelerometer.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.accelerometer.xml \
    frameworks/native/data/etc/android.hardware.sensor.compass.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.compass.xml \
    frameworks/native/data/etc/android.hardware.sensor.gyroscope.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.gyroscope.xml \
    frameworks/native/data/etc/android.hardware.sensor.light.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.light.xml \
    frameworks/native/data/etc/android.hardware.sensor.proximity.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.proximity.xml \
    frameworks/native/data/etc/android.hardware.sensor.stepcounter.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.stepcounter.xml \
    frameworks/native/data/etc/android.hardware.sensor.stepdetector.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.sensor.stepdetector.xml \
    frameworks/native/data/etc/android.hardware.telephony.cdma.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.telephony.cdma.xml \
    frameworks/native/data/etc/android.hardware.telephony.gsm.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.telephony.gsm.xml \
    frameworks/native/data/etc/android.hardware.telephony.ims.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.telephony.ims.xml \
    frameworks/native/data/etc/android.hardware.touchscreen.multitouch.jazzhand.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.touchscreen.multitouch.jazzhand.xml \
    frameworks/native/data/etc/android.hardware.usb.accessory.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.usb.accessory.xml \
    frameworks/native/data/etc/android.hardware.usb.host.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.usb.host.xml \
    frameworks/native/data/etc/android.hardware.vulkan.compute-0.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.vulkan.compute-0.xml \
    frameworks/native/data/etc/android.hardware.vulkan.level-0.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.vulkan.level-0.xml \
    frameworks/native/data/etc/android.hardware.vulkan.version-1_1.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.vulkan.version-1_1.xml \
    frameworks/native/data/etc/android.hardware.wifi.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.wifi.xml \
    frameworks/native/data/etc/android.hardware.wifi.direct.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.wifi.direct.xml \
    frameworks/native/data/etc/android.hardware.wifi.passpoint.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.hardware.wifi.passpoint.xml \
    frameworks/native/data/etc/android.software.app_widgets.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.app_widgets.xml \
    frameworks/native/data/etc/android.software.freeform_window_management.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.freeform_window_management.xml \
    frameworks/native/data/etc/android.software.ipsec_tunnels.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.ipsec_tunnels.xml \
    frameworks/native/data/etc/android.software.midi.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.midi.xml \
    frameworks/native/data/etc/android.software.opengles.deqp.level-2020-03-01.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.opengles.deqp.level.xml \
    frameworks/native/data/etc/android.software.print.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.print.xml \
    frameworks/native/data/etc/android.software.vulkan.deqp.level-2020-03-01.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/android.software.vulkan.deqp.level.xml

PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/android.software.freeform_window_management.xml:$(TARGET_COPY_OUT_SYSTEM)/etc/permissions/android.software.freeform_window_management.xml

# ANT
PRODUCT_PACKAGES += \
    AntHalService

# Audio
PRODUCT_PACKAGES += \
    android.hardware.audio@7.1-impl:32 \
    android.hardware.audio.effect@7.0-impl:32 \
    android.hardware.audio.service \
    android.hardware.soundtrigger@2.1-impl:32 \
    audio.primary.msm8953:32 \
    audio.r_submix.default \
    audio.usb.default \
    libaacwrapper \
    libaudio-resampler:32 \
    libqcomvisualizer:32 \
    libqcomvoiceprocessing:32 \
    libqcompostprocbundle:32 \
    sound_trigger.primary.msm8953:32

# Audio features
PRODUCT_PACKAGES += \
    libhfp:32 \
    libsndmonitor:32 \
    libspkrprot:32

# Audio configuration
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/qcom-caf/audio/configs/msm8953/audio_output_policy.conf:$(TARGET_COPY_OUT_VENDOR)/etc/audio_output_policy.conf \
    $(LOCAL_PATH)/qcom-caf/audio/configs/msm8953/audio_tuning_mixer.txt:$(TARGET_COPY_OUT_VENDOR)/etc/audio_tuning_mixer.txt \
    $(LOCAL_PATH)/qcom-caf/audio/configs/msm8953/sound_trigger_mixer_paths.xml:$(TARGET_COPY_OUT_VENDOR)/etc/sound_trigger_mixer_paths.xml \
    $(LOCAL_PATH)/qcom-caf/audio/configs/msm8953/sound_trigger_platform_info.xml:$(TARGET_COPY_OUT_VENDOR)/etc/sound_trigger_platform_info.xml

# Audio XML configuration files
PRODUCT_COPY_FILES += \
    frameworks/av/services/audiopolicy/config/audio_policy_volumes.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_policy_volumes.xml \
    frameworks/av/services/audiopolicy/config/bluetooth_audio_policy_configuration_7_0.xml:$(TARGET_COPY_OUT_VENDOR)/etc/bluetooth_audio_policy_configuration_7_0.xml \
    $(LOCAL_PATH)/configs/audio/default_volume_tables.xml:$(TARGET_COPY_OUT_VENDOR)/etc/default_volume_tables.xml \
    frameworks/av/services/audiopolicy/config/r_submix_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/r_submix_audio_policy_configuration.xml \
    frameworks/av/services/audiopolicy/config/usb_audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/usb_audio_policy_configuration.xml \
    $(LOCAL_PATH)/configs/audio/audio_effects.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_effects.xml \
    $(LOCAL_PATH)/configs/audio/audio_platform_info_intcodec.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_platform_info_intcodec.xml \
    $(LOCAL_PATH)/configs/audio/audio_policy_configuration.xml:$(TARGET_COPY_OUT_VENDOR)/etc/audio_policy_configuration.xml \
    $(LOCAL_PATH)/configs/audio/mixer_paths_mtp.xml:$(TARGET_COPY_OUT_VENDOR)/etc/mixer_paths_mtp.xml

# Bluetooth
PRODUCT_PACKAGES += \
    audio.bluetooth.default \
    android.hardware.bluetooth.audio-impl \
    android.hardware.bluetooth@1.0.vendor:64 \
    vendor.qti.hardware.btconfigstore@1.0.vendor:64 \
    vendor.qti.hardware.btconfigstore@2.0.vendor:64

 # Boot animation
TARGET_BOOTANIMATION_HALF_RES := true

# Camera
PRODUCT_PACKAGES += \
    android.frameworks.displayservice@1.0_32 \
    android.hardware.camera.common@1.0 \
    android.hardware.camera.device@3.3:64 \
    android.hardware.camera.device@3.4:64 \
    android.hardware.camera.device@3.5:64 \
    android.hardware.camera.provider@2.4 \
    android.hardware.camera.provider@2.4-impl:32 \
    android.hardware.camera.provider@2.4-service \
    android.hardware.camera.provider@2.5:64 \
    android.hardware.camera.provider@2.6:64 \
    vendor.qti.hardware.camera.device@1.0 

# Camera shim
PRODUCT_PACKAGES += \
    libcamshim

# Cgroup and task_profiles
# Custom vendor profiles: keep the legacy 4.9 v1 controllers (blkio/cpu/cpuset/
# memory/schedtune) usable while exposing the cgroup v2 hierarchy at
# /sys/fs/cgroup with the freezer file (cgroup.freeze) used by CachedAppOptimizer.
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/cgroups.json:$(TARGET_COPY_OUT_VENDOR)/etc/cgroups.json \
    $(LOCAL_PATH)/configs/task_profiles.json:$(TARGET_COPY_OUT_VENDOR)/etc/task_profiles.json

# ConfigStore
PRODUCT_PACKAGES += \
    disable_configstore

# Display
PRODUCT_PACKAGES += \
    android.hardware.graphics.allocator@2.0-impl:64 \
    android.hardware.graphics.allocator@2.0-service \
    android.hardware.graphics.composer@2.1-service \
    android.hardware.graphics.mapper@2.0-impl-2.1 \
    android.hardware.memtrack@1.0-impl \
    android.hardware.memtrack@1.0-service \
    gralloc.msm8953 \
    hwcomposer.msm8953 \
    libgralloc.system.qti \
    libqdMetaData.system \
    libtinyxml \
    libvulkan \
    memtrack.msm8953 \
    vendor.display.config@1.0.vendor \
    vendor.qti.hardware.display.mapper@2.0.vendor

# build60 B60-01 / build66: Dolby and AudioFX status.
# build66 restores the Dolby DMS HAL service, the dax-default.xml tuning and
# the audio_effects.xml <postprocess> hook (see the copy rule below and
# vendor/lenovo/msm8953-common/msm8953-common-vendor.mk, which also ships the
# v33 libstagefright_foundation compat library libdlbdsservice.so needs).
# AudioFX stays excluded (TARGET_EXCLUDES_AUDIOFX := true above). The
# MotoDolbyV3 / daxService client APKs stay out: no UI and no idle client load.
# The DMS HIDL libraries themselves stay because libdlbdsservice.so has a
# DT_NEEDED on vendor.dolby.hardware.dms@1.0.so, and libstagefrightdolby
# (decoder) stays.
# See vendor/lenovo/msm8953-common/msm8953-common-vendor.mk and vendor.prop.

# build66: Dolby DAP speaker tuning restored (DMS service + postprocess dap).
# MotoDolbyV3/daxService client APKs stay out: no UI and no idle client load.
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/dolby/dax-default.xml:$(TARGET_COPY_OUT_VENDOR)/etc/dolby/dax-default.xml

# DRM
PRODUCT_PACKAGES += \
    android.hardware.drm@1.4.vendor:64 \
    libprotobuf-cpp-lite-3.9.1-vendorcompat

PRODUCT_COPY_FILES += \
        $(LOCAL_PATH)/configs/gpfspath_oem_config.xml:$(TARGET_COPY_OUT_VENDOR)/etc/gpfspath_oem_config.xml

# Firmware patch
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/move_files.sh:install/bin/move_files.sh
    
# FM
PRODUCT_PACKAGES += \
    FM2 \
    libqcomfm_jni \
    qcom.fmradio

# Fwk-detect
PRODUCT_PACKAGES += \
    libqti_vndfwk_detect \
    libqti_vndfwk_detect.vendor \
    libvndfwk_detect_jni.qti \
    libvndfwk_detect_jni.qti.vendor

# Gatekeeper HAL
PRODUCT_PACKAGES += \
    android.hardware.gatekeeper@1.0-impl:64 \
    android.hardware.gatekeeper@1.0-service

# GPS & Network Location Provider
PRODUCT_PACKAGES += \
    P8NetworkLocation \
    privapp_whitelist_org.p8.location.network \
    android.hardware.gnss@2.1-impl-qti \
    android.hardware.gnss@2.1-service-qti \
    gps.conf \
    flp.conf \
    gnss_antenna_info.conf \
    gnss@2.0-base.policy \
    gnss@2.0-xtra-daemon.policy \
    gnss@2.0-xtwifi-client.policy \
    gnss@2.0-xtwifi-inet-agent.policy \
    libloc_pla_headers \
    liblocation_api_headers \
    libgps.utils_headers \
    liblocation_api \
    libgps.utils \
    libbatching \
    libgeofencing \
    libloc_core \
    libgnss

# Healthd
PRODUCT_PACKAGES += \
    android.hardware.health@2.1-impl:64 \
    android.hardware.health@2.1-impl.recovery \
    android.hardware.health@2.1-service

# HIDL
PRODUCT_PACKAGES += \
    android.hidl.base@1.0 \
    libhidltransport \
    libhidltransport.vendor \
    libhwbinder \
    libhwbinder.vendor

# IMS
PRODUCT_PACKAGES += \
    CarrierConfigOverlay \
    ims-ext-common \
    ims_ext_common.xml

# IMS shim 
PRODUCT_PACKAGES += \
    libims-shim

# Inherit several Android Go Configurations(Beneficial for everyone, even on non-Go devices)
PRODUCT_USE_PROFILE_FOR_BOOT_IMAGE := true
PRODUCT_DEX_PREOPT_BOOT_IMAGE_PROFILE_LOCATION := frameworks/base/boot/boot-image-profile.txt

# build59 / build70: default LineageOS (the ColorOS 15 port is retired and
# vendor/oplus was removed in build70). Nothing from ColorOS is inherited or
# built: no ColorOS launcher, Settings/SettingsIntelligence, WirelessSettings
# or SystemUI, no OPLUS boot jars, no SysSans fonts and no SchedAssistJni.
# Launcher3, Settings and SystemUI in the image are the LineageOS source
# modules.
#
# Jelly is removed at its source in vendor/lineage/config/common.mk. A
# PRODUCT_PACKAGES filter-out here would not work: inherited product list
# variables are expanded after this makefile is evaluated, so the inherited
# entries are not visible to $(filter-out) yet. The old AOSP Browser2 (added by
# build/make/target/product/handheld_product.mk through aosp_base.mk ->
# full_base.mk) is removed through Via's overrides property in
# prebuilts/apps/Android.bp; the Make module-overrides pass runs after product
# inheritance expansion. Result: Via is the only http/https VIEW handler.

# Preinstalled apps (build60/build61): Via and PinyinIME are system apps
# (/product/app); Douyin/Legado/Bilibili/LocalSend are copied to
# /system/etc/p8-preinstall and installed as user apps on first boot. Package
# names, versions, SHA-256 and the Via channel decision are recorded in
# prebuilts/apps/README.md.
$(call inherit-product, device/lenovo/msm8953-common/prebuilts/apps/apps.mk)

# build61: PinyinIME is a bundled system app with compressed JNI libraries in
# its APK. PackageManager does not extract those for a non-updated system app
# (isSystemApp && !isUpdatedSystemApp -> extractLibs=false); for this
# cluster-installed app its nativeLibraryDir is /product/app/PinyinIME/lib/arm64.
# Ship the uncompressed author libraries there so System.loadLibrary() works
# without re-signing the APK. The APK itself is copied byte-for-byte by the
# preprocessed android_app_import in prebuilts/apps/Android.bp.
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/prebuilts/apps/PinyinIME-libs/arm64/liben_data_bundle.so:$(TARGET_COPY_OUT_PRODUCT)/app/PinyinIME/lib/arm64/liben_data_bundle.so \
    $(LOCAL_PATH)/prebuilts/apps/PinyinIME-libs/arm64/libgnustl_shared.so:$(TARGET_COPY_OUT_PRODUCT)/app/PinyinIME/lib/arm64/libgnustl_shared.so \
    $(LOCAL_PATH)/prebuilts/apps/PinyinIME-libs/arm64/libhmm_gesture_hwr_zh.so:$(TARGET_COPY_OUT_PRODUCT)/app/PinyinIME/lib/arm64/libhmm_gesture_hwr_zh.so \
    $(LOCAL_PATH)/prebuilts/apps/PinyinIME-libs/arm64/libhwrword.so:$(TARGET_COPY_OUT_PRODUCT)/app/PinyinIME/lib/arm64/libhwrword.so \
    $(LOCAL_PATH)/prebuilts/apps/PinyinIME-libs/arm64/libpinyin_data_bundle.so:$(TARGET_COPY_OUT_PRODUCT)/app/PinyinIME/lib/arm64/libpinyin_data_bundle.so

# China network defaults (build59). SettingsProvider carries the first-boot
# defaults (frameworks/base/packages/SettingsProvider) so a freshly reset
# device has the captive-portal URLs before the first Wi-Fi validation, and
# init.p8.rc re-applies them as the shell user on every sys.boot_completed=1
# (covers dirty flashes and later resets). The script retries until the
# settings service answers.
# build60/build61: init.p8.rc also starts p8-preinstall, which installs the
# bundled Douyin/Legado/Bilibili/LocalSend APKs from /system/etc/p8-preinstall
# as user apps on first boot and enables the PinyinIME system app (see
# rootdir/etc/p8_preinstall.sh and prebuilts/apps/README.md).
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/rootdir/etc/init.p8.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/init.p8.rc \
    $(LOCAL_PATH)/rootdir/etc/p8_captive_portal.sh:$(TARGET_COPY_OUT_SYSTEM)/etc/p8_captive_portal.sh \
    $(LOCAL_PATH)/rootdir/etc/p8_preinstall.sh:$(TARGET_COPY_OUT_SYSTEM)/etc/p8_preinstall.sh \
    $(LOCAL_PATH)/rootdir/etc/p8_perf.sh:$(TARGET_COPY_OUT_SYSTEM)/etc/p8_perf.sh

# build60 B60-04/B60-07: lmkd tuning (initial values from
# p8-performance-plan.md; A/B against build59 with
# `logcat -b events -s am_kill` and `dumpsys meminfo` before keeping).
# zram itself is switched to lz4 in init.qcom.post_boot.sh.
# Stage 3 memory tuning: lower ART heap target utilization and enable
# per-app memcg (v1 /dev/memcg descriptor is present in configs/cgroups.json)
# so lmkd and AMS can use per-process memory.stat. The ART madvise size caps
# are overridden at runtime in init_msm8953.cpp because runtime_libart.mk
# defines them as non-optional PRODUCT_SYSTEM_PROPERTIES (duplicates fail
# post_process_props).
PRODUCT_PROPERTY_OVERRIDES += \
    ro.lmk.swap_free_low_percentage=20 \
    ro.lmk.thrashing_limit=60 \
    ro.lmk.kill_heaviest_task=true \
    ro.lmk.psi_partial_stall_ms=100 \
    ro.lmk.psi_complete_stall_ms=700 \
    ro.lmk.swap_util_max=90 \
    dalvik.vm.heaptargetutilization=0.8 \
    ro.config.per_app_memcg=true

# IPA Manager (active on MSM8953 LTE TB-8703N; stopped on APQ8053 TB-8703F in init.p8.rc)
PRODUCT_PACKAGES += \
    ipacm \
    IPACM_cfg.xml

# Keymaster HAL
PRODUCT_PACKAGES += \
    android.hardware.keymaster@3.0-impl:64 \
    android.hardware.keymaster@3.0-service

# Lights
PRODUCT_PACKAGES += \
    android.hardware.light-service.lenovo_msm8953

# LiveDisplay
PRODUCT_PACKAGES += \
    vendor.lineage.livedisplay@2.0-service-sdm

# Media
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/media/media_codecs_8953_v1.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs.xml \
    $(LOCAL_PATH)/configs/media/media_codecs_performance_8953_v1.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_performance.xml \
    $(LOCAL_PATH)/configs/media/media_profiles_V1_0.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_profiles_V1_0.xml \
    $(LOCAL_PATH)/configs/media/media_profiles_8953_v1.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_profiles_vendor.xml

PRODUCT_COPY_FILES += \
    frameworks/av/media/libstagefright/data/media_codecs_google_audio.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_google_audio.xml \
    frameworks/av/media/libstagefright/data/media_codecs_google_telephony.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_google_telephony.xml \
    frameworks/av/media/libstagefright/data/media_codecs_google_video.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_google_video.xml \
    frameworks/av/media/libstagefright/data/media_codecs_google_video_le.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_google_video_le.xml \
    frameworks/av/media/libstagefright/data/media_codecs_google_c2.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_google_c2.xml \
    frameworks/av/media/libstagefright/data/media_codecs_google_c2_audio.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_google_c2_audio.xml \
    frameworks/av/media/libstagefright/data/media_codecs_google_c2_video.xml:$(TARGET_COPY_OUT_VENDOR)/etc/media_codecs_google_c2_video.xml

PRODUCT_PACKAGES += \
    libavservices_minijail.vendor \
    libnbaio

# OMX
PRODUCT_PACKAGES += \
    libmm-omxcore \
    libOmxAacEnc \
    libOmxAmrEnc \
    libOmxCore \
    libOmxEvrcEnc \
    libOmxG711Enc \
    libOmxQcelp13Enc \
    libstagefrighthw \
    libstagefright_enc_common

# Power
PRODUCT_PACKAGES += \
    android.hardware.power@1.2.vendor \
    android.hardware.power-service.lineage-libperfmgr \
    libperfmgr

PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/powerhint.json:$(TARGET_COPY_OUT_VENDOR)/etc/powerhint.json

# Public libraries
PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/public.libraries.txt:$(TARGET_COPY_OUT_VENDOR)/etc/public.libraries.txt

# QMI
PRODUCT_PACKAGES += \
    libjson

# Ramdisk
PRODUCT_PACKAGES += \
    fstab.qcom \
    init.class_main.sh \
    init.msm.usb.configfs.rc \
    init.qcom.early_boot.sh \
    init.qcom.post_boot.sh \
    init.qcom.sensors.sh \
    init.qcom.rc \
    init.qcom.sh \
    init.qcom.usb.rc \
    init.recovery.qcom.rc \
    init.recovery.qcom.usb.rc \
    init.target.rc \
    ueventd.qcom.rc

# RIL
PRODUCT_PACKAGES += \
    android.hardware.radio@1.5.vendor:64 \
    android.hardware.radio.config@1.2.vendor:64 \
    android.hardware.radio.deprecated@1.0.vendor:64 \
    android.hardware.secure_element@1.2.vendor:64 \
    libprotobuf-cpp-full-3.9.1-vendorcompat \
    librmnetctl:64 \
    qti-telephony-hidl-wrapper \
    qti_telephony_hidl_wrapper.xml \
    qti-telephony-utils \
    qti_telephony_utils.xml

# Sensors
PRODUCT_PACKAGES += \
    android.hardware.sensors@1.0-impl:64 \
    android.hardware.sensors@1.0-service \
    libsensorndkbridge:64
    
# Speed profile services and wifi-service to reduce RAM and storage
PRODUCT_SYSTEM_SERVER_COMPILER_FILTER := speed-profile

# Tablet features
PRODUCT_COPY_FILES += \
    frameworks/native/data/etc/tablet_core_hardware.xml:$(TARGET_COPY_OUT_VENDOR)/etc/permissions/tablet_core_hardware.xml

# Thermal
PRODUCT_PACKAGES += \
    android.hardware.thermal-service.qti

PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/configs/thermal-engine.conf:$(TARGET_COPY_OUT_VENDOR)/etc/thermal-engine.conf

# Trust HAL
# (LineageOS 22.2 no longer ships vendor.lineage.trust@1.0-service)

# USB HAL
# TB-8703F uses Micro-USB (no Type-C / dual_role_usb nodes); use LineageOS
# 1.3-basic HAL so UsbPortManager reports a UFP/DEVICE port and Android 15
# Settings USB Preferences (MTP/PTP/RNDIS/MIDI) stay selectable when connected.
PRODUCT_PACKAGES += \
    android.hardware.usb@1.3-service.basic

# vndservicemanager
PRODUCT_PACKAGES += \
    vndservicemanager

# Vibrator
PRODUCT_PACKAGES += \
    vendor.qti.hardware.vibrator.service

PRODUCT_COPY_FILES += \
    vendor/qcom/opensource/vibrator/excluded-input-devices.xml:$(TARGET_COPY_OUT_VENDOR)/etc/excluded-input-devices.xml
    
# VNDK
# (libstdc++.vendor was removed in Android 15)

# Wifi
PRODUCT_PACKAGES += \
    android.hardware.wifi-service \
    android.system.net.netd@1.1.vendor:64 \
    libcld80211:64 \
    libwpa_client:64 \
    hostapd \
    libwifi-hal-qcom:64 \
    TetheringConfigOverlay \
    WifiOverlay \
    wpa_supplicant \
    wpa_supplicant.conf

PRODUCT_COPY_FILES += \
    $(LOCAL_PATH)/wifi/p2p_supplicant_overlay.conf:$(TARGET_COPY_OUT_VENDOR)/etc/wifi/p2p_supplicant_overlay.conf \
    $(LOCAL_PATH)/wifi/wpa_supplicant_overlay.conf:$(TARGET_COPY_OUT_VENDOR)/etc/wifi/wpa_supplicant_overlay.conf \
    $(LOCAL_PATH)/wifi/WCNSS_qcom_cfg.ini:$(TARGET_COPY_OUT_VENDOR)/etc/wifi/WCNSS_qcom_cfg.ini \
    $(LOCAL_PATH)/wifi/WCNSS_wlan_dictionary.dat:$(TARGET_COPY_OUT_VENDOR)/etc/wifi/WCNSS_wlan_dictionary.dat
