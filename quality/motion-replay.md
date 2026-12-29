# How spikes affect movement estimates

A sharp movement can change the activity label for an entire 30-second interval. XP-Sleep uses both the average and the peak movement in each interval. Consecutive peaks can also affect the next label. Check the chart against periods when you remember lying still or turning over. A reading alone cannot tell you who moved, or whether you were awake.

We tested how much one unusual value could change the result. In the public Smart Mattress Cover data, all three axes read `-16356` together in 7,198 of 3,016,986 observations. We replayed the same observations twice, first keeping those triples and then omitting them. The authors do not identify the triple as a missing reading. **We don’t know which interpretation is correct.** XP-Sleep contains no filter for this value.

## What changed

The study used two accelerometers sewn into a mattress cover and 11 people. The `HR` protocol asked each person to lie still in three positions. The `MOV` protocol included getting into bed, changing position, lying still and leaving the bed. The replay treats each accelerometer file independently and includes setup and transitions. It uses only acceleration, including in the `HR` trials.

| Protocol | Files | Full 30-second intervals | Labeled awake, all readings | Labeled awake, triple omitted | Intervals whose activity label changed |
| --- | ---: | ---: | ---: | ---: | ---: |
| `HR` | 66 | 734 | 390 | 3 | 486 |
| `MOV` | 22 | 440 | 412 | 390 | 22 |

These counts use a sampling grid that starts at 0 ms. Moving the grid by 12, 25 or 37 ms gave 483–507 changed labels in `HR` and 23–26 in `MOV`. The same recordings supply all four runs. The labels are XP-Sleep’s estimates. The files contain no sleep scores or per-interval movement reference. This comparison cannot measure phone accuracy, identify false alarms or justify changing the app’s thresholds.

## Assumptions and method

The dataset’s `Readme.pdf` lists milliseconds and milligravity for the accelerometers. Those units conflict with the CSV values and the described protocol. The [replay](replay/MattressReplayTest.kt) makes two explicit assumptions:

- Treat timestamps as minutes and round to milliseconds. This gives 11–30 ms between observations, most often 12 ms, close to the stated 80 Hz. The `MOV` files span about ten minutes.
- Treat the axes as raw counts at 0.061 mg per count, the ±2 g setting in the [LSM6DSL datasheet, Table 3](https://www.st.com/resource/en/datasheet/lsm6dsl.pdf). The typical acceleration magnitude in the `HR` files is about 16,350 counts, or about 1 g under that assumption.

For each file, take the first observation at or after each 50 ms grid point, keeping its actual time. Use only complete intervals, beginning at the start of the file. In the second pass, leave the selected triples out without filling the gaps. Feed both streams separately through `SensorWindow` and `Analysis.classify` at the default sensitivity. Compare the labels at the same interval boundaries.

## Reproduce the check

1. Download [Dataset.zip and Readme.pdf from Zenodo](https://doi.org/10.5281/zenodo.17176531) outside the repository. Keep the original ZIP intact.
2. Set `XP_SLEEP_SMC` to the absolute path of `Dataset.zip`. In PowerShell, use `$env:XP_SLEEP_SMC = 'C:\path\to\Dataset.zip'`.
3. From the project root, run the command below with JDK 17 and the Android build tools. In PowerShell use `.\gradlew.bat` in place of `./gradlew`.

```sh
./gradlew -I quality/replay.gradle :app:testDebugUnitTest --tests com.seemantgeolabs.xpsleep.core.MattressReplayTest
```

The test verifies a pinned SHA-256 digest over the sorted paths and individual content digests of the 88 files it reads. The data stays outside the app. The test runs locally and needs no phone.

**Source:** Marinai, C., Melissa, E., Arcarisi, L., Di Rienzo, F., Vallati, C., Laurino, M., Carbonaro, N., & Tognetti, A. (2025). [The Smart Mattress Cover System: a compact textile-based system for daily monitoring of sleep-related parameters](https://doi.org/10.5281/zenodo.17176531), version 1.0. Zenodo. [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The unit conversions, sampling, omissions and activity labels above are our analysis. See the [study](https://doi.org/10.1109/JSEN.2025.3625284) for the original protocol.
