# Framework entry points (activities, services, receivers) are kept by AGP from the manifest.
# usb-serial-for-android probes drivers by class; keep them.
-keep class com.hoho.android.usbserial.driver.** { *; }
