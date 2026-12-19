# build92: built-in Lawnchair Quickstep launcher (replaces Trebuchet).
# Modules are defined in Android.bp; the app overrides TrebuchetQuickStep,
# TrebuchetQuickStepGo and TrebuchetOverlay so only Lawnchair remains as the
# HOME activity (RoleManager falls back to it automatically).

PRODUCT_PACKAGES += \
    Lawnchair \
    privapp_whitelist_app.lawnchair.nightly \
    hiddenapi_whitelist_app.lawnchair.nightly
