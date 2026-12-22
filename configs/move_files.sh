#!/sbin/sh
baseband=""
for e in $(cat /proc/cmdline); do
    case "$e" in
        androidboot.baseband=*)
            baseband=$(echo "$e" | cut -d":" -f 1 | cut -d"=" -f 2)
            ;;
    esac
done

# Move variant-specific GPU ZAP firmware (apq vs msm)
if [ -n "$baseband" ] && [ -d "/vendor/firmware/variant/$baseband" ]; then
    mv /vendor/firmware/variant/$baseband/* /vendor/firmware/
fi
rm -rf /vendor/firmware/variant

# On WiFi-only APQ8053 (TB-8703F, androidboot.baseband=apq), strip telephony
# hardware feature XMLs so PackageManager reports no telephony/telecom/data
# capability and PhoneSwitcher stays completely idle. On LTE MSM8953
# (TB-8703N / TB-8703X, androidboot.baseband=msm), keep all telephony XMLs.
if [ "$baseband" = "apq" ]; then
    rm -f /vendor/etc/permissions/android.hardware.telephony.cdma.xml \
          /vendor/etc/permissions/android.hardware.telephony.gsm.xml \
          /vendor/etc/permissions/android.hardware.telephony.ims.xml \
          /vendor/etc/init/qcrild.rc \
          /vendor/etc/init/init-qcril-data.rc
fi
