# XP-Sleep

XP-Sleep tracks sleep, rings alarms and keeps a private journal on Android 8.0 or later. It runs on the phone without an account or an internet connection. A Bluetooth sensor is optional.

**Preview software.** Check alarm delivery on your phone before relying on it. Keep a separate alarm for important mornings. Movement, breathing, sound and sleep estimates are for personal awareness. They cannot diagnose a sleep disorder, confirm sleep stages or monitor a medical emergency.

## Install

1. Install `app-preview.apk` from a trusted build. Android may ask you to allow installation from the app you used to open the file. You can turn that permission off afterward.
2. Open **Alarms → Alarm check**. Allow notifications, exact alarms and full-screen alarms when Android offers those controls. Check alarm volume, Do Not Disturb and battery restrictions.
3. Schedule the one-minute test, lock the phone and check that you can hear or feel the alarm and dismiss it. Repeat after changing phone settings, restarting or updating the app. Use the [phone checklist](quality/phone-trial.md) before an overnight trial.
4. Set a wake-up time in **Alarms** or use **Sleep goal alarm** when you go to bed. Changing your bedtime or goal in Settings alone leaves your alarms unchanged.

The `preview` build uses code and resource shrinking and a local Android debug signing key. Android requires the same signing key for in-place updates. **Export a full backup before uninstalling, switching signing keys or changing phones.** Uninstalling deletes the private journal. Use a private release signing key for distribution.

Use the **Search** icon on a main tab or in Settings to find a control, an alarm by name or time, or a journal entry by wake date, bedtime, wake time, note, dream or tag. Try `sonar`, `7:30 pm`, `2026-12-02` or `#reading`. A leading `#` limits results to tags. Search results show dates and times without quoting private notes. XP-Sleep clears the query when you leave search.

## Tonight

