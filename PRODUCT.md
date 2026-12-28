# XP-Sleep

<!-- impeccable:product-schema 1 -->

## Platform

android

## Stack

Native Kotlin and Jetpack Compose. Android manages alarms, foreground services,
runtime permissions and access to user-selected files.

## Users

An Android phone owner who wants to track sleep at home, wake up on time and
make sense of the night in the morning. A Bluetooth sensor is optional.

## Product Purpose

Cover the sleep, wake and analysis workflows of Sleep as Android in a private,
phone-first app. Starting a night, managing alarms and reviewing results are
equally important.

## Positioning

Sleep records belong to the user. The phone does the work locally. The user
chooses when and where to move an archive or a spreadsheet.

## Operating Context

Bedtime and overnight use in a quiet room, waking from the lock screen, and
reviewing nights or longer trends during the day. Support existing sleep history.

## Capabilities and Constraints

- Local data only. No cloud account, automatic uploads, analytics or server.
- Support phone motion tracking, optional sonar and Bluetooth sensors.
- Provide alarms, wind-down tools, a journal, reports and data controls.
- Import Sleep as Android CSV. Import and export XP-Sleep CSV and provide full
  local backup and restore.
- The user's exact phone, Bluetooth sensor model and Android version are open.
  Sensor support depends on the hardware and permissions.

## Evidence on Hand

The initial repository contains a project name, description and MIT license.
There are no personal records, hardware measurements or validation studies.

## Product Principles

- Make the next alarm and current tracking state clear at a glance.
- Preserve useful offline workflows when optional permissions are denied.
- Distinguish observations, user-entered facts and estimates.
- Give the owner control over sensitive audio, retention and file transfers.
