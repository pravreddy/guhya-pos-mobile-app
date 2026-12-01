# FastPOS — Mobile app (Android now, iOS later)

A **thin native shell** around the FastPOS web app. It exists for one reason:
**a browser cannot open a TCP socket**, so it can never talk to a thermal printer
on the restaurant's LAN. This app can.

Everything else — cashier, kitchen, bills, menu, attendance — stays in the web
app, unchanged. One codebase, one deploy. A fix we push today reaches every
tablet immediately, with **no app update and no Play Store review**.

```
        FastPOS web app (app.fastpos.in)
                    |
              Capacitor WebView
                    |
        +-------------------------+
        |   Kotlin print agent    |   <- the only native code
        |   poll -> socket -> print |
        +-------------------------+
                    |
        192.168.29.85:9100   (kitchen)
        192.168.29.86:9100   (chaat counter)
```

---

## Release to Google Play — the short version

GitHub builds the app; nothing needs installing on a laptop.

0. Once: `mkdir -p .github/workflows && git mv release/android.yml .github/workflows/android.yml`
   (the GitHub build; it ships in `release/` because tools may not write into `.github/`).
1. Once: `./release/make-upload-key.sh` (makes the signing key, puts it in GitHub Secrets).
2. `git push` → **Actions → Android app → Artifacts** has the signed `.aab`.
3. Upload it in Play Console → Internal testing. Every answer the Play forms ask
   for, the listing text, icon, feature graphic and screenshots are in
   **[store/PLAY-STORE.md](store/PLAY-STORE.md)**.
4. Next versions: bump `version` in `package.json`, `git tag v1.0.1 && git push --tags`.
   With `PLAY_SERVICE_ACCOUNT_JSON` in Secrets it goes to Internal testing by itself.

Targets **Android 16 (API 36)**, which Google Play requires since 31 Aug 2026
(Capacitor 8). `versionCode` is minutes since 2026, so it always goes up.

---

## Build it on a Mac (only to test on a tablet)

**Prerequisites:** Node 22+, JDK 21, Android Studio Otter (2025.2.1) or newer
with the SDK, `ANDROID_HOME` set. (`./setup.sh release` makes the Play build
the same way, using `~/.fastpos-android/release.env`.)

```bash
cd ~/Projects/github/guhya-pos-mobile-app
chmod +x setup.sh
./setup.sh
```

That will:
1. install Capacitor
2. generate the `android/` project
3. copy our Kotlin in (print agent, plugin, MainActivity)
4. patch `AndroidManifest.xml` (permissions, the foreground service, cleartext for
   LAN sockets)
5. build a **debug APK**

Output:
```
android/app/build/outputs/apk/debug/app-debug.apk
```

**Install on a tablet** (USB debugging on):
```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

**Or open in Android Studio** (for the emulator, or to sign a release):
```bash
npm run android
```

---

## Turn on printing (this is the whole point)

The owner **never types an IP or a key into the tablet.** They just:

1. Open the app → **log in to FastPOS as normal**.
2. **Settings → Printers** → add each printer (name + IP + port).
3. In the same card, tap **"Print from this device"**.

That's it. The web app fetches its own agent key from the server and hands it to
the native service. The service then polls, prints, and reports back.

Once it's on you get:
- **● Printing from this device** — live status and a count of tickets printed
- **Check** next to each printer — proves *this device* can reach *that printer*,
  before a real order finds out the hard way

> Turn it on for **one** device — the one that stays on in the restaurant, on the
> same wifi as the printers. Usually the counter tablet.

---

## How it works

- The agent **PULLS**: every ~2s it asks `GET /api/agent/jobs/` with an
  `X-Agent-Key` header. So the restaurant needs **no port forwarding, no firewall
  change, no static IP, no VPN.** Our server never reaches into their network.
- Each job carries **its own target `ip:port`** plus base64 **ESC/POS bytes**. The
  agent doesn't parse or understand the ticket — it opens a socket and writes the
  bytes. All the intelligence stays on the server, so **fixing a receipt layout is
  a server deploy, not a re-install on every restaurant's device.**
- It runs as a **foreground service**. Android kills background threads when the
  screen sleeps, and a kitchen ticket that arrives 40 minutes late is worse than
  no ticket. The persistent notification is the price of staying alive — and it
  doubles as a status light.
- The agent is a **device, not a user**. Its key only lets it fetch print jobs and
  report them done. It cannot read a bill, a customer, or a price. If a tablet is
  lost, the owner taps **Generate new key** and it's dead.

## Files

| File | What it is |
|---|---|
| `capacitor.config.json` | Points the WebView at `app.fastpos.in` |
| `native/PrintAgentService.kt` | The agent: poll → LAN socket / USB / Bluetooth → confirm |
| `native/UsbPrinter.kt`, `native/BtPrinter.kt` | USB (OTG) and Bluetooth (SPP) printers |
| `native/fastpos.gradle` | Kotlin, version numbers, release signing (applied to the generated build) |
| `native/res/` | The launcher icon at every density |
| `release/make-upload-key.sh` | One-time: the Play upload key + GitHub Secrets |
| `.github/workflows/android.yml` | Builds (and uploads) the app on GitHub |
| `store/` | Play listing: text, answers, icon, feature graphic, screenshots |
| `native/FastPosPrintPlugin.kt` | Bridge so the web app can enable / probe / status |
| `native/MainActivity.kt` | Registers the plugin; asks for camera + notifications |
| `setup.sh` | Generates `android/`, installs the above, patches the manifest |
| `www/index.html` | Only ever seen if the server is unreachable |

`android/` and `node_modules/` are **generated and gitignored** — never edit them
by hand. Change `native/` and re-run `./setup.sh`. If the build ever goes strange,
delete `android/` and run it again.

---

## iOS, when you want it

Same folder, same web app:

```bash
npx cap add ios
npx cap open ios     # opens Xcode (needs npm i @capacitor/ios@8.6.3)
```

Needs Xcode (free, Mac App Store, ~10 GB), and an Apple Developer account
($99/year) to put it on a real device or the store.

⚠️ **But be honest about what iOS buys you.** The features that justify a native
app at all are Android-only:

| | Android | iOS |
|---|:---:|:---:|
| The POS itself (WebView) | ✅ | ✅ |
| **Silent LAN printing** | ✅ | ⚠️ restricted |
| **Swiggy/Zomato notification capture** | ✅ | ❌ never (Apple forbids it) |
| Kiosk lock | ✅ | ⚠️ limited |

So an iOS build is a nice wrapper around a web app that already works fine in
Safari. Capacitor gives you that door for free — just don't spend real effort
walking through it. **Android is the platform that matters.**

---

## ⚠️ Things that would otherwise bite you

- **Camera permission is requested on launch.** Without it, **attendance photos and
  the menu photo-import silently break inside the app** — two features that work
  perfectly in Chrome. An easy trap.
- **No `usesCleartextTraffic`.** A raw socket to a printer on `192.168.x.x` isn't
  "cleartext traffic" to Android, so the app stays HTTPS-only.
- **The print service is type `connectedDevice`**, not `dataSync`: from Android 15
  a dataSync service is stopped after 6 hours a day. Play Console asks for a short
  declaration and a screen-recording for it (store/PLAY-STORE.md).
- **Only enable the agent on ONE device.** Two tablets both polling would race for
  the same job and you'd get double tickets.
