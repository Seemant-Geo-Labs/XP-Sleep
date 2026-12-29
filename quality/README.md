# Verifying XP-Sleep

Use a disposable Android emulator. Tests create records, change preferences, grant notification access, ring real alarms, play sounds and dismiss alarms. Keep personal data and other scheduled alarms off the device. Use a low, audible media and alarm volume. Turn off host microphone input for tests with synthetic audio.

## Build and run

Use JDK 17, Android SDK Platform 36, Platform Tools and Python 3.11 or later. Run commands from the project root. Replace `./gradlew` with `.\gradlew.bat` in PowerShell. Put `adb` on `PATH` or set `ANDROID_HOME`. Replace the example emulator serial and AVD name with your own.

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest -Pcoverage=true
python quality/emulator.py --serial emulator-5576 --avd XP_Sleep_API36 --coverage --quiet-audio
./gradlew :app:combinedCoverage -Pcoverage=true
python quality/metrics.py coverage
```

The runner checks the emulator name and serial, then compares the SHA-256 digest of each installed APK with its local file. It expects a single APK for the app and one for the tests. `--quiet-audio` temporarily limits the emulator’s media and alarm volumes to 1 and restores them on exit.

On Android 16, the runner waits for Android to deliver boot and package broadcasts. On a freshly booted Android 8 emulator with automatic time enabled, it also checks for a second network clock update. A clock change during the lost-playback test can restart the original alarm before the backup comes due. If the image lacks a simulated modem, start the tests after two minutes of emulator uptime.

The runner writes the instrumentation log to `build/reports/device.txt` and Android execution data to `build/device.ec`. Keep the source, build options and APKs unchanged between the JVM and device runs. The combined report checks the debug APK fingerprint. If JaCoCo reports a class mismatch, rebuild and rerun both suites. The HTML report is at `app/build/reports/combinedCoverage/index.html`.

On memory-constrained hosts, add `--shards 12` to the full emulator command. AndroidJUnitRunner splits the suite across 12 successive processes. If a process stops, inspect the failed shard in `build/device-shards/` and restore the test device’s journal, alarms, permissions and volumes. Repeat the same command with `--resume` to retry unfinished shards. The runner checks the app and test APKs, serial, system image, shard count and individual result files. It publishes the combined input only after every shard passes. Run `python -m unittest discover -s quality -p test_shards.py` to check recovery without a device.

For additional runs on the same build, use `--supplement NAME` to keep the main test log and write a separate log. With `--coverage`, these runs add execution data in `build/device-coverage/`. Both APKs must match the primary run. For example, after granting Usage access on the disposable emulator, rerun `--classes MissedNightFlowTest --coverage --supplement usage`, restore the original setting and generate the combined report. A new primary run with `--coverage` clears the previous execution data.

To include Android 8.0, run the same APKs on a second disposable emulator after the primary run. Keep its microphone and camera permissions off. The runner checks the AVD name through the emulator console when Android leaves the name blank. It reads back both volume settings on older images as well.

```sh
python quality/emulator.py --serial emulator-5578 --avd XP_Sleep_API26 --coverage --shards 20 --quiet-audio --supplement api26
./gradlew :app:combinedCoverage -Pcoverage=true
```

The second run keeps its progress in `build/device-shards-api26/`. If interrupted, restore the emulator state and repeat its command with `--resume`. The runner publishes `api26.ec` only after all shards pass. Run devices in sequence and close the second emulator before the Bluetooth tests.

For acoustic tests, leave the app's microphone permission off for the main run. On an isolated Android 16 `ranchu` emulator, disable host microphone input, grant the app microphone access, then rerun with `--quiet-audio --classes AcousticFlowTest,CountdownAccessFlowTest,SonarRouteFlowTest,MicrophonePrivacyFlowTest --coverage --supplement microphone`. Set the media volume to zero and repeat with `--quiet-audio --classes SonarRouteFlowTest --coverage --supplement muted`. Restore the volume and permission afterward.

Some virtual audio inputs return digital silence. Others supply a faint signal below the sound classifier’s threshold. The tests distinguish those cases, check that neither reports measured snoring and exercise a deterministic PCM signal at the threshold. The countdown tests compare Android’s scheduled alarm with the nap and sleep goal deadlines for both permission states. Muting media disables sonar while sound analysis can continue.

`MicrophonePrivacyFlowTest` uses the emulator’s microphone mute key before and during tracking. Start with the system microphone switch on and no other recorder running. Check that Android reports the original microphone state afterward. For Bluetooth, start with the radio on and Nearby devices allowed. The Android 16 test temporarily turns the radio off during review. Repeat `--classes BluetoothCountdownFlowTest,CountdownAccessFlowTest --coverage --supplement bluetooth-denied` with Nearby devices denied, then restore access before running the virtual devices.

For code scanning, run the main suite with camera permission off. Use a disposable emulator with an emulated rear camera and no webcam input. Grant camera access, rerun with `--quiet-audio --classes AlarmScanFlowTest,AlarmTaskFlowTest#motionRandomAndScanTestsCanAlwaysBeStoppedWithoutChangingTheSchedule --coverage --supplement camera`, then revoke access. This checks camera startup, task switching and cancellation. The JVM `ScanCodeTest` uses synthetic luminance frames for barcode formats, rotation, row padding and QR compatibility. Check physical labels and NFC tags on a phone.

