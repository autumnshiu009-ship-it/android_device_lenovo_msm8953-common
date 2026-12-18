/*
   Copyright (c) 2016, The CyanogenMod Project
   Redistribution and use in source and binary forms, with or without
   modification, are permitted provided that the following conditions are
   met:
    * Redistributions of source code must retain the above copyright
      notice, this list of conditions and the following disclaimer.
    * Redistributions in binary form must reproduce the above
      copyright notice, this list of conditions and the following
      disclaimer in the documentation and/or other materials provided
      with the distribution.
    * Neither the name of The Linux Foundation nor the names of its
      contributors may be used to endorse or promote products derived
      from this software without specific prior written permission.
   THIS SOFTWARE IS PROVIDED "AS IS" AND ANY EXPRESS OR IMPLIED
   WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF
   MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NON-INFRINGEMENT
   ARE DISCLAIMED.  IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS
   BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
   CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
   SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR
   BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY,
   WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE
   OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN
   IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */

#include <fcntl.h>
#include <stdlib.h>
#include <string>
#include <sys/sysinfo.h>

#include <android-base/properties.h>

#include "vendor_init.h"
#include "property_service.h"
#include "log/log.h"

#define _REALLY_INCLUDE_SYS__SYSTEM_PROPERTIES_H_
#include <sys/_system_properties.h>

char const *heapgrowthlimit;
char const *heaptargetutilization;
char const *heapminfree;
char const *heapmaxfree;

void check_device()
{
    struct sysinfo sys;

    sysinfo(&sys);

    if (sys.totalram > 2048ull * 1024 * 1024) {
        // 3GB/4GB RAM (TB-8703F / TB-8703N)
        heapgrowthlimit = "256m";
        // Stage 3 memory tuning: keep more free heap headroom.
        heaptargetutilization = "0.8";
        heapminfree = "4m";
        heapmaxfree = "8m";
    } else {
        // from phone-xhdpi-2048-dalvik-heap.mk
        heapgrowthlimit = "192m";
        heaptargetutilization = "0.8";
        heapminfree = "512k";
        heapmaxfree = "8m";
   }
}

void property_override(char const prop[], char const value[], bool add = true)
{
    auto pi = (prop_info *) __system_property_find(prop);

    if (pi != nullptr) {
        __system_property_update(pi, value, strlen(value));
    } else if (add) {
        __system_property_add(prop, strlen(prop), value, strlen(value));
    }
}

void set_avoid_gfxaccel_config() {
    struct sysinfo sys;
    sysinfo(&sys);

    if (sys.totalram <= 2048ull * 1024 * 1024) {
        // Reduce memory footprint on 2GB variants only; keep high-end gfx on 3GB/4GB P8.
        property_override("ro.config.avoid_gfx_accel", "true");
    }
}

void configure_variant_by_baseband() {
    const std::string baseband = android::base::GetProperty("ro.boot.baseband", "");

    if (baseband == "apq") {
        // WiFi-only APQ8053 (TB-8703F): disable cellular/IMS/CNE/DPM/netmgrd
        // defaults before zygote starts; init.p8.rc also enforces persist.*
        // and stops any modem daemons after post-fs-data.
        property_override("ro.vendor.use_data_netmgrd", "false");
        property_override("ro.vendor.radio.noril", "yes");
        // Standard AOSP/QTI radio bring-up gate: no RIL/IRadio clients on APQ.
        property_override("ro.radio.noril", "yes");
        property_override("service.qti.ims.enabled", "0");
        property_override("vendor.service.qti.ims.enabled", "0");
        property_override("persist.radio.multisim.config", "none");
        property_override("persist.data.netmgrd.qos.enable", "false");
        property_override("persist.vendor.data.mode", "disabled");
        property_override("persist.vendor.cne.feature", "0");
        property_override("persist.vendor.dpm.feature", "0");
        property_override("persist.vendor.dpmhalservice.enable", "0");
        property_override("persist.vendor.data.iwlan.enable", "false");
        property_override("persist.dbg.volte_avail_ovr", "0");
        property_override("persist.dbg.vt_avail_ovr", "0");
        property_override("persist.dbg.wfc_avail_ovr", "0");
    } else if (baseband == "msm") {
        // LTE MSM8953 (TB-8703N / TB-8703X): report TB-8703N model/BT name
        // and keep all cellular/IMS/CNE/DPM/IPA properties enabled.
        const char* model_props[] = {
            "ro.product.model",
            "ro.product.system.model",
            "ro.product.system_ext.model",
            "ro.product.product.model",
            "ro.product.vendor.model",
            "ro.product.odm.model",
        };
        for (const char* prop : model_props) {
            property_override(prop, "Lenovo TB-8703N");
        }
        property_override("bluetooth.device.default_name", "Lenovo TB8703N");
    }
}

void vendor_load_properties()
{
    check_device();
    set_avoid_gfxaccel_config();
    configure_variant_by_baseband();

    property_override("dalvik.vm.heapstartsize", "8m");
    property_override("dalvik.vm.heapgrowthlimit", heapgrowthlimit);
    property_override("dalvik.vm.heapsize", "512m");
    property_override("dalvik.vm.heaptargetutilization", heaptargetutilization);
    property_override("dalvik.vm.heapminfree", heapminfree);
    property_override("dalvik.vm.heapmaxfree", heapmaxfree);
    // Stage 3 memory tuning: cap ART MADV_WILLNEED read-ahead for
    // odex/vdex/art files. runtime_libart.mk sets these as non-optional
    // PRODUCT_SYSTEM_PROPERTIES, so they cannot be overridden in build.prop
    // without a duplicate-property error; override them at boot before zygote
    // starts instead.
    property_override("dalvik.vm.madvise.vdexfile.size", "26214400");
    property_override("dalvik.vm.madvise.odexfile.size", "52428800");
    property_override("dalvik.vm.madvise.artfile.size", "26214400");
    // build83: runtime_libart.mk defaults minidebuginfo to true as non-optional
    // PRODUCT_SYSTEM_PROPERTIES; disable it at boot instead of duplicating it in system.prop.
    property_override("dalvik.vm.minidebuginfo", "false");
    property_override("dalvik.vm.dex2oat-minidebuginfo", "false");
}
