# Amaze Co-Pilot Android app

This directory contains the Android head-unit companion app described in
[`../ANDROID_APP_PLAN.md`](../ANDROID_APP_PLAN.md) and
[`../ANDROID_UI_SPEC.md`](../ANDROID_UI_SPEC.md).

## Build in Android Studio

1. Open this `android/` directory in Android Studio.
2. Let Gradle sync. The project uses JDK 17, Android Gradle Plugin 8.7.3,
   Gradle 8.9, Kotlin 2.0.20, compile/target SDK 34, and min SDK 26.
3. Run the unit tests and a debug build:

   ```powershell
   .\gradlew.bat testDebugUnitTest assembleDebug
   ```

4. Install on the head unit with Android Studio, `adb install`, or by copying
   the APK to a USB stick and opening it with the head unit file manager.

## Developer options and ADB

On the head unit, enable Developer options (usually by tapping the build
number seven times in About), then enable USB debugging and/or wireless ADB
if offered by the unit firmware. The PC and head unit must be on the same
network for wireless ADB. Verify with:

```powershell
adb devices
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

## Signing

The app remains debug-signed through Phase A3. At the end of Phase A3,
create a local release keystore outside Git. Store only property references
in local Gradle configuration such as `~/.gradle/gradle.properties`; never
commit the keystore or passwords.

## Notes

- There is no AndroidX, Compose, Fragments, Navigation component, Room,
  coroutines, or Google Play Services dependency.
- USB serial support comes from `usb-serial-for-android` via JitPack.
- The committed `local.properties` is only for this workstation and is ignored.