Leave the local playlist empty for the main suite. To test successful document playback, put two quiet four-second PCM WAV files named `XPSleepLake.wav` and `XPSleepPines.wav` on a disposable `ranchu` emulator. In **Sounds → Local files**, choose both files, turn on **Repeat playlist** and close the app. Rerun with `--quiet-audio --classes PlaylistFlowTest#restoredPlaylistChecksAccessBeforePlaybackAndPreservesSharedAlarmFiles --coverage --supplement documents`. This checks persisted access across installation, repeat, track changes, playback level, timer changes, stop notifications and file grants shared with an alarm. Remove the tracks afterward and switch back to the mixer.

To repeat a single alarm regression after a build:

```sh
python quality/emulator.py --serial emulator-5576 --avd XP_Sleep_API36 --classes "AlarmDeliveryTest#observedScheduleMatchesAndroidOnCommitAndCancellation"
```

### Check clock changes

Run `AlarmTransitionTest`, `MidnightAlarmTest`, `SharedDeadlineTest`, `ZoneRulesTest`, `SleepDayTest` and `JournalTimeTest` on the JVM. `ZoneRulesTest` compares schedules with the possible instants in the JDK time-zone database, sampling each distinct local transition time and jump size from 1970 through 2099. `SleepDayTest` checks that a custom cutoff closes the previous reporting day even when the clock rolls back across midnight. On a disposable Android device, run `--classes AlarmCalendarFlowTest,JournalClockFlowTest` to check the editors, including screen recreation, skipped minutes and corrections to an entry that changed during review.

For a screen-off check, turn off automatic time and time zone on the test emulator. Select Nuuk, Greenland, and set the clock to Saturday, March 28, 2026 at 10:30 PM. Create a daily alarm for 11:30 PM, with smart wake-up off. The clock jumps from 10:59 PM to midnight. Check these results:

1. **Next 7 days** shows Sunday at 12:30 AM and identifies Saturday as the original date. Sunday’s 11:30 PM alarm also appears.
2. At 12:05 AM on Sunday, skip the next alarm. Sunday evening stays scheduled. Undo the skip. Open the 12:30 AM row and check that the editor applies changes to Saturday.
3. With both alarms scheduled, lock the emulator. Dismiss the 12:30 AM alarm. Set the clock back to 12:25 AM. The next alarm should still be Sunday at 11:30 PM.
4. Remove the test alarm and restore the original clock, time zone and automatic settings.

To test late delivery, repeat the setup and change Sunday evening’s alarm to 12:35 AM on Sunday using **Next 7 days**. Lock the emulator before the first alarm. Advance the clock to Sunday at 12:36:30 AM. With **Hide screen contents** off, check that the first alarm shows 12:30 AM and **1 more alarm waiting**. Dismiss it. The second should show 12:35 AM. Dismiss that one, set the clock back to 12:29 AM and check that the next alarm is Monday at 11:30 PM. Remove the test alarm and restore the clock settings.

To check two dates that share one alarm time, change Sunday evening’s alarm to Sunday at 12:30 AM instead. The calendar should list two dates and count one ring for Sunday. **Skip Sun, Mar 29** should move the next alarm to Monday at 11:30 PM. Reopen the app and tap **Undo skip**. Check that the alarm rings once at 12:30 AM. For automatic tracking, try a daily 11:00 PM bedtime with a second bedtime of midnight on Sunday only. Skipping that midnight should move the next bedtime to Monday at 11:00 PM. Restore the original settings after both checks.

### Check alarm delivery and recovery

Allow an hour or more for the full device suite, depending on the host. One test interrupts a ringing service twice, waits for the first backup to ring and verifies that Android schedules exactly one later attempt. Allow screen and notification access, keep the emulator unlocked for Compose tests and avoid interacting with it until the run finishes.