- **Phone motion:** Open **Sleep → Tracking setup**. With motion enabled, place the phone on the mattress near you. Keep the phone uncovered and follow its charging and heat precautions. A shared or very firm mattress can affect readings.
- **Sonar (experimental):** Turn it on only with everyone’s consent. Place the phone on a stable bedside table with the speaker toward your torso. Turn off **Phone motion** there, since a stationary phone can look like quiet sleep. Disconnect headphones, start with low media volume and compare 18, 19 and 20 kHz in the sensor test. Stop if anyone can hear it or finds it uncomfortable. [Check the readings](#check-sonar) before using sonar for smart wake-up.
- **Bluetooth:** Wake the accessory, select **Find sensors**, then run **Test sensors**. XP-Sleep reads standard Bluetooth LE Heart Rate and Pulse Oximeter services. Heart-rate variability (HRV) needs beat-to-beat RR intervals. Some watches use private protocols.
- **Sound:** Sound analysis and saving clips have separate switches. Get permission from everyone nearby. On-device recognition can misidentify sounds. The microphone can also pick up wind-down playback. Star a clip to keep it beyond the retention period. A faint signal can give a sound level without enough information to check for snoring. If the microphone stops supplying a signal, the live level clears. Earlier measurements stay in the journal.
- **Timer only:** Log the interval without sensors and confirm how much you slept afterward. The timer preserves your sensor choices for later. Smart wake-up requires measured activity.

Use **Add oximeter** after selecting a heart strap to read oxygen from a second device. Only the primary sensor supplies pulse and HRV. Forgetting it leaves the oximeter in oxygen-only mode. To use an oximeter for both pulse and oxygen, select it as your primary sensor instead. A combined device’s Heart Rate service takes priority over its oximeter pulse. Device names and addresses stay out of journal entries. Full backups include those settings.

**Pulse alone often misses time awake.** In a [replay of 31 public wrist-pulse recordings](quality/pulse-replay.md), XP-Sleep counted 2,095 of 2,149 measured half-minutes labeled awake as rest. This can inflate sleep time and scores. Use phone motion too if the phone is on your mattress. For a predictable wake-up time, turn off smart wake-up and **Wait for rest**.

**Check the fit before bed.** The sensor test and live readings show battery levels when the accessory provides them. XP-Sleep flags 15% or less as low. Two consecutive reports of lost skin contact clear the live pulse and HRV. Oxygen can continue independently. HRV uses runs of at least three consecutive beat intervals. Missing or invalid intervals, loss of contact, disconnections and gaps of five seconds or longer break a run. The journal keeps valid differences from both sides of a break.

Choose **Start sleep tracking** or **Take a nap**. Pause to stop measurements, mark awake periods and add notes or tags during a session. Tap the lake to open a dim bedside clock. **Settings → Bedside clock** controls the dial, brightness, battery display, next alarm and screen timeout.

For a nap, **Wait for rest** adds up to 15 minutes to settle in. **Power nap** adds a smart wake-up window after your chosen duration. Both options need phone motion, sonar or a primary heart rate sensor. Without one, the alarm uses the duration alone and saves your choices for next time. Check the latest alarm time before starting.

If no selected activity sensor is available when tracking starts, XP-Sleep sets a fixed alarm. This can happen when Android denies access, battery reserve suspends the sensors or muted media prevents sonar from working. The nap lasts for the selected duration. A sleep goal alarm keeps your goal, settling time and extra rest, and skips the smart window. If another selected activity sensor is available, the smart window stays on.

When a countdown depends on sonar alone, XP-Sleep checks microphone input after you confirm. Android can block a recording even if you granted microphone permission. The review screen leaves the microphone off, so check the alarm time again when tracking starts. For Bluetooth, the initial check covers permission and the phone’s radio. Check **Live readings** to confirm that your accessory has connected and is sending measurements.

Losing a signal later leaves the scheduled deadline in place. Muting media or connecting an external audio device stops sonar. Sound analysis can continue if you enabled it. If Android silences the microphone or recording fails, both features stop and XP-Sleep discards unfinished clips. To restart them, check microphone access, the phone speaker and media volume, then pause and resume tracking. If you see **Microphone off for this session**, check permission and microphone access before starting a new session.

Use **Pause** until you’re ready to resume, or **Pause for** to take a 5, 10, 15, 30 or 60 minute break. Turn on **Tracking setup → Flip to pause** with phone motion to take a five-minute break by turning the phone over and leaving it flat. A ringing or snoozed alarm takes priority over the gesture. Pausing releases the tracking wake lock and leaves alarms set. Battery saver can delay automatic resume. A delay beyond the requested break leaves a gap in the readings.

If a timed pause reaches the automatic finish time, the countdown shows when the session will finish. Tap **Resume** to track again before then. Otherwise XP-Sleep saves the session at the limit and leaves the sensors off. Wake-up alarms stay set.

For a shortcut, open **Settings → Home and mornings → Add Quick Settings tile** on Android 13 or later. You can also edit Quick Settings and drag in **XP-Sleep**, or add the home screen widget. Tap **Start sleep tracking** or **Start sleep timer** to open the app and start. During a session, the shortcut opens the controls. After an interruption it opens recovery. A locked phone or **Hide screen contents** requires you to review the session in the app.

Under **Home and mornings → Home screen widgets**, choose **Alarms and tracking** for the next alarm and a tracking button. **Bedtime and timers** shows your next scheduled bedtime. Tap the date to change the schedule, or review a **Goal alarm** or **Nap timer** before starting. If your launcher doesn’t offer to add a widget, touch and hold the home screen and choose **Widgets → XP-Sleep**. **Hide screen contents** conceals times and session status on both widgets.

### Wind down

Open **Sounds** for guided breathing, a sound mixer or a playlist. You can also start and stop playback from the tracking screen. Dream cues use quiet periods; they cannot identify REM. Snore cues depend on repeated detections.

- **Sound mixer:** Combine rain, ocean, noise and other sounds generated on the phone. Save up to 12 mixes. Changing the mix during playback keeps the timer running.
- **Binaural tones:** The mixer offers a 2 Hz difference (210 and 212 Hz) and a 4 Hz difference (180 and 184 Hz). Each layer has its own level. The effect needs separate channels for each ear. Keep the volume low and disconnect headphones before using sonar.
- **Local files → Add audio files:** Choose up to 12 songs, stories or other audio files on the phone. Move tracks up to change their order. Tap a track to start there or skip to it. Turn on **Repeat playlist** to loop. Stop playback to edit the list or switch sources.
- **Playback volume:** The mixer and playlist remember separate levels. Both use your phone’s current media volume. Start low. Wake-up alarms use the alarm volume.
- **Fade out after:** Choose a timer or **Until stopped**. Changing the timer counts from now and keeps your place in the track. A playlist stops after its last file unless repeat is on. An alarm, the end of tracking or battery reserve stops playback.
- **Fade when I settle:** Choose a minimum of 5–60 minutes of playback. After that time and five continuous quiet minutes during tracking, XP-Sleep can fade out over 30 seconds. The timer still sets the latest stop time.
- **Play at bedtime:** Start the selected audio when you start tracking manually. Switching between the mixer and playlist turns this option off. Starting a session keeps audio that is already playing.

XP-Sleep remembers file references. Keep the original audio on your phone. Removing a track leaves the file intact. Full backups include the references, which can contain file names, but omit the external audio itself. Select the files again after switching phones or moving them. If a track cannot play, playback stops. Wake-up alarms have a separate built-in fallback sound.

## Wake up

**Sleep goal alarm** starts tracking and sets a one-time alarm from the moment tracking starts. Review the deadline and sound, optionally add up to 45 minutes of rest and tap **Start & set alarm**. For an 8-hour goal, 10 minutes to settle and a 20-minute smart window, starting at 11:00 PM sets the alarm for 7:30 AM on an ordinary night. Renewed activity can trigger it from 7:10 AM if the session has enough estimated sleep. Timer only skips settling and smart wake-up.

The goal alarm keeps counting through pauses and phone clock changes. Earlier alarms stay set. Ending or discarding the session leaves the goal alarm scheduled and disables its early wake-up. To remove it, choose **Alarms → Cancel → Cancel alarm**. Only one sleep goal alarm can be pending at a time. Ending a nap cancels its nap timer.

Regular alarms follow your phone’s time zone. When the clock moves back, XP-Sleep uses the first occurrence of a time that still lies ahead. If you set a new 1:30 AM alarm after the first 1:30 AM, it can ring at the second one. The preview and **Next 7 days** show the UTC offset for repeated times. A repeating alarm that already rang that day stays quiet. When the clock jumps forward, a time inside the gap moves forward by the length of the gap.

If a clock change pushes an alarm past midnight, **Next 7 days** shows when it will ring and lists the original date. For example, if Saturday’s 11:30 PM alarm moves to Sunday at 12:30 AM, skipping it leaves Sunday’s regular evening alarm in place. Bedtime reminders and automatic starts follow the same rule.

If two dates of the same alarm land at exactly the same time, it rings once. **Skip** and **Undo skip** cover both dates. To change just one, tap its row under **Next 7 days**.

When several alarms are due, the lock screen shows how many are waiting. Dismiss or snooze each alarm separately. The screen shows the scheduled time for an early smart wake-up or an alarm delivered at least a minute late. **Hide screen contents** hides the alarm name and scheduled time on this screen.

- Create one-time, weekly or rotating shift alarms. **Which weeks** offers every week, alternating weeks from a date you choose, and odd or even ISO weeks. Weeks start on Monday. ISO week 53 and the following week 1 are both odd. Choose **Every other week** for uninterrupted alternation.
- Choose XP-Sleep when another Android app asks to create or show alarms. A request can fill in the time, name and weekdays. Check the draft and tap **Save alarm**. XP-Sleep uses your own sound and dismissal settings and leaves early wake-up off unless you turn it on. A request cannot skip review.
- Open **Next 7 days** to skip or move a single occurrence. Use **Date exceptions** to add, move or skip up to 60 dates per repeating alarm. A scheduled break takes priority. A separate **Bedtime reminder** lets a recurring nap or shift have its own duration and notice period.
- Under an alarm’s **Bedtime reminder**, choose **Custom** for a fixed duration, **Nightly goal** to follow schedule changes, or **Smart bedtime** to allow for settling time, the smart wake-up window and up to 45 minutes of extra rest. Timer only skips the first two allowances. After three eligible days in the last five, XP-Sleep can suggest extra time based on the average daily shortfall. You choose whether to use it. Journal edits never change a reminder or move an alarm.
- Choose a tone, shuffle six built-in sounds, pick a local audio file or use vibration alone. Try a vibration pattern, set the ringing duration and configure gradual volume, vibration timing, a sunrise screen, snooze limits, dismissal tasks, follow-up checks and backup attempts. Test a task with the lights low before using it overnight.
- In **Sound and light**, choose **Together**, **Sound first** or **Vibrate first**. Delay the second signal by 10 seconds, 30 seconds or 1–24 minutes. **Fade in** starts when the sound starts. The timing preview shows any changes needed to leave at least 10 seconds for both signals and 5 seconds at your chosen volume. A long sound delay can put the first audible tone well after your alarm time. Test it on your phone. **Test these settings** uses a one-minute ringing interval.
- **Sound and light → Binaural tones** can add a quiet 20 or 40 Hz stereo difference under a built-in alarm sound. Both channels still play your chosen alarm. Selecting an audio file, the system alarm or vibration alone turns the effect off. Backup alarms always use plain Pulse. Test the output on your phone: Android may route alarms to its speakers.
- Under **Dismissal task**, choose one task or add up to two more. A QR code, product barcode or NFC tag can be the first step. Complete the tasks in order to reveal **Dismiss alarm**. **Hold to dismiss** adds a long press. Use **Emergency stop** if a task becomes unsafe or unavailable.
- For **Barcode**, scan an EAN, UPC, Code 39 or Code 128 label. Keep it within safe reach and try it in morning light before relying on it. XP-Sleep compares a fingerprint of the code and its format. It saves no camera image and never opens links from codes.
- **Offer lower volume** adds a **Lower sound** button while you solve a task. Tap it once to reduce playback to a quarter of its current level for up to 30 seconds. The last five seconds, vibration, backup alarms and phone volume stay unchanged.
- Under **After ringing**, choose whether dismissing this alarm ends tracking or keeps it running. The default follows your sleep schedule. One-time alarms can remove themselves from the list when they ring. Snoozes, backups and wake-up checks keep working.
- Under **Snooze and wake-up check**, set **Time to confirm**, choose when to ask after dismissal and allow up to three checks. For example, with a 10-minute delay and 5 minutes to confirm, the follow-up alarm rings 15 minutes after dismissal unless you tap **I’m up**. Dismissing the follow-up can start the next check.
- The **Wake-up checks** notification channel controls the prompt. Silencing or blocking it leaves the follow-up alarm set. Tap **I’m up** in the notification or in **Alarms** during the confirmation window. The notification confirms only the next open check. Open **Alarms** to see the others or cancel a check before its window opens.
- A smart wake-up window allows an earlier alarm after at least two continuous quiet minutes followed by an awake interval or a minute of repeated movement. You can give the duration goal priority or start phone tracking ahead of the window. If Android blocks the early start, the original alarm stays scheduled.
- **Settings → Sleep schedule** controls bedtime reminders, optional automatic starts and automatic finish. Start manually for microphone, sonar and Bluetooth. At battery reserve, XP-Sleep suspends sensors and stops wind-down playback. Alarms still need a powered-on phone.
- If you skip bedtime, change the start conditions or cancel smart tracking while Android is starting the service, XP-Sleep checks the new settings before recording. Turning off smart tracking leaves the wake-up alarm set.
- **Wait for screen off** starts a countdown at bedtime or when the screen turns off, whichever comes later. Turning on the screen resets it. XP-Sleep waits up to two hours without recording. You can skip tonight from the notification or start manually. An alarm’s separate smart tracking option can still start before its wake-up window.
- Reopen XP-Sleep after force-stopping it or changing alarm permissions. Android can cancel alarms when you force-stop an app. After a restart, unlock once for journal and tracking access. The alarm schedule uses separate device-protected storage so a scheduled alarm can ring before that first unlock.
- If Android refuses a new alarm time, XP-Sleep tries to restore the previous schedule. Check **Alarms → Alarm check** and retry if a warning remains. A failed snooze leaves the alarm ringing. If an alarm changes while you edit it, reopen the alarm before saving.
- If Android blocks playback when an alarm is due, XP-Sleep requests one retry and tries to post a **Time to wake up** notification. Tap it to open that alarm’s controls. Android’s notification, sound and vibration settings still apply. Keep an independent alarm while testing.

## Understand a night

**Journal** lists entries by their actual wake date. Open a report to inspect the timeline, interruptions, sensor coverage, alarm responses and notes. You can correct estimates, split or merge compatible recordings, exclude an entry from trends and review overlaps. A gap means XP-Sleep lacks a reading. If a session is interrupted, open **Sleep** to review the saved checkpoint.

If pulse was the only usable activity signal for part of your estimated sleep, the report tells you how much time that covers. Look for **pulse only** in the sensor timeline. Use **Edit timeline** to correct periods when you remember being awake. The warning counts only the time XP-Sleep still estimates automatically.

**Edit times, notes and tags** uses the time zone saved with the entry. When the clock moves back, **First** and **Second** show both occurrences of a repeated time with their UTC offsets. Changing the minute keeps the original offset when possible. If the clock skipped the time you choose, review the suggested adjustment before saving. Check the duration before trimming: trimming permanently removes readings and clips outside the new times.

If tracking stopped and the automatic finish time has passed, **Save at time limit** keeps the full interval. Missing readings stay blank. **Save to last checkpoint**, when available, ends the entry at the last saved reading, marker or scheduled pause end. Neither option restarts the sensors.

Use **Journal → Manage tags** to rename or remove a tag, or enter the name of another tag to merge them. Review the entry count before confirming. The change applies to favorites and the whole journal, including naps and entries left out of Trends. Notes, dream text and automatic tagging rules stay unchanged. In Journal, search for `#walk` to find tags alone or `walk` to include notes and dreams.

Select a tag and tap **Set tag counts** to record quantities before, during or after sleep. For example, `#caffeine_3x` can mean three cups. A plain `#caffeine` counts as one, `#caffeine_0x` records none and a missing tag leaves the quantity unanswered. Use the same unit each time. **Trends → Tags and sleep → Tag counts** compares averages for counts with at least two main nights each. It skips nights with conflicting counts. The ordinary tag filter, comparisons and bulk edits still use the exact label, including the suffix.

In a report, open **Sensor readings → Compare readings** to inspect two signals at the same time, such as pulse and movement or oxygen and breathing. Each chart uses its own range. Tap a chart, step between readings or jump to the highest and lowest values. The median uses only intervals with readings. A blank section cannot tell you whether breathing stopped.

Zoom into 15 minutes or an hour for a closer look. The marks at the top of the chart show event times. Use the event arrows to check the readings at a marker, sound or alarm. A pause or gap shows no reading. Ranges and medians still describe the full session.

Use **Export timeline (CSV)** in a report to analyze one night in a spreadsheet. `offset_ms` counts milliseconds from the start and `duration_ms` gives the interval length. `GAP` rows mark time without a recorded interval. `INTERVAL` rows preserve pauses, changes to activity estimates and sparse readings. Imported stage intervals appear separately. Dates, local times with UTC offsets and event types are optional. The file omits notes, dreams, tags, ratings, identifiers and audio. This unencrypted analysis file cannot restore a journal entry.

For a tracked session, the [local timeline checker](quality/phone-trial.md#check-a-timeline-on-your-computer) counts intervals with readings, finds the longest stretch without each signal and compares alarm markers with a fixed countdown and an optional snooze. You can run it on a computer without uploading the CSV.

XP-Sleep keeps partial readings on the chart. For activity estimates it requires motion or pulse to cover at least half the interval, or clear echoes in at least 80% of expected and received sonar frames. The last motion or clear echo must be less than four seconds old and the last pulse less than 15 seconds old for XP-Sleep to use that signal. Each signal qualifies separately. These rules limit the effect of short bursts and dropouts. They cannot establish whether someone slept.

If more than a minute passes between tracking updates, XP-Sleep marks that interval as a gap. It starts collecting fresh readings before checking for rest or an early wake-up. Your scheduled alarm stays set. After a missing or sparse pulse interval, XP-Sleep starts a new pulse baseline even if phone motion continued.

If Android delays the final update by a second or more, XP-Sleep discards readings that mix activity before and after the time limit. The report keeps earlier markers. A sound detected before the limit can appear without a recording if its clip finished too late.

**Tracking setup → Awake detection** lets you choose how long an awake marker lasts. A new marker starts its own interval. If a delayed update combines readings from before and after the end of settling or a marker, XP-Sleep keeps the known duration and leaves the mixed readings out of the estimate.

Each stretch of estimated rest starts with a quiet or very still interval. Restless movement can continue a stretch. After an awake interval, a pause, an unmeasured interval or a gap longer than five seconds, XP-Sleep waits for quiet before counting rest again. Only recorded seconds count. An awakening requires a change from rest to awake without a break in the readings. If the entire session consists of pauses, settling or gaps, the journal keeps the timeline and leaves the sleep estimate and score blank. That session adds no sleep debt.

XP-Sleep checks older zero-duration sleep estimates against their saved timelines when you open the journal or restore a full backup. It keeps measured zeros. A summary from an older CSV has no timeline to check, so XP-Sleep keeps the reported value.

XP-Sleep discards unfinished clips and buffered audio when settling ends or tracking loses an interval. A microphone interruption of at least one second also clears the buffer. A new clip starts with fresh audio.

**Journal → Recordings** appears when you have saved clips. Filter by wake date, sound or star, listen to one clip or a page of up to 12, and tap a label to open that sleep report. Leaving the screen or switching apps stops playback. Waveforms and peak levels come from the saved audio. A peak in dBFS measures the digital recording level; it cannot tell you the room’s loudness in decibels. Stars protect clips from automatic cleanup. Deleting a clip keeps its event label. Saving a WAV creates a separate, unencrypted copy.

**Settings → Home and mornings** lets you choose a launch tab, the screen to show after tracking, alarm list order and report notifications. Turn on **Rate before results** to record how rested you feel before viewing a new report. Tap a star or choose **Set exact rating** for quarter stars from 0 to 5. Zero counts as a rating. Skip or clear a rating to leave it out of comparisons.

**Trends** includes naps in daily totals. Scores, ratings, timing, tag comparisons and sensor averages use the longest main sleep per day. If two separate nights have the same sleep duration, XP-Sleep uses the one that ended later. The sleep windows view compares consecutive nights by their shared local clock time in bed. A quiet HRV comparison needs five continuous minutes of quiet RMSSD readings in each half of a session. It shows how the two averages differ; it cannot determine recovery.

**Sleep challenge** follows a daily duration or bedtime target for 7, 14 or 30 days. Duration includes naps. Bedtime uses the longest main sleep and ignores naps. If two entries that count toward the challenge overlap, XP-Sleep leaves the affected days out until you review the entries. A challenge never changes your alarms.

Choose **Compare trends** to line up two charts by date, such as bedtime and morning rating. Each chart shows all available readings on its own scale. Tap either chart or use the slider to inspect a day. The arrows jump between dates with both readings. **Same-day averages** uses only those dates and needs at least two.

For a smoother view, choose **14 days** or longer and tap **7-day average**. **90 days** and **Year** also offer a **30-day average**. The bold line uses the dates in your current filter. Each point needs a complete calendar window, a reading on that date and at least 4 of 7 or 15 of 30 days with readings. Gaps remain visible. Each chart counts its own readings.

Clock averages account for midnight. For example, 11 PM and 1 AM average to midnight. XP-Sleep hides a typical time when the mean distance from it exceeds three hours. This rule applies to charts, summaries and morning comparisons. **Sleep windows** still shows the individual nights.

**Morning rating patterns** plots how rested you felt against bedtime, sleep length or wake time. Choose all days, workdays or free days. Tap a dot or step through the dates to open a report. Each dot uses the longest main sleep on one matching sleep day. Zero stars counts; unanswered ratings stay out. Clock times use the recorded zone and wrap across midnight.

The line shows the average change in stars per hour from a least-squares fit. It needs seven rated nights, an hour of spread and at least 30 minutes of spread after removing both extremes. For clock times, the observations must fit within less than 12 hours. XP-Sleep hides the line if removing one night can erase or reverse its direction. A pattern describes your recorded nights. It cannot predict the best bedtime for you.

Under **Tags and sleep**, open a tag to compare nights with and without it. Choose a measure to see each group’s average, the number of nights and the difference. Each group needs at least two readings. A tag on a nap stays with that nap. Clear the tag filter to see these comparisons.

**Weekly review** compares the seven sleep days ending on the selected date with the previous 60 days. It applies the same tag filter to both periods. Each measure needs three recent nights and seven earlier nights with a reading. Days with only naps stay out of this comparison. A nap alongside a main sleep still counts toward daily sleep. Large gaps in tracking take priority over suggestions about sleep duration.

Select a date range in **Trends → Export sleep diary (PDF)** for a printable summary. The PDF follows your sleep-day and tag filters. It omits tag names, notes, dreams, audio and internal record IDs. Readings and morning ratings are optional. Store the PDF privately: it has no passphrase.

- **Settings → Score and trends** adjusts the duration and efficiency weights, free days and sleep-day cutoff. Midnight groups entries by wake date. For shift work, choose a different cutoff and label each sleep day by its start or end date. If the clock skips the cutoff, that day starts when the clock jumps forward. If the clock repeats it, the first occurrence starts the day. These choices leave journal timestamps and alarms unchanged.
- Unconfirmed timers, entries under one minute, excluded entries and sessions with more than half their time unmeasured stay out of trends. Overlapping eligible entries exclude the affected days until you resolve them.
- Morning comparisons use up to 28 earlier sleep days and need three recorded nights per measure. Missing days add no debt. Tag comparisons describe associations; they cannot establish cause.
- **Journal → Add sleep → Forgot to track?** can suggest screen-off intervals on Android 10 or later. Optional Usage access lets XP-Sleep read screen and restart times when you request a search. Review the times yourself. A screen-off interval alone cannot establish sleep.

### Check sonar

The frequency comparison checks how clearly the microphone receives the tone. Even a strong signal can give misleading readings. In **Tracking setup → Test sensors**, compare **Sonar movement** while lying still and while turning over. Fans, pets, another person and small differences between the speaker and microphone clocks can affect the result. If movement stays high when you’re still or the phone misses your turns, turn off sonar. Use a fixed alarm while testing.

XP-Sleep looks for a repeating pattern across 30 seconds of clear echoes before showing a breath estimate. It starts over after settling, a weak echo, a tracking gap or a microphone interruption of at least one second. In simulations, a drifting signal sometimes produced a rate with no breathing present, and some reflections produced twice the rate of the movement. A blank reading means the app couldn’t identify a sustained pattern. Neither a rate nor a blank reading can confirm whether someone is breathing.

## Back up and move data

Open **Settings → Your data** or the import/export action in **Journal**. Finish tracking before a full backup or import. Choose a folder on the device.

| File | Contents | Use |
| --- | --- | --- |
| `.xpsleep` | Passphrase-protected full backup | Preferred for storing or moving private data. Keep the passphrase separately; there is no reset service. |
| `.zip` | Plain full backup with a manifest, JSON records and optional WAV clips | Restore timelines, events, notes, settings and regular alarms. Anyone with the file can read it. |
| XP-Sleep `.csv` | UTF-8 summaries, one row per entry | Spreadsheet analysis and summary imports. Use a full backup for intervals, audio, alarms and settings. |
| Sleep as Android `sleep-export.csv` or `sleep-export.zip` | History in the [published CSV format](https://sleep.urbandroid.org/docs/devs/csv.html) | Import history. The ZIP reader uses the embedded `sleep-export.csv` only. |

Tap **Choose file**, check the preview and confirm what to restore. Matching entries normally stay untouched. A full backup can explicitly replace matching entries with the same ID and start time, including their notes and recordings. Other conflicts are skipped. Replacing the alarm schedule removes the existing schedule and pending snoozes. Optional sensors, new clip recording and automatic starts require separate choices.

When you replace matches, XP-Sleep leaves identical entries and recordings in place. Their retention dates stay the same. It restores missing or changed clips from the backup if you select **Import audio clips**. Turning this option off removes existing clips from the entries you replace.

If you edit a journal entry during review, review the import again before saving. A change to preferences affects restoring preferences, and a new snooze requires another confirmation before replacing alarms. Wait until a ringing alarm is dismissed. After restoring, reconnect accessories and reselect external audio files on the new phone. Check several reports and alarms before removing the original copy.

Sleep as Android imports preserve available timestamps, comments, tags, motion, noise, events and supported vital signs. XP-Sleep reads both `HR-<timestamp>-<value>` and `HR:<timestamp>:<value>` in measurement columns. The same formats work for oxygen (`SPO2`) and respiratory rate (`RR`). Text in a comment stays a comment. Matched stage intervals come from the source. At a shared timestamp, the previous stage ends before the next one starts.

Some files show REM starting during a Deep interval and both ending together. XP-Sleep shows Deep until REM starts, then REM until the shared end. The chart and timeline CSV count that time once. Tracking gaps interrupt the chart. The original markers stay in the event history.

During a repeated clock hour, XP-Sleep uses the record ID to distinguish the two possible start times when it agrees with the recorded local time. If the ID is missing, XP-Sleep checks the end time and duration. When neither resolves the ambiguity, it uses the first occurrence. XP-Sleep uses `Hours` for the recording duration and falls back to the time interval if needed. Sleep time stays within that interval.

Some exports show only the minute a recording ended. XP-Sleep uses a stop event in that minute to recover the seconds, including for short trials. It can also use the end of a paired sleep stage or tracking gap. During a clock rollback, those markers can identify which occurrence of the minute ended the recording. A precise end time in the file takes priority. If a noise row ends early, the remaining intervals have no noise reading.

Sleep as Android uses [LenAdjust for awake minutes](https://forum.urbandroid.org/t/is-it-possible-to-include-wake-in-the-sleep-export-zip/15679/2), including settling and pauses. XP-Sleep follows the [documented examples](https://sleepdiary.github.io/core/src/SleepAsAndroid/): `-12` deducts 12 minutes, `-1` deducts one minute and `-1.0` marks a manual record. It applies a negative whole-minute adjustment only when it fits the recording. If `Hours` and both timestamps are available, the durations must differ by less than a minute. Other values stay in the report for reference. Review the adjustment count before importing and compare a few nights with the original app. Keep the original export.

Existing entries keep their saved sleep time. XP-Sleep backups and summary CSV files carry the result, so restoring them never deducts the same time twice. The CSV field `imported_adjustment_applied` records whether the deduction contributed to the saved estimate.

The chart groups imported pulse, oxygen and breathing readings by the source’s motion and noise intervals. A reading outside those intervals appears in its own one-second interval. The original timestamps remain in the event history. Gaps stay blank.

XP-Sleep reads an explicit `0` in a Sleep as Android `Rating` field as zero stars. Blank and negative ratings stay unanswered. Older XP-Sleep files used zero for missing ratings. New XP-Sleep CSV files use `rated_zero` to distinguish the two.

When analyzing an XP-Sleep CSV, filter on `has_sleep_estimate` before averaging `sleep_seconds`. A value of `false` marks an unconfirmed timer or a session without a sleep estimate. A measured zero has `has_sleep_estimate` set to `true`.

## Privacy

The app declares no `INTERNET` permission and has no cloud service, analytics or Android automatic backup. The journal and clips live in private app storage. Alarm scheduling data is available during Direct Boot. Exported files, screenshots and copies made in other apps are outside XP-Sleep’s control. **Settings → Hide screen contents** blocks screenshots and recent-app previews on supported Android devices.

Permissions follow the features you use. Microphone access supports sonar and sound analysis. Nearby devices supports Bluetooth; Android 8–11 also requires location permission for a Bluetooth scan. Camera and NFC are for dismissal tasks. Notifications, foreground services, wake locks and alarm permissions support overnight tracking and ringing. You can use phone motion without microphone access.

## Build from source

Use JDK 17, Android SDK Platform 36 and the included Gradle wrapper. Open the repository in Android Studio or point `ANDROID_HOME` at the SDK. The first build downloads dependencies. On Windows, replace `./gradlew` with `.\gradlew.bat`.

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assemblePreview
python quality/preview.py
```

The installable preview is `app/build/outputs/apk/preview/app-preview.apk`. The optional [APK check](quality/README.md#check-the-installable-preview) uses Python 3.11 or later and Android Build Tools. With a device connected, use `adb -s SERIAL install -r app/build/outputs/apk/preview/app-preview.apk`. Replace `SERIAL` with the intended device’s serial. The application ID is `com.seemantgeolabs.xpsleep`.

For development, use `:app:assembleDebug`. Run Android tests only on a disposable emulator: they create journal entries, change preferences, request permissions and ring alarms. See [verification](quality/README.md) for instrumentation, virtual Bluetooth tests, coverage and mutation testing.

## Scope and license

XP-Sleep is an independent local implementation. It has no Sleep as Android account connection, cloud sync, remote device service or bundled proprietary wearable integrations. It makes no claim of complete feature parity or clinical validation.

Project source: [MIT](LICENSE). The bundled Manrope font uses the [SIL Open Font License](app/src/main/assets/Manrope-OFL.txt). The YAMNet model and third-party libraries have separate [notices](app/src/main/assets/NOTICE.txt) and [license terms](app/src/main/assets/Apache-2.0.txt).
