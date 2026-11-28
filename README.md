# DataPulse — Mobile, Wi-Fi & SIM-Wise Data Usage Monitor (One UI 8.5 / Android 16 Ready)

Ek lightweight, 100% offline Android app jo aapke Samsung (One UI 8.5 / Android 16) ya kisi bhi Android 8+ phone par **Total Data**, **Mobile Data**, **Wi-Fi Data**, aur **SIM 1 / SIM 2** usage dikhata hai — **Today**, **Monthly**, aur **Custom Date Range** filters ke saath.

## GitHub se APK kaise banaye (Bina PC / Android Studio ke)

1. Is ZIP file ko extract (unzip) kar lein.
2. GitHub par ek naya repository banayein (e.g., `DataPulse`).
3. Extract kiye hue **saare files aur folders** (including `.github/workflows/build-apk.yml`) ko us repository mein upload / push kar dein.
4. Repository ke **Actions** tab mein jaayein — **"Build Android Debug APK"** workflow automatically start ho jayega (ya aap manually **Run workflow** par click kar sakte hain).
5. 2–3 minute mein build complete hone par us workflow run par click karein aur neeche **Artifacts** section se **`DataPulse-Debug-APK`** download karke unzip karein.
6. `app-debug.apk` ko apne Samsung phone mein install karein.

## Phone mein First-Time Setup (One UI 8.5)

1. App open karne par **Usage Data Access** permission allow karein (*Settings → Apps → Special access → Usage data access → DataPulse*).
2. **Phone State** permission allow karein taaki app aapke **SIM 1** aur **SIM 2** ke carrier names (Jio, Airtel, etc.) aur active mobile data SIM ko detect kar sake.
3. **Note on SIM-Wise Tracking:** Android 10–16 security rules ki wajah se third-party apps purana SIM-wise split history direct read nahi kar sakte. **Total Mobile Data** aur **Wi-Fi Data** aapko turant full history (Today / Monthly / Custom) dikhayenge, aur **SIM 1 vs SIM 2** split app install hone ke baad se automatically background mein (har 15 minute + har app open par) track hota rahega.
