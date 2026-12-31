# Silo for Zidoo

This unofficial fork adds a native-player option to Silo Android TV. It installs as a separate application (org.siloserver.silo.zidoo) labeled Silo, so it does not overwrite the upstream package. Root access and firmware modification are not required.

## Hardware tested

- Zidoo Z9X (Android 9, ARMv7 application ABI).
- Zidoo Z9X Pro (Android 11, ARMv7 application ABI).

Testing covered original HTTP direct play over a Silo server, 4K HEVC, lossless surround passthrough, seeking, pause, resume, and saved watch progress. Dolby Vision and TrueHD Atmos were also demonstrated on the original Z9X. Other devices, firmware and media combinations are not yet qualified.

## Build

Use the repository's JDK and Android SDK requirements in the main README. Always build `assembleRelease`: it is the optimized build, with R8 code shrinking, resource shrinking and the packaged Baseline Profile. `assembleDebug` has none of the shrinking, so don't use it to judge performance.

Choose the signing key first. Android only updates an installed app when the new APK has the same signing certificate and a version code that isn't lower.

### Update for an installed release

The TV version code is `siloVersionCode * 2 + 1`, so 1005 becomes 2011. Raise `siloVersionCode` and `siloBuildNumber` for every release. The build number is shown in Settings and reported to the server.

| Release | siloVersionCode | siloBuildNumber | Installed version code |
|---|---|---|---|
| 0.1.1 | 1002 | 2 | 2005 |
| 0.1.2 | 1003 | 3 | 2007 |
| 0.1.3 | 1004 | 4 | 2009 |
| 0.1.4 | 1005 | 5 | 2011 |

Run this from the repository root in zsh. Gradle signs the APKs with the Zidoo release key. Keep the keystore and its password out of git.

    export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
    export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
    export SILO_RELEASE_KEYSTORE="$HOME/.silo-signing/zidoo-release.p12"
    export SILO_RELEASE_KEY_ALIAS="silo-zidoo"

    read -rs "SILO_RELEASE_KEYSTORE_PASSWORD?Keystore password: "
    echo
    export SILO_RELEASE_KEYSTORE_PASSWORD
    export SILO_RELEASE_KEY_PASSWORD="$SILO_RELEASE_KEYSTORE_PASSWORD"

    ./gradlew :androidTvApp:assembleRelease \
      -PzidooDev=true \
      -PsiloVersionName=0.1.4 \
      -PsiloVersionCode=1005 \
      -PsiloBuildNumber=5 \
      -PsiloReleaseChannel=sideload \
      -Dorg.gradle.jvmargs="-Xmx8g -Dfile.encoding=UTF-8" \
      --max-workers=2

Check the certificate before installing. The SHA-256 digest must be `ea9549aa0f7184d6312f5e630819e275782f07db5722dd6aac686b65bf08ea1a`.

    "$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --print-certs \
      androidTvApp/build/outputs/apk/release/androidTvApp-armeabi-v7a-release.apk

Don't sign the APK by hand with `apksigner`. By default it also writes an `.idsig` file, which can cause the incremental install described below.

### Debug-signed build for local testing

This is also optimized, but it can't update an installed release. Switching between the two means uninstalling, which erases Silo's login and settings.

    ./gradlew :androidTvApp:assembleRelease \
      -PzidooDev=true \
      -PallowDebugReleaseSigning=true \
      -PsiloReleaseChannel=dev \
      -Dorg.gradle.jvmargs="-Xmx8g -Dfile.encoding=UTF-8" \
      --max-workers=2

The APK is `androidTvApp/build/outputs/apk/release/androidTvApp-armeabi-v7a-release.apk`.

## Install

Install with `adb install -r`. `-s` selects the player by address. `adb` normally streams the APK, which is what you want.

If an `.idsig` file sits beside the APK, `adb` can choose an incremental install on the Z9X Pro (Android 11) instead. That leaves Silo running from an on-demand filesystem with none of its code compiled (`status=run-from-apk`). Playback struggled on the Z9X Pro after an install like that, and improved after a normal reinstall. The Gradle build above doesn't create that file, and `--no-incremental` below is a safeguard.

1. Stop playback, then confirm that you have the right player. The model is `Z9X PRO` for the Pro and `Z9X` for the original.

       adb connect DEVICE_IP:5555
       adb -s DEVICE_IP:5555 shell getprop ro.product.model

2. Install over the existing app. `-r` keeps the login and settings.

       adb -s DEVICE_IP:5555 install --no-incremental -r \
         androidTvApp/build/outputs/apk/release/androidTvApp-armeabi-v7a-release.apk

   If Android reports a signature mismatch or a version downgrade, stop and fix the build. Don't uninstall unless you mean to erase Silo's data.

3. Open Silo, wait for Home, then press the player's Home button and wait about 30 seconds. On Android 9 to 11, Silo compiles itself the first time it leaves the screen after an install. Doing this before the first film keeps the compile from running while the native player starts. Reopen Silo afterwards.

4. Check the result.

       adb -s DEVICE_IP:5555 shell dumpsys package org.siloserver.silo.zidoo | grep -E "versionName|versionCode|status="
       adb -s DEVICE_IP:5555 shell mount | grep incremental-fs
       adb -s DEVICE_IP:5555 logcat -d -s BaselineProfileCompiler

   Expect the new version, `status=speed-profile`, no output from the `mount` command, and `Compiled with the Baseline Profile` in the log. The status alone doesn't prove that the profile was used, so check the log too.

5. Play a large file for a minute, then pause, seek, go back and resume.

The normal build without -PzidooDev=true retains Silo's upstream app identity and behavior.

## Playback

Native playback is the default on supported Zidoo devices in the dedicated build. Switch back to Silo's Media3 player under Settings → Playback → Video player if needed.

Native playback uses a short-lived Silo-authorized original HTTP stream, not a direct NAS path. Silo negotiates delivery and rejects a transformed stream on the native route. The activity result and the device's loopback playback status API are used to save the position against the correct Silo session. Resume, Start Over and final watch-state updates are supported. Remote/cast, Watch Party and special queue handoffs retain their existing Media3 behavior.

Automatic next episode, intro/credits skipping and carrying explicit track selections into the native player are not yet implemented. The native player has its own audio/subtitle controls.

## Performance diagnostics

The first optimized build skips the startup animation, shortens navigation transitions, overlaps metadata/capability preparation, and journals the final stop before returning to the library. Server confirmation is tracked in the background, and subsequent playback/session-state reads wait for it.

    adb -s DEVICE_IP:5555 logcat -d -s SiloPerf SiloZidoo

native_intent_launched measures Silo's preparation before the handoff, not the first displayed frame. native_first_matching_status measures when the Zidoo status endpoint first identifies the matching session, not a frame timestamp. return_to_library measures from the native Activity result until Silo finishes its handoff screen. Do not include signed media URLs or authentication tokens in shared diagnostics.

The manufacturer firmware, system launcher, packages and services are unchanged by this fork.
