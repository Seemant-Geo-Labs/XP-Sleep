# Try XP-Sleep on your phone

**Keep an independent alarm.** Run the short checks while awake. If an alarm fails, sounds too quiet, or takes too long to dismiss, keep using your usual alarm and check **Alarms → Alarm check**. Repeat the affected checks after changing settings or updating Android or XP-Sleep.

Use a private copy of this page for notes. Leave out names, Bluetooth addresses, journal text, recordings, and backup passphrases. Keep the phone uncovered and follow the manufacturer's charging and heat precautions.

## Check the alarm first

1. Check notification access, exact alarms, full-screen alarms, alarm volume, and battery restrictions. Record any warnings. Use the Do Not Disturb settings and audio devices you expect to use at night.
2. In **Alarm check**, schedule a one-minute test and lock the screen. Check the first audible sound, vibration, and lock-screen controls separately. Dismiss it and check that playback stops.
3. Set a regular alarm a few minutes ahead. Use a built-in sound, vibration, a one-minute snooze, and no smart wake-up, sound delay, or fade. Lock the screen. Snooze once, lock again, and dismiss the second ring. Check the next scheduled alarm.
4. Repeat with battery saver on. For a restart test, allow enough time for Android to boot before the alarm. Restart and leave the phone locked. After dismissal, unlock and check that the same alarm stays quiet.
5. Test your usual fade, dismissal task, and wake-up check while awake. Try the task in low light and locate **Emergency stop**. For NFC or barcode dismissal, use the actual tag or label. On separate trials, confirm a follow-up with **I’m up** and let one expire. Check that only the unanswered follow-up rings again.

Use a second clock to note when each signal starts. Record a missed signal explicitly. A visible alarm screen alone cannot establish that the speaker worked.

| Trial | Due | Sound | Vibration | Controls visible | Result after snooze or dismissal |
| --- | --- | --- | --- | --- | --- |
| One-minute test | | | | | |
| Regular alarm | | | | | |
| Battery saver | | | | | |
| Before first unlock | | | | | |
| Usual settings | | | | | |

## Check each sensor separately

Start with **Sleep → Tracking setup → Test sensors**. Note the readings before leaving; this test discards them. Then try a five-minute nap with **Wait for rest** and smart wake-up off. Lock the phone. Check the resulting timeline in **Journal**, including the intervals when the display was off.

- **Phone motion:** Place the phone on the mattress. Stay still, turn over, then stay still again. Compare the timing with the movement chart. [A brief spike](motion-replay.md) can affect a whole interval. A motionless phone on a table can make an active night look quiet.
- **Bluetooth:** Record the model and the readings the accessory supplies. Check pulse and oxygen independently. Try disconnecting and reconnecting. Check for a gap in the affected signal, then fresh readings. Heart-rate variability needs beat intervals as well as pulse. Stay awake for one trial with pulse alone. Compare the report with your notes: [pulse can miss time awake](pulse-replay.md).
- **Sonar:** Get consent from everyone nearby. Turn off phone motion, disconnect external audio, and use a stable bedside surface. Follow the [frequency and empty-room checks](README.md#check-sonar-on-a-phone). Stop if the tone causes discomfort. Use a fixed alarm while evaluating the results.
- **Sound:** Get consent before using the microphone. Leave clip saving off unless you intend to keep audio. Check that a pause stops measurement. Review the journal for unexpected clips.

## Try an overnight session

Use the setup that passed the short checks. Record the latest wake-up time shown when tracking begins. If you use smart wake-up, also note the start of its window. In the morning, check the alarm response, timeline, missing readings, and any recovery prompt before editing the entry. Repeat on battery and while charging if you use both setups.

| Item | Trial 1 | Trial 2 |
| --- | --- | --- |
| Phone, Android version, XP-Sleep build | | |
| Sensor choices and phone placement | | |
| Battery saver, Do Not Disturb, charging | | |
| Start time and charge | | |
| Earliest and latest wake-up | | |
| First signal, snoozes, dismissal | | |
| End time and charge | | |
| Gaps, missing signals, interruptions, heat | | |

An uninterrupted timeline shows that the phone collected data. It cannot establish sleep stages, breathing accuracy, or a medical condition.

## Check a timeline on your computer

Open a tracked entry in **Journal** and tap **Export timeline (CSV)**. Leave **Include dates and times** off. If you want to check an alarm marker, turn on **Include event types**. Keep the CSV private: it can include health readings and sound labels.

From the project folder, run the [local checker](phone_trial.py) with Python 3.11 or later. Replace the file name with the path to your export.

```sh
python quality/phone_trial.py XP-Sleep-timeline.csv
```

The summary separates pauses and settling time from unmeasured intervals and gaps. A short gap at the end can come from rounding a sample to whole seconds. Each sensor count includes intervals with a reported zero. For motion, sonar and pulse, the summary also counts partial readings that XP-Sleep left out of activity decisions. A count of zero can mean the sensor was off or supplied no data.

**Usable activity signal** counts each interval once if it has at least one motion, sonar or pulse reading that XP-Sleep didn’t mark as partial. **Pulse alone** counts the part of that time with only a usable pulse reading, including time awake or adjusted by hand. The journal warning covers only estimated sleep from pulse alone. The longest stretch without a usable signal includes gaps and partial readings. A pause or settling period breaks the stretch.

**Longest blank** measures the longest stretch of intervals and gaps with no reading for that sensor. A pause or settling period breaks the stretch. A partial reading also breaks it. For example, if a strap disconnects while an oximeter keeps working, compare `heart_bpm` with `oxygen_percent`. The intervals can help you spot a dropout, though the CSV cannot tell you the exact moment a connection failed.

For a five-minute nap with no settling delay, smart wake-up or snooze, dismiss the alarm once and check the original entry:

```sh
python quality/phone_trial.py XP-Sleep-timeline.csv --alarm-after 5
```

The signed difference compares the recorded alarm marker with five elapsed minutes from the start. A positive value means the marker came later. Use `480` for an eight-hour goal with no added time. Compare with your own observations of sound and vibration: the marker records what the app did, and the export cannot confirm what you heard.

For a second trial, start another five-minute nap with the same settings. Snooze once for five minutes, lock the screen again, and dismiss the second ring. Export the original entry with event types and run:

```sh
python quality/phone_trial.py XP-Sleep-timeline.csv --alarm-after 5 --snooze 5
```

The first difference measures the countdown. The second measures the time from the snooze marker to the next alarm marker, minus the chosen snooze length. Time spent responding to the first ring stays out of the second measurement. Small differences can reflect how long Android takes to deliver and record each action.

Use one fixed alarm and keep other XP-Sleep alarms outside the trial. The CSV omits alarm identifiers, so the checker can verify the sequence and snooze length but cannot tell whether another alarm rang instead. It rejects extra rings, missing responses, timeouts, and a snooze length that differs from the one you entered.

## Check transfers before changing phones

Make an encrypted backup and keep the original journal. Restore to a spare device with an empty journal. Compare entry counts, settings, regular alarms, and a sample of timelines and recordings. Cancel test alarms on the spare device. For Sleep as Android imports, compare a few original records including a short trial, a night with awake time, and travel or clock changes where available. Keep the original export.
