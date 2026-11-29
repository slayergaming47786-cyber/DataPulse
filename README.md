# DataPulse

A lightweight, 100% offline Android app built with Kotlin and Material 3 to monitor **Total Data**, **Mobile Data**, **Wi-Fi Data**, and **SIM 1 / SIM 2** mobile data usage with **Today**, **Monthly**, and **Custom Date Range** filters — plus a **Scheduled Auto Data Cut-Off** firewall.

---

## Features

- **Combined Total Overview & SIM Filter**: View total combined data (`Mobile + Wi-Fi`) or filter the Total Data card directly to **SIM 1** or **SIM 2** (e.g. Jio / Airtel) with download (`↓`) and upload (`↑`) breakdown.
- **Scheduled Auto Data Cut-Off (No Root Required)**: Pick any preferred time (e.g. `3:45`) to automatically cut off **Mobile Data Only** (keeping Wi-Fi working) or **All Internet (Mobile + Wi-Fi)** using an on-device local `VpnService` sinkhole firewall until you manually tap **Resume Data** in the app or notification. Includes optional **Repeat daily** and immediate **Cut Off Now**.
- **Mobile & Wi-Fi Cards**: Separate cards showing exact RX/TX usage for Mobile Data and Wi-Fi via Android's `NetworkStatsManager`.
- **SIM-Wise Tracking (SIM 1 / SIM 2)**: Detects active SIM slots, carrier names, and the active data SIM (`getActiveDataSubscriptionId` on Android 11+), logging exact monotonic `TrafficStats` mobile deltas locally in SQLite (`SimUsageDatabase`) without bucket double-counting.
- **Background Sync**: Uses `WorkManager` (`SimUsageWorker`, every 15 minutes) plus foreground refresh to keep SIM-wise usage updated.
- **Flexible Date Filters**: Switch between **Today**, **Monthly**, and **Custom** date ranges (via `MaterialDatePicker`).
- **Adaptive Light & Dark Theme**: Material 3 DayNight UI (`minSdk 26` / Android 8.0+, `targetSdk 35`).

---

## Download & Install (APK)

1. Go to the [**Releases**](https://github.com/slayergaming47786-cyber/DataPulse/releases/latest) page.
2. Download **`app-debug.apk`** from the latest release assets.
3. Open the downloaded APK on your Android phone and allow installation from unknown sources if prompted.

---

## First-Time Setup on Phone

1. **Usage Data Access**: On first launch, tap **Grant Usage Access** (or go to *Settings → Apps → Special access → Usage data access → DataPulse*) and enable it so the app can read Mobile & Wi-Fi traffic counters.
2. **Phone Permission**: Tap **Allow SIM Access** (`READ_PHONE_STATE`) so DataPulse can detect **SIM 1**, **SIM 2**, carrier names, and the active data SIM.
3. **Auto Data Cut-Off Permissions**: When arming a scheduled cut-off for the first time, allow the local **VPN** prompt (so DataPulse can block traffic without root), notifications (for the persistent **Resume Data** button), and **Alarms & Reminders** (for exact-to-the-minute trigger on Android 12+).
4. **Note on SIM-Wise Tracking**: Android 10–16 restricts third-party apps from reading historical per-SIM mobile stats directly. **Total Mobile Data** and **Wi-Fi Data** show full historical usage right away, while **SIM 1 vs SIM 2** split is tracked forward from installation (every 15 minutes in the background + on each app refresh).

---

## Build from Source / GitHub Actions

- **CI Workflow**: Every push to `main` / `master` (or manual `workflow_dispatch`) triggers [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) using **JDK 17** and **Gradle 8.11.1** to run `gradle assembleDebug --stacktrace` and upload `DataPulse-Debug-APK`.
- **Local Build Requirements**:
  - JDK 17
  - Gradle 8.11.1
  - Android SDK (`compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`)
  ```bash
  gradle assembleDebug
  ```

---

## Project Structure

```text
app/src/main/java/com/datapulse/monitor/
├── MainActivity.kt             # Material 3 dashboard, SIM & date filters, Cut-Off controls
├── DataUsageRepository.kt      # NetworkStatsManager queries, TrafficStats SIM delta tracking
├── SimUsageDatabase.kt         # Singleton SQLiteOpenHelper storing per-SIM RX/TX deltas
├── SimUsageWorker.kt           # Periodic 15-minute WorkManager job
├── ByteFormatter.kt            # Human-readable B / KB / MB / GB formatting
├── CutoffPreferences.kt        # Persistent schedule, block mode, and active cut-off state
├── CutoffScheduler.kt          # Exact AlarmManager scheduling & cancellation
├── DataCutoffAlarmReceiver.kt  # Alarm receiver triggering the local VPN cut-off
├── DataCutoffVpnService.kt     # Local VpnService firewall with Wi-Fi bypass & Resume action
└── BootReceiver.kt             # Restores armed schedules / active cut-off after device reboot
```

---

## Changelog

- **v2.1.0**: Replaced `NetworkStatsManager` delta windowing with monotonic `TrafficStats` mobile counters to eliminate 2-hour bucket double-counting, added `getActiveDataSubscriptionId()` support on Android 11+, added `@Volatile` thread-safety and null-establish fallback in `DataCutoffVpnService`, dedicated white notification icon (`ic_shield_cutoff`), daily-repeat alarm jitter guard, rotation state persistence, and responsive button sizing.
- **v2.0.0**: Added Scheduled Auto Data Cut-Off (`VpnService` firewall) and SIM 1 / SIM 2 filter on the Total Data card.
- **v1.0.0**: Initial release with Total, Mobile, Wi-Fi, and SIM-wise data tracking.
