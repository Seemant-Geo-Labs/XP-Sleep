---
name: XP-Sleep
description: A private Android sleep journal, tracker and alarm clock.
colors:
  ink: "#0C1424"
  moon-white: "#F0F4FF"
  mist: "#B3C2D9"
  deep-water: "#111D31"
  lake: "#16233A"
  ridge: "#2C3D59"
  sea-glass: "#9DE5D6"
  on-sea-glass: "#073931"
  selected: "#214E50"
  on-selected: "#C0F6ED"
  periwinkle: "#B4C9FC"
  dusk: "#293D61"
  on-dusk: "#DBE7FF"
  apricot: "#FFCB8D"
  amber: "#51391F"
  on-amber: "#FFE1BE"
  error: "#FFB3AF"
  day: "#F6F8FE"
  day-text: "#142138"
  day-primary: "#00695F"
  day-secondary: "#38588E"
  day-tertiary: "#895114"
  black: "#000000"
typography:
  displayLarge:
    fontFamily: "Manrope"
    fontSize: "62sp"
    lineHeight: "68sp"
    letterSpacing: "-2.2sp"
    fontWeight: 550
  displaySmall:
    fontFamily: "Manrope"
    fontSize: "36sp"
    lineHeight: "42sp"
    letterSpacing: "-1sp"
    fontWeight: 550
  headlineLarge:
    fontFamily: "Manrope"
    fontSize: "32sp"
    lineHeight: "40sp"
    letterSpacing: "-0.9sp"
    fontWeight: 650
  titleLarge:
    fontFamily: "sans-serif"
    fontSize: "20sp"
    lineHeight: "26sp"
    letterSpacing: "-0.25sp"
    fontWeight: 600
  titleMedium:
    fontFamily: "sans-serif"
    fontSize: "17sp"
    lineHeight: "23sp"
    fontWeight: 500
  titleSmall:
    fontFamily: "sans-serif"
    fontSize: "15sp"
    lineHeight: "21sp"
    fontWeight: 500
  bodyLarge:
    fontFamily: "sans-serif"
    fontSize: "16sp"
    lineHeight: "24sp"
    fontWeight: 400
  bodyMedium:
    fontFamily: "sans-serif"
    fontSize: "14sp"
    lineHeight: "21sp"
    fontWeight: 400
  labelLarge:
    fontFamily: "sans-serif"
    fontSize: "16sp"
    lineHeight: "21sp"
    fontWeight: 600
  labelSmall:
    fontFamily: "sans-serif"
    fontSize: "12sp"
    lineHeight: "16sp"
    fontWeight: 500
rounded:
  extraSmall: "8dp"
  small: "12dp"
  medium: "18dp"
  large: "24dp"
  extraLarge: "30dp"
spacing:
  related: "8dp"
  gap: "12dp"
  inset: "16dp"
  side: "20dp"
  bottom: "36dp"
components:
  button-primary:
    backgroundColor: "{colors.sea-glass}"
    textColor: "{colors.on-sea-glass}"
    typography: "{typography.labelLarge}"
    rounded: "{rounded.medium}"
    padding: "10dp 12dp"
  button-tonal:
    backgroundColor: "{colors.dusk}"
    textColor: "{colors.on-dusk}"
    typography: "{typography.titleSmall}"
    rounded: "{rounded.medium}"
    padding: "10dp 14dp"
  warning:
    backgroundColor: "{colors.amber}"
    textColor: "{colors.on-amber}"
    rounded: "{rounded.medium}"
    typography: "{typography.bodyMedium}"
    padding: "{spacing.inset}"
  navigation:
    backgroundColor: "{colors.deep-water}"
    textColor: "{colors.mist}"
    typography: "{typography.labelSmall}"
  list-row:
    textColor: "{colors.moon-white}"
    typography: "{typography.titleMedium}"
    padding: "11dp 0dp"
  time-scene:
    rounded: "{rounded.extraLarge}"
    typography: "{typography.displayLarge}"
---

# Design System: XP-Sleep

## Overview

**Creative North Star: "Twilight almanac"**

At bedtime, the owner needs to see the time, check the next alarm and start tracking in dim light. A moon above a mountain lake gives the clock a familiar place on the screen. During tracking, the clock shows elapsed time and the moon moves toward the far shore.

In the morning, dates, durations and units take priority. A reader can follow a chart to the individual night, see where readings stopped and correct an estimate without losing the original measurements.

