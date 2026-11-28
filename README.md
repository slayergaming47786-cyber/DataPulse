# DataPulse

A lightweight, 100% offline Android app built with Kotlin and Material 3 to monitor **Total Data**, **Mobile Data**, **Wi-Fi Data**, and **SIM 1 / SIM 2** mobile data usage with **Today**, **Monthly**, and **Custom Date Range** filters.

---

## Features

- **Combined Total Overview**: View total combined data (`Mobile + Wi-Fi`) with download (`↓`) and upload (`↑`) breakdown and a Mobile vs Wi-Fi share bar.
- **Mobile & Wi-Fi Cards**: Separate cards showing exact RX/TX usage for Mobile Data and Wi-Fi via Android's `NetworkStatsManager`.
- **SIM-Wise Tracking (SIM 1 / SIM 2)**: Detects active SIM slots, carrier names, and the active default data SIM, logging mobile usage deltas locally in SQLite (`SimUsageDatabase`).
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
3. **Note on SIM-Wise Tracking**: Android 10–16 restricts third-party apps from reading historical per-SIM mobile stats directly. **Total Mobile Data** and **Wi-Fi Data** show full historical usage right away, while **SIM 1 vs SIM 2** split is tracked forward from installation (every 15 minutes in the background + on each app refresh).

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
├── MainActivity.kt          # Material 3 dashboard, date range filters, permission banners
├── DataUsageRepository.kt   # NetworkStatsManager queries, SIM slot lookup, delta tracking
├── SimUsageDatabase.kt      # SQLiteOpenHelper storing per-SIM RX/TX deltas
├── SimUsageWorker.kt        # Periodic 15-minute WorkManager job
└── ByteFormatter.kt         # Human-readable B / KB / MB / GB formatting
```
