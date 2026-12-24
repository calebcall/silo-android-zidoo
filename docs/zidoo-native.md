# Silo for Zidoo

This unofficial fork adds a native-player option to Silo Android TV. It installs as a separate application (org.siloserver.silo.zidoo) labeled Silo, so it does not overwrite the upstream package. Root access and firmware modification are not required.

## Hardware tested

- Zidoo Z9X (Android 9, ARMv7 application ABI).
- Zidoo Z9X Pro (Android 11, ARMv7 application ABI).

Testing covered original HTTP direct play over a Silo server, 4K HEVC, lossless surround passthrough, seeking, pause, resume, and saved watch progress. Dolby Vision and TrueHD Atmos were also demonstrated on the original Z9X. Other devices, firmware and media combinations are not yet qualified.

## Build for local testing

Use the repository's JDK and Android SDK requirements in the main README. The optimized release uses R8 and resource shrinking.

    ./gradlew :androidTvApp:assembleRelease \
      -PzidooDev=true \
      -PallowDebugReleaseSigning=true \
      -PsiloReleaseChannel=dev \
      -Dorg.gradle.jvmargs="-Xmx8g -Dfile.encoding=UTF-8" \
      --max-workers=2

The ARMv7 APK is at androidTvApp/build/outputs/apk/release/androidTvApp-armeabi-v7a-release.apk. Install with ADB into an authorized device or sideload it. The debug-sign flag is for local testing only; use a dedicated stable signing key and increasing version codes for public releases.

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
