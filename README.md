# 40 Hz

Android app (Kotlin, no external deps) for 40 Hz sensory stimulation: sound, light and vibration, each switchable, all locked to one clock (the audio output).

- Modes: AM tone (carrier 400–1000 Hz, 100% sine-envelope modulation at 40 Hz) or click train (1 ms single-cycle 1 kHz click every 25 ms).
- Audio is generated sample by sample at 48 kHz: one 40 Hz cycle = exactly 1200 frames, timed by the frame counter, not by timers.
- Plays from a foreground service, so sound and vibration keep going with the screen off. Session timer defaults to 30 min.
- While the light screen shows at 120 Hz, the display's vsync grid is the master clock: every 40 Hz cycle is the same 3 frames and the audio (and haptics) phase-lock to it. The panel runs slightly fast (120.2-120.3 Hz measured), so the stimulus is then ~40.06-40.1 Hz; with the light closed the audio is exactly 40.000 Hz.
- Phase 0 of each cycle is the peak for every output: AM envelope maximum, click, centre of the haptic burst, brightest frame.
- Light: full-screen yantra (interlocking triangles, lotus rings, gated square, outward ripples) in a complementary palette: orange/blue, purple/yellow or red/green, chosen on the main screen or the tap menu and remembered. Optional stereokinetic 3D depth (on by default): each layer is offset in proportion to its depth (frame 0, bindu 1) and the offset orbits the centre at 0.15/0.3/0.5 rev/s with 6/10/15 % of the yantra radius, layers translating without turning, so the flat yantra reads as a cone or tunnel. Requests 120 Hz so one 40 Hz cycle is exactly 3 frames. Each frame draws the 40 Hz phase that the audio clock will be at when that frame reaches the screen (Choreographer expected presentation time). Modes: max (default: one frame per cycle floods the whole screen with saturated colour at full brightness, yantra drawn in the complement, two frames black; Red/Green floods green with a sky-blue figure to keep red out of a full-field strobe), flash (smooth luminance pulse), strobe (1 frame on, 2 off), swap (orange/blue exchange), gentle (luminance-matched orange/blue). A photosensitivity warning must be accepted before light is first used.
- Vibration: haptic-coupled audio (a haptic channel in the same AudioTrack), so it is sample-locked to the sound: 12.5 ms bursts of 160 Hz every 25 ms. Falls back to a vibrator waveform on phones without haptic playback (not truly 40 Hz on the Pixel 9; see below).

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

Extra test flags for that intent: `--ez sound true|false --ez vibe true|false --ez light true|false --es lightmode max|flash|strobe|swap|gentle --es palette orange_blue|purple_yellow|red_green --ez probe true` (accelerometer measurement of the vibration) `--ez forcewave true` (use the vibrator-waveform fallback) `--ez ackwarning true` (accept the photosensitivity warning for yourself).

The `timing:` lines report the rate at which the output actually consumes frames (from `AudioTrack.getTimestamp`) and the resulting stimulation frequency.

`light:` lines give the display rate, frame intervals and how far each frame's 40 Hz phase step deviates from exactly 1/3 cycle. `vibe probe:` lines give the vibration's 40 Hz pulse depth, its frequency and its lag behind the audio clock.

## Measured on a Pixel 9 (GrapheneOS, Android 16)

- Sound: output clock 48000 ± 1 frames/s, so 40.000 Hz; 0 underruns.
- Light: 120.18 fps, 0 late frames; phase step error mean −0.01 ms, SD 0.2 ms; actual presentation times (SurfaceFlinger) match the expected ones within 0.04 ms.
- Vibration (haptic audio): envelope at 40.00 Hz, pulse depth ~0.8, lag vs audio stable within ±0.35 ms per 5 s.
- Vibration (vibrator waveform fallback): peak near 38.2 Hz, pulse depth < 0.1, i.e. not a usable 40 Hz.
- Android mutes app vibration that is running when the screen turns off; the service recreates the track 0.5 s after screen-off, and vibration continues.
- Display as master (60 s, sound + vibration + strobe): 2795 of 2803 cycles identical (1 reference, 7 containing a dropped frame); audio lock error mean 0.1-0.5 ms, max 3.8 ms; 0 underruns; vibration envelope at 40.08-40.11 Hz, matching the display-derived rate.
- Max mode on-frame vs Strobe on-frame (screenshots, mean relative luminance / share of screen lit): Orange/Blue 0.353 / 100 % vs 0.038 / 17 %; Purple/Yellow 0.679 / 100 % vs 0.053 / 17 %; Red/Green 0.663 / 100 % vs 0.055 / 22 %. 60 s Max run with sound and vibration: 119-120 fps, 2592 of 2602 cycles identical (9 with a dropped frame), audio lock error mean 0.1-0.2 ms, 0 underruns.
- Max mode with 3D depth on, 30 s with sound and vibration: 119.7-120.4 fps (115 in the window where the session ended), 1191 of 1195 cycles identical (3 with a dropped frame).