For alarm recovery, run `--classes BlockedAlarmTest,BlockedAlarmFlowTest,AlarmFallbackTest,AlarmDeliveryTest,AlarmFaultTest --quiet-audio`. The tests simulate Android refusing a service start and foreground playback, check the original deadline in `AlarmManager`, then wait for Android to deliver the scheduled alarm. They also check notification actions, stale retries, late audio providers, vibration-only alarms and cleanup after dismissal. Check actual loudness on your phone.

To check what happens when two commands arrive together, run `--classes BlockedAlarmTest,SoundDeliveryTest,TrackingControlTest,TrackerBoundaryTest --quiet-audio`. These tests queue a second command before Android finishes the first. They check that a canceled request stays silent, a new mix or alarm keeps playing and a new recording has its own controls. A crash, a stale notification or a missing session counts as a failure.

Run `--classes QueuedTrackingTest,BedtimeFlowTest,GoalAlarmFlowTest --quiet-audio` to check automatic starts. The tests hold a request while the owner edits a wake-up alarm, changes tracking mode or skips bedtime. They check the saved journal and pending alarm, then try a full minute with the screen off. Keep the emulator plugged in and let the tests turn its screen off and on.

For launcher integration, use an unlocked Android 16 emulator with the stock launcher. Open **Settings → Home and mornings**, add the Quick Settings tile and pin both widgets. Run `--classes LauncherHostTest --coverage --supplement launcher`. The tests cancel new pin requests, check the tile label in timer and privacy modes and open Sleep from the tile. Remove the tile and widgets afterward. The ordinary run skips the interactions that need a pinned widget or an installed tile.

### Check local file transfers

Run `--classes DocumentPickerFlowTest --coverage --supplement picker` on a new Android 10 or later emulator with an empty journal. The test supplies Android file picker results and uses temporary, unpublished files in the emulator’s Downloads collection. It checks a plain backup without audio, a summary CSV, an encrypted restore with starred audio, a WAV copy and a timeline without dates or private text. It deletes the test files afterward. On a populated emulator, it checks cancellation and the overlap warning and leaves the existing entries in place.

Also check the system picker itself on a disposable device. Add a manual entry with a distinctive note and export a CSV and an encrypted backup. Delete the synthetic entry, import the backup and export another CSV. Compare the two CSV files byte for byte. Check that cancelling a file selection leaves the journal unchanged. Delete the exported files after the check.

## Check the installable preview

```sh
./gradlew :app:assemblePreview
python quality/preview.py
```

The check uses Android Build Tools 35.0.0 by default. Use `--build-tools PATH` for another installed version that supports `zipalign -P 16`. It verifies the signature, package, Android versions, alarm permissions, optional hardware, privacy settings, bundled model, Manrope font and licenses. It checks 16 KiB alignment in the APK and in each native library.

The checker follows the application’s `dataExtractionRules` reference to the compiled XML in the APK. It checks the storage exclusions for cloud backup and device transfer separately, including the journal, audio and device-protected alarm data. Before switching phones, export an encrypted backup yourself.

The check reads the merged manifest in the APK. The alarm activity, service and receiver must be private and available before the first unlock. The alarm receiver must handle both boot broadcasts, app updates, clock and time zone changes, and changes to exact alarm access. The checker also verifies the foreground service types and permissions for alarms, screen-off tracking, audio and Bluetooth. Check actual delivery after a restart and an update on your phone.

The command prints the version, version code and two SHA-256 digests. The **APK** digest identifies that exact file. The **certificate** digest identifies the signing key. A locally signed preview verifies with its own key; check the source of the file before installing it.

To check a downloaded update, replace `APK_HEX` with the 64-character digest for the new file and `CERT_HEX` with the certificate digest from your trusted previous build. A new build usually has a different APK digest. The signing key must stay the same for an in-place update.

```sh
python quality/preview.py --apk app-preview.apk --sha256 APK_HEX --certificate CERT_HEX
```

## Virtual Bluetooth devices

Use an Android Emulator with Netsim and Bluetooth enabled. Run only one emulator during this check. Grant **Nearby devices** in Android Settings for XP-Sleep first. Use a separate Python environment for the simulated peripherals:

```sh
python -m pip install bumble==0.0.236 grpcio==1.86.1
python quality/ble_test.py --serial emulator-5576
```

The script installs the APKs and runs six cases in sequence. Use `--profile` with `band`, `strap`, `oximeter`, `contact`, `pair` or `reconnect` to select one. Add `--coverage` after a primary run to include the Bluetooth results in `:app:combinedCoverage`. The tests cover discovery, live readings, pause and resume, saving a report, privacy and forgetting accessories. The reconnect case drops each connection in turn and verifies that Android keeps receiving readings from the other device during the 30-second retry period.

