# 40 Hz

Android app (Kotlin, no external deps) that plays 40 Hz auditory stimulation.

- Modes: AM tone (carrier 400–1000 Hz, 100% sine-envelope modulation at 40 Hz) or click train (1 ms single-cycle 1 kHz click every 25 ms).
- Audio is generated sample by sample at 48 kHz: one 40 Hz cycle = exactly 1200 frames, timed by the frame counter, not by timers.
- Plays from a foreground service, so it keeps going with the screen off. Session timer defaults to 30 min.

## Build and install

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
~/Library/Android/sdk/platform-tools/adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Timing check on the device

```bash
adb shell am start -n dev.fortyhz/.MainActivity --ez autostart true --es mode am --ef minutes 1.0 --ei volume 20
adb logcat -s FortyHz
```

The `timing:` lines report the rate at which the output actually consumes frames (from `AudioTrack.getTimestamp`) and the resulting stimulation frequency.