**Key characteristics:**

- One illustrated clock with a clear path to the dim bedside view.
- A prominent action and familiar Android controls for each task.
- Times, units and explanations next to the readings they describe.

## Colors

Use Material 3 color roles from `ui/Theme.kt`. The tokens above describe Night, the default theme, and the main Day and Black overrides.

- **Sea glass** marks primary actions and the selected destination. **Periwinkle** distinguishes bedtime, secondary controls and comparison data.
- **Apricot** draws attention to the upcoming alarm and conditions that need review. Use the amber container with its paired foreground for warnings. Use the error role when an action fails.
- **Ink** is the page surface. Use mist for supporting text and a single ridge divider between adjacent rows.
- **Day** uses dark lettering on a cool, pale surface. **Black** puts Night text on black with a darker navigation surface. **System** follows Android's light or dark preference. The lake keeps its twilight sky in every theme.

## Typography

Bundle Manrope for display and headline roles. `Theme.kt` maps the medium and semibold font entries to variable weights 550 and 650. Use Android's sans-serif family for titles, body copy and controls. The theme requests tabular numerals.

Use display sizes for the clock and alarm times. Use a headline for the current destination, a large title for each section and a medium title for the row that opens a control. Put the units in the same text as the value. Respect the user's clock format, font scale and locale.

## Layout

Use `Body` for scrolling content. Leave 20 dp on each side, 4 dp above the first item and 36 dp below the last. A section heading has 20 dp above it and 8 dp below it. Keep the system bars, display cutouts and keyboard clear.

Below 600 dp, place Sleep, Alarms, Sounds, Journal and Trends in the bottom bar. At 600 dp, reserve 80 dp for the navigation rail. When the rail has less than 410 dp of usable height, show icons with spoken names. Size all five labels together so the longest name fits on one line, including at large font scales. Nested pages use a back arrow and Android Back.

Sleep, Sounds and Trends can use up to 1050 dp. `AdaptiveBody` splits the available content into independently scrolling panes at 656 dp, or 780 dp when font scale exceeds 1.25. Other destinations use up to 730 dp. Measure available content after the rail and system insets.

## Elevation & Depth

Navigation sits on the low surface with zero tonal elevation in the bottom bar. Group journal and settings rows with spacing and dividers. Reserve tinted containers for actions, selections and messages. Let Material handle elevation for menus and dialogs.

## Shapes

Use the medium radius for primary buttons, tonal buttons and banners. Clip the lake to the extra-large radius. Filter chips, switches and selection indicators retain their Material shapes. Keep touch targets at least 48 dp across.

## Components

- **Clock.** `ui/Horizon.kt` draws an original vector landscape in a 380 × 246 coordinate space. Keep the time against the darker sky on the left. The moon stays round across aspect ratios. Tapping the scene opens the bedside clock.
- **Actions.** `Primary` fills the available width with a minimum height of 58 dp. `Secondary` has a minimum height of 50 dp. Keep the icon and label together. Center wrapped labels and allow the height to grow with the text.
- **Rows and switches.** `ListRow` has a minimum height of 60 dp. Pair a short title with an optional explanation and one trailing control. A switch and its label share one touch target and one spoken state.
- **Choices.** Wrap small sets of filter chips with an 8 dp horizontal gap. Long lists of timing options open in a scrollable menu. Show a check mark and expose the selected state to accessibility services.
- **Warnings.** Place `Banner` next to the affected action. State what happened, how it affects the night and where the owner can fix it. Use a snackbar for brief confirmations.
- **Charts.** Pair each plot with values, date or time, units and accessible controls. Keep gaps visible. A comparison shares the cursor and lets each measure keep its own scale.
- **Dialogs.** Keep confirmation and cancellation accessible while longer explanations scroll. Recheck the reviewed record or alarm before applying a change.

## Do's and Don'ts

### Do:

- **Do** show the next armed alarm and explain a delayed sound before tracking starts.
- **Do** distinguish a zero reading from missing data and a personal rating from an estimate.
- **Do** check compact and expanded layouts, landscape, large type and light and dark themes on Android.

### Don't:

- **Don't** rely on color alone to convey an alarm failure, a selection or a gap.
- **Don't** draw a trend line across a day without readings.
- **Don't** present movement, pulse or room sound as a confirmed sleep stage.