The strap and combined band send 60 bpm with alternating beat intervals that round to 20 ms RMSSD. Every Pulse Oximeter service sends 79 bpm and 97% oxygen. This deliberate disagreement catches accidental pulse averaging. Test both services on the same band and on a strap and oximeter connected at the same time. Only the standalone oximeter should supply 79 bpm.

The band reports 83% battery, the strap 61% and the oximeter 12%. The contact case omits the Battery Service, alternates six seconds of usable beats with six seconds of reported contact loss and keeps transmitting oxygen. A single rejected packet follows every valid heart reading. `BeatContinuityTest` checks gaps within packets, between packets and across connections.

## Replay public sensor recordings

The [wrist-pulse replay](pulse-replay.md) compares the estimator with independently scored sleep and wake times. It documents how often pulse alone missed time awake in these recordings.

The [mattress-cover replay](motion-replay.md) checks how repeated spikes affect movement estimates. The study used sensors sewn into a mattress cover. Both experiments run locally on the JVM and leave the app’s sensor settings unchanged.

## Check sonar on a phone

Use **Tracking setup → Test sensors**. Get consent from everyone nearby, leave sound recording off, disconnect external audio and keep the volume low. Stop if the tone causes discomfort. Record the phone model, Android version, volume, distance, orientation, frequency and placement for each trial. The one-minute test discards its readings when you leave, so note the observations before leaving the screen.

1. Run **Compare frequencies** with the phone on a stable surface. A high percentage means the microphone received the tone clearly. It can also receive sound directly from the speaker.
2. Test each comfortable frequency in an empty, quiet room. Leave the area after starting the test. Check for sustained high movement or a breath estimate. Repeat with a steady fan running. Movement while you approach or leave the phone can affect the range shown in the summary.
3. With the phone in the same position, compare quiet intervals with deliberate turns. Repeat after changing the phone’s angle or distance. Confirm that weak echoes leave gaps. Check that muting media or changing the audio route stops the probe.
4. To evaluate rates, use time-aligned measurements from a separate reference sensor with the wearer’s consent. Count missing estimates, rates during empty-room trials and doubled or halved rates separately. Keep subjects and devices used for evaluation separate from those used for tuning.

The JVM tests exercise generated signals. They cannot establish accuracy in a bedroom. [Android allows different playback and capture clock rates](https://developer.android.com/ndk/guides/audio/audio-latency). A stationary 19 kHz test tone with a simulated 8 parts per million offset produced an awake interval. A simulated reflector moving 12 times per minute in phase with the direct path produced a rate of 24. These examples describe failure modes; they give no estimate of how often they occur on phones.

## Code quality

To test the verification scripts without a device, use the Python environment with the Bluetooth dependencies above:

```sh
python -m pip install coverage ruff mypy radon
python -m coverage run --branch --source=quality -m unittest discover -s quality
python -m coverage report -m
python -m ruff check quality
python -m mypy --check-untyped-defs quality
python -m radon cc quality -s
```

For the Android project:

```sh
java -jar detekt-cli-1.23.8-all.jar --input app/src,quality/replay --config quality/detekt.yml
java -cp detekt-cli-1.23.8-all.jar quality/KotlinMetrics.java
./gradlew :app:mutationTest
python quality/metrics.py mutations
```

Use the [Detekt CLI](https://github.com/detekt/detekt/releases/tag/v1.23.8) for Kotlin complexity checks. `KotlinMetrics.java` uses the Kotlin parser in the same JAR. It checks physical line counts, explicit `Any` types and per-function Halstead difficulty, including lambdas and explicit accessors. The calculation treats names and literals as operands and counts distinct operator tokens, ignoring comments, whitespace, separators and closing delimiters. It fails on parse errors.

PIT runs the JVM tests against the app classes; it cannot run Android instrumentation tests. Its report includes generated code and classes that need the device runtime. Inspect `app/build/reports/pitest/index.html` and `mutations.xml`. The metrics script returns a failure when coverage is incomplete, a method has a CRAP score of 25 or higher, or PIT reports mutations it did not kill. It computes CRAP from JaCoCo’s method complexity and line coverage, using instruction coverage only for methods without line numbers. These bytecode measures include compiler-generated methods.

## Phone checks before relying on the app

Use the [phone checklist and trial log](phone-trial.md). Keep an independent alarm. Emulator results establish software behavior for the tested image. A real phone is needed to assess overnight battery use, audio reception, sensor placement, NFC, manufacturer restrictions and clock behavior on that device.
