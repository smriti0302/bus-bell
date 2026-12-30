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

## Google Maps (the "A place" tab)
The map and place search use Google Maps and need a key. Once:
1. Go to console.cloud.google.com, create a project, and add a billing account (a card is required;
   normal personal use stays within the monthly free usage).
2. APIs & Services > Library: enable **Maps JavaScript API** and **Places API (New)**.
3. APIs & Services > Credentials > Create credentials > API key. Edit it:
   - Application restrictions: **Websites**, add `https://localhost/*` (the phone app) and `http://localhost:4200/*` (`npm start`).
   - API restrictions: only **Maps JavaScript API** and **Places API (New)**.
4. GitHub repo > Settings > Secrets and variables > Actions > New repository secret: `GOOGLE_MAPS_KEY`.
5. For `npm start` on your computer, create `public/maps.json` containing `{"key": "YOUR_KEY"}` (it is not committed).

Without a key the app still works: bus routes and bus stop search are offline, only the map is hidden.

## Free and Pro
Free: bus or place, one ring, alarm or call. Pro (one-time purchase, product ID `pro`): second ring,
missed-stop rescue, wrong-bus warning, Home and Office cards (tap to start; ⋯ to change, message people, add to home screen or remove), trusted contacts
(message some or all by SMS or WhatsApp, and per saved trip a message when the alarm rings), live traffic.

**Automatic SMS is in the test APK only.** Google Play lets only default SMS apps hold the SEND_SMS
permission, so it is declared in `android/app/src/debug/AndroidManifest.xml` and never reaches the Play build.
In the Play build the alarm shows a notification instead: one tap opens the SMS app (or WhatsApp) filled in.
WhatsApp messages always need you to press send. The test APK has a switch to turn Pro on without paying. The Google Play version does not.

## Publish on Google Play
1. **Make your upload key (once).** Actions tab > "Make upload key (run once)" > Run workflow.
   Download `upload-key-KEEP-PRIVATE`, then in GitHub: Settings > Secrets and variables > Actions >
   New repository secret. Add `UPLOAD_KEYSTORE_BASE64` and `UPLOAD_KEY_PASSWORD`, each pasted from the
   .txt file of that name. Keep the zip safe (not in the repo), then delete that workflow run.
2. **Build.** Every push now also makes `bus-bell-for-google-play` (an .aab file) next to the APK.
   Each build gets a higher version number automatically.
3. **Play Console.** Create the app, choose "Use Play App Signing", and upload the .aab to Closed testing.
   Add your 12 testers and keep them for 14 days.
4. **Make the product.** Monetize > Products > One-time products > Create, ID `pro`, set the price, Activate.
   Add yourself under Settings > License testing to test buying without being charged.
5. **App content forms.** Privacy policy (host `store/privacy-policy.md` publicly, e.g. as a public Gist),
   Data safety (location: used on device, not collected), Foreground service (location: navigation /
   trip tracking, media playback: alarm sound), Full-screen intent (alarm), Exact alarm (alarm clock).
   Record a 30-second screen video of starting a trip and the ring for the reviewers.
6. Store text is in `store/listing.md`.

The Play version is signed with a different key, so uninstall the test APK before installing from Play.
The bus data licence (ODbL) asks you to share `public/buses.json` openly, e.g. in a public Gist.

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
| `android/.../Store.java` | Google Play purchase of Pro |
| `android/.../StartTripActivity.java` | Home screen shortcuts for saved trips |
| `android/.../Messages.java` | SMS and WhatsApp to trusted contacts |
| `scripts/build-buses.mjs` | Node script that makes `public/buses.json` |
| `android/.../TrackerService.java` | Follows your location and keeps moving one system alarm |
| `android/.../Eta.java` | Arrival time maths |
| `android/.../RingService.java`, `RingActivity.java` | Sound, vibration and the full-screen alarm or call |

## Bus data
From https://github.com/Vonter/bmtc-gtfs under the Open Database License (ODbL). It is an unofficial copy of
the Namma BMTC app's data, so some routes may be missing or out of date. Some contents are copyright BMTC.

`android/app/debug.keystore` is a throwaway signing key for personal installs. Make a private one before publishing.
