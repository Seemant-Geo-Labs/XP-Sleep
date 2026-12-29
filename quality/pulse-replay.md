# What pulse alone can miss

XP-Sleep counted **2,095 of 2,149 measured half-minutes labeled awake as rest** (97.5%) when wrist pulse was the only activity signal. In 30 of 31 recordings, it counted more rest than the lab recorded as sleep over the same measured intervals. The median difference was **+37.5 minutes**.

This matters for sleep duration, efficiency, scores and alarms that wait for a quiet period. A stable pulse can occur while someone is awake. When possible, use phone motion with the phone on the mattress. Check the report against periods you remember being awake. Keep a separate alarm while testing.

## What the comparison covers

The [replay](replay/PulseReplayTest.kt) uses 31 public Apple Watch pulse recordings from the University of Michigan and sleep labels from simultaneous polysomnography. It passes the pulse observations through XP-Sleep 0.1.1’s sensor window and activity estimator on the JVM. It uses the default sensitivity, with no other signals or manual markers. The estimator never sees the lab labels.

This is a software check. It does not test a Bluetooth link, motion on a mattress, sonar, alarm delivery or the accuracy of a particular phone or accessory. The small study used a selected group in a lab. Intervals from one person are related, and sleep greatly outnumbers wakefulness. The percentages below describe these recordings only. We did not tune the estimator on them.

| Lab label | Counted as rest | Other measured time | No usable activity signal |
| --- | ---: | ---: | ---: |
| Awake (`0`) | 2,095 | 54 | 280 |
| Sleep (`1`, `2`, `3`, `5`) | 22,847 | 51 | 1,090 |
| `-1` | 422 | 0 | 16 |
| `4` | 355 | 0 | 1 |

Each cell counts 30-second intervals. The [dataset description](https://physionet.org/content/sleep-accel/1.0.0/#data-description) identifies wake, N1, N2, N3 and REM. We report `-1` and `4` separately because the description does not assign them a sleep or wake label. We leave both codes out of the comparisons.

- **Paired intervals:** 25,047 of the 26,417 intervals with a defined lab label also had a usable pulse signal (94.8%). Per recording, the fraction ranged from 12.5% to 99.8%. For each recording we subtracted lab sleep from counted rest on those paired intervals. The differences ranged from −2.5 to +62 minutes. The mean absolute difference was 33.1 minutes.
- **All intervals with a defined label:** Comparing counted rest with all lab sleep, including sleep when pulse was missing, gave a median difference of +29.5 minutes. The range was −311 to +56 minutes. Missing observations can conceal an overestimate. XP-Sleep leaves those intervals unmeasured.

## Reproduce the check

1. Download `SHA256SUMS.txt`, `LICENSE.txt`, `labels/` and `heart_rate/` from [PhysioNet sleep-accel 1.0.0](https://physionet.org/files/sleep-accel/1.0.0/). Preserve the original bytes and folder names. Keep the data outside the repository. You can skip `motion/` and `steps/`.
2. Set `XP_SLEEP_ACCEL` to the absolute path of the directory containing `SHA256SUMS.txt`. Use `export XP_SLEEP_ACCEL=/path/to/sleep-accel` in a Unix shell or `$env:XP_SLEEP_ACCEL = 'C:\path\to\sleep-accel'` in PowerShell.
3. From the project root, run this command with JDK 17 and the Android build tools. In PowerShell replace `./gradlew` with `.\gradlew.bat`.

```sh
./gradlew -I quality/replay.gradle :app:testDebugUnitTest --tests com.seemantgeolabs.xpsleep.core.PulseReplayTest
```

The [Gradle script](replay.gradle) adds the experiment for this invocation and puts its output in `build/pulse-replay/`. The test reads only local files, checks the published manifest against a pinned SHA-256 digest and verifies all 62 input files. The app includes no reference recordings.

The replay uses the 180,960 pulse observations from the start of the first lab interval up to, and excluding, the end of the last. It truncates timestamps to milliseconds and sorts them into time order. Three recordings contained six reversals in total. An observation exactly at a boundary enters the next interval. The replay checks every session’s total rest, pulse-only rest and unmeasured time against the journal calculation. Passing those checks establishes consistent accounting. The table shows how the estimates compare with the lab labels.

## Data and attribution

This analysis contains information from [Motion and heart rate from a wrist-worn wearable and labeled sleep from polysomnography](https://doi.org/10.13026/hmhs-py35), available under the [Open Data Commons Attribution License 1.0](https://opendatacommons.org/licenses/by/1-0/).

- Walch, O. (2019). *Motion and heart rate from a wrist-worn wearable and labeled sleep from polysomnography*, version 1.0.0. PhysioNet, RRID:SCR_007345. [doi:10.13026/hmhs-py35](https://doi.org/10.13026/hmhs-py35).
- Walch, O., Huang, Y., Forger, D., & Goldstein, C. (2019). *Sleep stage prediction with raw acceleration and photoplethysmography heart rate data derived from a consumer wearable device*. Sleep. [doi:10.1093/sleep/zsz180](https://doi.org/10.1093/sleep/zsz180).
- Pollard, T., Moody, B. E., Lehman, L., Gow, B., Fernandes, C., Xie, C., Johnson, A., Mark, R. G., & Heldt, T. (2026). *PhysioNet as a global platform for biomedical research*. Nature Health. [doi:10.1038/s44360-026-00096-z](https://doi.org/10.1038/s44360-026-00096-z).
