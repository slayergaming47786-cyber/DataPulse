# DataPulse

A lightweight, 100% offline Android app built with Kotlin and Material 3 to monitor **Total Data**, **Mobile Data**, **Wi-Fi Data**, and **SIM 1 / SIM 2** mobile data usage with **Today**, **Monthly**, and **Custom Date Range** filters — plus a **Scheduled Auto Data Cut-Off (0 KB Shutdown)** firewall and **Schedule Screen On** timer.

---

## Features

- **Combined Total Overview & SIM Filter**: View total combined data (`Mobile + Wi-Fi`) or filter the Total Data card directly to **SIM 1** or **SIM 2** (e.g. Jio / Airtel) with download (`↓`) and upload (`↑`) breakdown across **Today**, **Monthly**, and **Custom** ranges.
- **Scheduled Auto Data Cut-Off (0 KB Shutdown, No Root Required)**:
  - Pick an exact **Date + Time (AM/PM)** to automatically shut down all internet traffic (**Total Shutdown 0 KB** — IPv4/IPv6 routes + DNS sinkhole + `setUnderlyingNetworks(emptyArray())`) or **Mobile Data Only** (keeping Wi-Fi working) until you manually tap **Resume Data** in the app or notification.
  - Includes **Repeat daily**, immediate **Cut Off Now**, **Battery Optimization** bypass prompt, and `onTaskRemoved` self-restart so Samsung/Android does not kill the firewall in the background.
- **Schedule Screen On**: Pick an exact **Date + Time (AM/PM)** to keep your display awake (`FLAG_KEEP_SCREEN_ON` + foreground `KeepScreenOnService` wake lock) until that exact moment, then automatically release the screen so it turns off normally.
- **Mobile & Wi-Fi Cards**: Separate cards showing exact RX/TX usage via Android's `NetworkStatsManager`.
- **SIM-Wise Tracking (SIM 1 / SIM 2)**: Queries OS per-SIM `NetworkStatsManager` where permitted (Android 8–9 / single-SIM full OS history) and tracks Dual-SIM Android 10–16 live via monotonic `TrafficStats` deltas (every 5s in foreground + every 15m in `WorkManager` + instant SIM-switch refresh).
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
3. **Auto Cut-Off & Keep-Alive Permissions**: Allow the local **VPN** prompt, **Notifications**, **Exact Alarms**, and **Disable Battery Optimization** ("Keep Alive") so scheduled cut-offs and screen-on timers fire on time and never get killed in the background.
4. **Note on SIM-Wise Tracking**: Android 10–16 restricts third-party apps from reading historical per-SIM stats directly on Dual-SIM devices. Single-SIM devices display full OS history; Dual-SIM devices display live tracked SIM 1 / SIM 2 usage from install alongside the full range Mobile total.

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
├── MainActivity.kt             # Material 3 dashboard, SIM/date filters, Cut-Off & Screen-On UI
├── DataUsageRepository.kt      # NetworkStatsManager queries, OS per-SIM + TrafficStats tracking
├── SimUsageDatabase.kt         # Singleton SQLiteOpenHelper storing per-SIM RX/TX deltas
├── SimUsageWorker.kt           # Periodic 15-minute WorkManager job
├── ByteFormatter.kt            # Human-readable B / KB / MB / GB formatting
├── CutoffPreferences.kt        # Persistent cut-off date, time, block mode & active state
├── CutoffScheduler.kt          # Exact AlarmManager scheduling & self-restart helper
├── DataCutoffAlarmReceiver.kt  # Alarm receiver triggering & reviving the 0 KB VPN cut-off
├── DataCutoffVpnService.kt     # Local VpnService firewall (0 KB sinkhole + onTaskRemoved revive)
├── ScreenOnPreferences.kt      # Persistent Schedule Screen On target date/time & state
├── ScreenOnScheduler.kt        # Exact AlarmManager stop scheduler for Schedule Screen On
├── ScreenOnAlarmReceiver.kt    # Releases wake lock & stops KeepScreenOnService at target time
├── KeepScreenOnService.kt      # Foreground service keeping display awake until scheduled time
└── BootReceiver.kt             # Restores armed schedules, cut-off VPN & screen-on after reboot
```

---

## Changelog

- **v2.2.0**: Added custom **Date + Time (AM/PM)** picker for Auto Data Cut-Off, hardened **Total Shutdown (0 KB)** (`setUnderlyingNetworks(emptyArray())`, IPv6 DNS sinkhole, `onTaskRemoved` auto-restart, Battery Optimization prompt), improved **SIM 1 / SIM 2** filtering across Today/Monthly/Custom (OS per-SIM query + single-SIM full OS history + 5s live foreground refresh + SIM-switch receiver + range Mobile comparison), and added **Schedule Screen On** until customized Date & Time.
- **v2.1.0**: Switched SIM delta tracking to monotonic `TrafficStats`, added `getActiveDataSubscriptionId()`, VPN `@Volatile` safety & null-establish fallback, `ic_shield_cutoff`, and rotation state persistence.
- **v2.0.0**: Added Scheduled Auto Data Cut-Off (`VpnService` firewall) and SIM 1 / SIM 2 filter on the Total Data card.
- **v1.0.0**: Initial release with Total, Mobile, Wi-Fi, and SIM-wise data tracking.
