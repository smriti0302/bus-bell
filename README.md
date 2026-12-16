# Bus Bell

Rings your phone a set number of minutes before you reach your stop. Android 10 or newer.

## Get the APK

### Option A: GitHub builds it (nothing to install)
1. Create a new **private** GitHub repository and push this folder to it.
2. Open the **Actions** tab and wait for "Build APK" to finish.
3. Open that run and download **bus-bell-apk**. The APK is inside the zip.

### Option B: build on Windows
1. Install Node 24 and Android Studio (open it once so it installs the Android SDK).
2. In the VS Code terminal (PowerShell), in this folder:

```powershell
npm install
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
npm run apk
```

The APK is at `android\app\build\outputs\apk\debug\app-debug.apk`.

Copy the APK to the phone, open it, and allow installing from that app when asked.

## First run on the phone
1. Allow precise location and notifications.
2. Open **Phone checks and settings** and fix everything listed. Battery saving matters most.
   On Xiaomi, Oppo, Vivo and Realme phones, also turn on **Autostart** for Bus Bell in the phone's settings.
3. Press **Try the ring**, lock the phone, and wait 5 seconds.
4. Take one trip awake before relying on it asleep.

## Commands
| Command | What it does |
|---|---|
| `npm start` | Work on the screens in a browser (pretend trip, no alarm) |
| `npm run update-buses` | Download the latest bus routes, then rebuild the APK |
| `npm run apk` | Build the APK (Windows) |

## Where things are
| File | Job |
|---|---|
| `src/app/app.ts`, `app.html` | The whole screen |
| `src/app/buses.ts` | Bus, stop and distance lookups |
| `src/app/bell.ts` | Link between Angular and Android |
| `scripts/build-buses.mjs` | Node script that makes `public/buses.json` |
| `android/.../TrackerService.java` | Follows your location and keeps moving one system alarm |
| `android/.../Eta.java` | Arrival time maths |
| `android/.../RingService.java`, `RingActivity.java` | Sound, vibration and the full-screen alarm or call |

## Bus data
From https://github.com/Vonter/bmtc-gtfs under the Open Database License (ODbL). It is an unofficial copy of
the Namma BMTC app's data, so some routes may be missing or out of date. Some contents are copyright BMTC.

`android/app/debug.keystore` is a throwaway signing key for personal installs. Make a private one before publishing.
