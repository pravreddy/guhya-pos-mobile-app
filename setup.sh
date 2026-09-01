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

# ---------------------------------------------------------------- 3. kotlin
# Capacitor's Android template is JAVA-only -- it does NOT apply the Kotlin
# Gradle plugin. Without this step Gradle silently IGNORES our .kt files, the
# build still says "BUILD SUCCESSFUL", and the app then crashes on launch with
# ClassNotFoundException because MainActivity was never compiled. Nasty, because
# nothing warns you.
say "Adding Kotlin support to the Gradle build"
python3 - <<'PY'
import pathlib, re

KOTLIN = "1.9.24"

# NOTE: Groovy single-quoted strings need no escaping, which keeps the Python
# replacement strings clean. (Double quotes here would need backslashes, and
# re.sub would happily write those backslashes straight into build.gradle --
# which is exactly the bug this comment exists to stop coming back.)

# --- project-level build.gradle: put the Kotlin plugin on the classpath ---
p = pathlib.Path("android/build.gradle")
x = p.read_text()
if "kotlin-gradle-plugin" not in x:
    x = re.sub(r"(dependencies\s*\{)",
               r"\1\n        classpath 'org.jetbrains.kotlin:kotlin-gradle-plugin:" + KOTLIN + r"'",
               x, count=1)
    p.write_text(x)
    print("   -> android/build.gradle: kotlin plugin on classpath")
else:
    print("   -> android/build.gradle: already has kotlin")

# --- app-level build.gradle: apply the plugin, stdlib, jvmTarget ---
p = pathlib.Path("android/app/build.gradle")
x = p.read_text()
changed = False

if "kotlin-android" not in x:
    x = re.sub(r"(apply plugin: 'com\.android\.application')",
               r"\1\napply plugin: 'kotlin-android'", x, count=1)
    changed = True

if "jvmTarget" not in x:
    # Match whatever Java version Capacitor's template compiles against, or
    # Kotlin and Java disagree and the build fails.
    m = re.search(r"VERSION_(\d+)", x)
    jvm = m.group(1) if m else "17"
    x = re.sub(r"(compileOptions\s*\{[^}]*\})",
               r"\1\n    kotlinOptions {\n        jvmTarget = '" + jvm + r"'\n    }",
               x, count=1, flags=re.S)
    changed = True

if "kotlin-stdlib" not in x:
    x = re.sub(r"(dependencies\s*\{)",
               r"\1\n    implementation 'org.jetbrains.kotlin:kotlin-stdlib:" + KOTLIN + r"'"
               r"\n    implementation 'androidx.core:core-ktx:1.13.1'",
               x, count=1)
    changed = True

if changed:
    p.write_text(x)
    print("   -> android/app/build.gradle: kotlin-android + stdlib + jvmTarget")
else:
    print("   -> android/app/build.gradle: already set up")
PY

# ---------------------------------------------------------------- 4. our native code
say "Installing the print agent (Kotlin)"
mkdir -p "$PKG_DIR"
cp native/PrintAgentService.kt  "$PKG_DIR/"
cp native/FastPosPrintPlugin.kt "$PKG_DIR/"
cp native/MainActivity.kt       "$PKG_DIR/"
cp native/UsbPrinter.kt         "$PKG_DIR/"
cp native/BtPrinter.kt          "$PKG_DIR/"
# Capacitor scaffolds MainActivity.java; ours is the Kotlin one, so drop the stub.
rm -f "$PKG_DIR/MainActivity.java"
echo "   -> $PKG_DIR"

# ---------------------------------------------------------------- 5. manifest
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

# ---------------------------------------------------------------- 5b. app icon
# Uses macOS's built-in `sips` — no ImageMagick, no npm tool, nothing to install.
# Put a square logo at assets/icon.png and it becomes the launcher icon.
ICON_SRC="assets/icon.png"
if [ -f "$ICON_SRC" ]; then
  say "Generating the app icon"
  TMP="$(mktemp -d)"
  # Shrink the mark to ~78% and pad it out to a square white tile, so the logo
  # has breathing room and doesn't get clipped by a launcher's rounded mask.
  sips -Z 800 "$ICON_SRC" --out "$TMP/mark.png" >/dev/null 2>&1
  sips "$TMP/mark.png" --padToHeightWidth 1024 1024 --padColor FFFFFF \
       --out "$TMP/base.png" >/dev/null 2>&1

  for pair in "mdpi 48" "hdpi 72" "xhdpi 96" "xxhdpi 144" "xxxhdpi 192"; do
    set -- $pair
    DIR="android/app/src/main/res/mipmap-$1"
    mkdir -p "$DIR"
    sips -z "$2" "$2" "$TMP/base.png" --out "$DIR/ic_launcher.png" >/dev/null 2>&1
    cp "$DIR/ic_launcher.png" "$DIR/ic_launcher_round.png"
    # adaptive-icon foreground is 108dp where the launcher icon is 48dp
    FG=$(( $2 * 108 / 48 ))
    sips -z "$FG" "$FG" "$TMP/base.png" --out "$DIR/ic_launcher_foreground.png" >/dev/null 2>&1
  done
  rm -rf "$TMP"

  # Capacitor ships adaptive-icon XML pointing at its own foreground/background.
  # Drop it so Android uses the bitmaps we just generated — fewer moving parts,
  # and the icon looks the same on every launcher.
  rm -rf android/app/src/main/res/mipmap-anydpi-v26
  echo "   -> launcher icon set from $ICON_SRC"
else
  warn "No assets/icon.png — keeping the default Capacitor icon."
  warn "To use the FastPOS logo:  mkdir -p assets && cp ../fastpos-website/logo-mark.png assets/icon.png"
fi

# ---------------------------------------------------------------- 6. build
say "Building a debug APK (first build downloads Gradle - be patient)"
cd android
./gradlew assembleDebug

# Prove MainActivity actually got COMPILED. If the Kotlin plugin were missing,
# Gradle would quietly skip the .kt files, still report success, and the app
# would crash on launch. Better to fail loudly here than on the tablet.
if ! find app/build/tmp/kotlin-classes -name 'MainActivity.class' 2>/dev/null | grep -q .; then
  if ! unzip -l app/build/outputs/apk/debug/app-debug.apk 2>/dev/null | grep -q 'MainActivity'; then
    warn "MainActivity was NOT compiled into the APK - the app would crash on launch."
    warn "The Kotlin plugin probably isn't applied. Check android/app/build.gradle."
    exit 1
  fi
fi
echo "   -> MainActivity compiled OK"

APK="$ROOT/android/app/build/outputs/apk/debug/app-debug.apk"
say "Done"
echo "APK: $APK"
echo
echo "Install on a plugged-in tablet (USB debugging on):"
echo "    adb install -r \"$APK\""
echo
echo "Or open the project in Android Studio:"
echo "    npm run android"
