#!/usr/bin/env bash
#
# One-shot setup for the FastPOS Android app.
#
#   ./setup.sh          -> install deps, generate android/, install our Kotlin,
#                          patch the manifest, build a debug APK
#
# Re-runnable: it re-applies the native files after any `npx cap add android`.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

PKG_DIR="android/app/src/main/java/in/fastpos/app"
MANIFEST="android/app/src/main/AndroidManifest.xml"

say() { printf "\n\033[1;32m==> %s\033[0m\n" "$1"; }
warn() { printf "\033[1;33m!! %s\033[0m\n" "$1"; }

# ---------------------------------------------------------------- checks
command -v node >/dev/null || { echo "Node.js not found. brew install node"; exit 1; }
if [ -z "${ANDROID_HOME:-}" ] && [ -z "${ANDROID_SDK_ROOT:-}" ]; then
  warn "ANDROID_HOME is not set. Android Studio must be installed and ~/.zshrc sourced."
fi

# ---------------------------------------------------------------- 1. deps
say "Installing Capacitor"
npm install

# ---------------------------------------------------------------- 2. android project
if [ ! -d android ]; then
  say "Generating the Android project"
  npx cap add android
else
  say "android/ already exists - syncing"
  npx cap sync android
fi

# ---------------------------------------------------------------- 3. our native code
say "Installing the print agent (Kotlin)"
mkdir -p "$PKG_DIR"
cp native/PrintAgentService.kt  "$PKG_DIR/"
cp native/FastPosPrintPlugin.kt "$PKG_DIR/"
cp native/MainActivity.kt       "$PKG_DIR/"
# Capacitor scaffolds MainActivity.java; ours is the Kotlin one, so drop the stub.
rm -f "$PKG_DIR/MainActivity.java"
echo "   -> $PKG_DIR"

# ---------------------------------------------------------------- 4. manifest
say "Patching AndroidManifest.xml"
python3 - "$MANIFEST" <<'PY'
import sys, re, pathlib
p = pathlib.Path(sys.argv[1])
x = p.read_text()

PERMS = [
    'android.permission.INTERNET',
    'android.permission.CAMERA',                     # attendance photos + menu import
    'android.permission.FOREGROUND_SERVICE',
    'android.permission.FOREGROUND_SERVICE_DATA_SYNC',
    'android.permission.POST_NOTIFICATIONS',
    'android.permission.ACCESS_NETWORK_STATE',
    'android.permission.WAKE_LOCK',
]
for perm in PERMS:
    if perm not in x:
        x = x.replace('</manifest>', f'    <uses-permission android:name="{perm}" />\n</manifest>')

# The print agent runs as a foreground service so Android doesn't kill it when
# the tablet screen sleeps. A kitchen ticket that arrives 40 minutes late is
# worse than no ticket at all.
if 'PrintAgentService' not in x:
    svc = ('        <service\n'
           '            android:name=".PrintAgentService"\n'
           '            android:exported="false"\n'
           '            android:foregroundServiceType="dataSync" />\n')
    x = x.replace('    </application>', svc + '    </application>')

# The POS is on our own HTTPS domain, but the PRINTERS are plain TCP on the LAN.
# usesCleartextTraffic lets the socket out; it does not weaken the WebView, which
# stays HTTPS-only.
if 'usesCleartextTraffic' not in x:
    x = re.sub(r'(<application\b)', r'\1\n        android:usesCleartextTraffic="true"', x, count=1)

p.write_text(x)
print("   -> permissions + service + cleartext OK")
PY

# ---------------------------------------------------------------- 5. build
say "Building a debug APK (first build downloads Gradle - be patient)"
cd android
./gradlew assembleDebug

APK="$ROOT/android/app/build/outputs/apk/debug/app-debug.apk"
say "Done"
echo "APK: $APK"
echo
echo "Install on a plugged-in tablet (USB debugging on):"
echo "    adb install -r \"$APK\""
echo
echo "Or open the project in Android Studio:"
echo "    npm run android"
