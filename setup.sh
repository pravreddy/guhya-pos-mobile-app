#!/usr/bin/env bash
#
# Build the FastPOS Android app.
#
#   ./setup.sh            -> a DEBUG APK, to sideload on a tablet for testing
#   ./setup.sh release    -> a SIGNED .aab for Google Play
#
# Normally you never run the release build yourself: GitHub Actions runs it on
# every version tag (.github/workflows/android.yml). It works the same here.
#
# Needs: Node 22+, JDK 21, the Android SDK (ANDROID_HOME). GitHub's runners have
# all three. Re-runnable: it re-applies everything in native/ to android/.
set -euo pipefail

MODE="${1:-debug}"
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

PKG_DIR="android/app/src/main/java/in/fastpos/app"
MANIFEST="android/app/src/main/AndroidManifest.xml"
KOTLIN="2.2.20"            # the Kotlin Capacitor 8 documents

say()  { printf "\n\033[1;32m==> %s\033[0m\n" "$1"; }
warn() { printf "\033[1;33m!! %s\033[0m\n" "$1"; }
die()  { printf "\033[1;31mXX %s\033[0m\n" "$1"; exit 1; }

case "$MODE" in debug|release) ;; *) die "Usage: ./setup.sh [release]";; esac

# ---------------------------------------------------------------- checks
command -v node >/dev/null || die "Node.js not found (needs 22 or newer)."
NODE_MAJOR="$(node -p 'process.versions.node.split(".")[0]')"
[ "$NODE_MAJOR" -ge 22 ] || die "Node $NODE_MAJOR found — Capacitor 8 needs Node 22 or newer."
command -v python3 >/dev/null || die "python3 not found (used to patch the Gradle files)."
if [ -z "${ANDROID_HOME:-}" ] && [ -z "${ANDROID_SDK_ROOT:-}" ]; then
  warn "ANDROID_HOME is not set — Gradle may not find the Android SDK."
fi

if [ "$MODE" = release ]; then
  # On a computer, the key made by release/make-upload-key.sh lives here.
  if [ -z "${FASTPOS_KEYSTORE:-}" ] && [ -f "$HOME/.fastpos-android/release.env" ]; then
    # shellcheck disable=SC1091
    . "$HOME/.fastpos-android/release.env"
  fi
  [ -n "${FASTPOS_KEYSTORE:-}" ] || die "No signing key. Run release/make-upload-key.sh once (or set FASTPOS_KEYSTORE)."
  [ -f "$FASTPOS_KEYSTORE" ] || die "Signing key not found at $FASTPOS_KEYSTORE"
  [ -n "${FASTPOS_KEYSTORE_PASSWORD:-}" ] || die "FASTPOS_KEYSTORE_PASSWORD is not set."
  export FASTPOS_KEYSTORE FASTPOS_KEYSTORE_PASSWORD
  export FASTPOS_KEY_ALIAS="${FASTPOS_KEY_ALIAS:-upload}"
  export FASTPOS_KEY_PASSWORD="${FASTPOS_KEY_PASSWORD:-$FASTPOS_KEYSTORE_PASSWORD}"
fi

# Google Play refuses an upload whose versionCode isn't higher than the last.
# Minutes since 1 Jan 2026 always goes up, on any machine.
if [ -z "${FASTPOS_VERSION_CODE:-}" ]; then
  FASTPOS_VERSION_CODE=$(( ($(date -u +%s) - 1767225600) / 60 ))
fi
FASTPOS_VERSION_NAME="${FASTPOS_VERSION_NAME:-$(node -p 'require("./package.json").version')}"
export FASTPOS_VERSION_CODE FASTPOS_VERSION_NAME
echo "Version $FASTPOS_VERSION_NAME (code $FASTPOS_VERSION_CODE), $MODE build"

# ---------------------------------------------------------------- 1. deps
say "Installing Capacitor"
if [ -f package-lock.json ]; then npm ci --no-audit --no-fund; else npm install --no-audit --no-fund; fi

# ---------------------------------------------------------------- 2. android project
if [ -d android ] && ! grep -q "targetSdkVersion = 36" android/variables.gradle 2>/dev/null; then
  die "android/ was made by an older Capacitor. Move it away (mv android android.old) and run again."
fi
if [ ! -d android ]; then
  say "Generating the Android project"
  npx cap add android
else
  say "android/ already exists - syncing"
fi
npx cap sync android

# ---------------------------------------------------------------- 3. gradle: kotlin + our settings
# Capacitor's Android template is JAVA-only. Without the Kotlin plugin Gradle
# silently IGNORES our .kt files, says "BUILD SUCCESSFUL", and the app crashes
# on launch with ClassNotFoundException. The checks at the end catch that.
say "Adding Kotlin and FastPOS settings to the Gradle build"
cp native/fastpos.gradle android/app/fastpos.gradle
python3 - "$KOTLIN" <<'PY'
import pathlib, re, sys
KOTLIN = sys.argv[1]

p = pathlib.Path("android/build.gradle")
x = p.read_text()
if "kotlin-gradle-plugin" not in x:
    x = re.sub(r"(classpath 'com\.android\.tools\.build:gradle:[^']+')",
               r"\1\n        classpath 'org.jetbrains.kotlin:kotlin-gradle-plugin:" + KOTLIN + "'",
               x, count=1)
    assert "kotlin-gradle-plugin" in x, "could not find the Android Gradle plugin line"
    p.write_text(x)

p = pathlib.Path("android/app/build.gradle")
x = p.read_text()
if "kotlin-android" not in x:
    x = x.replace("apply plugin: 'com.android.application'",
                  "apply plugin: 'com.android.application'\napply plugin: 'kotlin-android'", 1)
    assert "kotlin-android" in x, "could not find apply plugin: 'com.android.application'"
if "fastpos.gradle" not in x:
    x = x.rstrip() + "\n\n// FastPOS: Kotlin, versions, release signing (native/fastpos.gradle)\napply from: 'fastpos.gradle'\n"
p.write_text(x)

p = pathlib.Path("android/gradle.properties")
x = p.read_text()
if "org.gradle.jvmargs=-Xmx1536m" in x:
    x = x.replace("org.gradle.jvmargs=-Xmx1536m", "org.gradle.jvmargs=-Xmx3g")
p.write_text(x)
print("   -> kotlin plugin, apply from fastpos.gradle")
PY

# ---------------------------------------------------------------- 4. our native code
say "Installing the print agent (Kotlin)"
mkdir -p "$PKG_DIR"
cp native/PrintAgentService.kt native/FastPosPrintPlugin.kt native/MainActivity.kt \
   native/UsbPrinter.kt native/BtPrinter.kt "$PKG_DIR/"
# Capacitor scaffolds MainActivity.java; ours is the Kotlin one. (Java can't even
# compile it: "in" — as in in.fastpos.app — is a Java keyword.)
rm -f "$PKG_DIR/MainActivity.java"
echo "   -> $PKG_DIR"

# ---------------------------------------------------------------- 5. manifest
say "Patching AndroidManifest.xml"
python3 - "$MANIFEST" <<'PY'
import pathlib, re, sys
p = pathlib.Path(sys.argv[1])
x = p.read_text()

# Older setup.sh runs left these behind; they are wrong for Android 15+.
x = x.replace('    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />\n', '')
x = re.sub(r'\n\s*android:usesCleartextTraffic="true"', '', x)
x = x.replace('android:foregroundServiceType="dataSync"', 'android:foregroundServiceType="connectedDevice"')

PERMS = [
    ('android.permission.INTERNET', ''),
    ('android.permission.CAMERA', ''),                    # attendance photos + menu import
    ('android.permission.FOREGROUND_SERVICE', ''),
    ('android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE', ''),
    ('android.permission.CHANGE_NETWORK_STATE', ''),      # what Android 14 asks of a connectedDevice service
    ('android.permission.POST_NOTIFICATIONS', ''),
    ('android.permission.ACCESS_NETWORK_STATE', ''),
    ('android.permission.WAKE_LOCK', ''),
    ('android.permission.BLUETOOTH_CONNECT', ''),         # Bluetooth printers, Android 12+
    ('android.permission.BLUETOOTH', ' android:maxSdkVersion="30"'),
    ('android.permission.BLUETOOTH_ADMIN', ' android:maxSdkVersion="30"'),
]
for perm, extra in PERMS:
    if f'"{perm}"' not in x:
        x = x.replace('</manifest>', f'    <uses-permission android:name="{perm}"{extra} />\n</manifest>')

# The camera, Bluetooth and USB are all optional: without these lines Google
# Play would hide the app from any tablet or POS terminal that lacks one.
for feat in ('android.hardware.camera', 'android.hardware.camera.autofocus',
             'android.hardware.bluetooth', 'android.hardware.usb.host'):
    if f'"{feat}"' not in x:
        x = x.replace('</manifest>', f'    <uses-feature android:name="{feat}" android:required="false" />\n</manifest>')

# The print agent: a foreground service so Android doesn't kill it when the
# screen sleeps. Type connectedDevice -- it keeps the link to the printers.
if 'PrintAgentService' not in x:
    svc = ('        <service\n'
           '            android:name=".PrintAgentService"\n'
           '            android:exported="false"\n'
           '            android:foregroundServiceType="connectedDevice" />\n')
    x = x.replace('    </application>', svc + '    </application>')

p.write_text(x)
print("   -> permissions, optional hardware, print service")
PY

# ---------------------------------------------------------------- 5b. app icon
# The FastPOS mark, drawn at every density (native/res, made once from the
# website logo). Adaptive icon: mark on a white background.
say "Installing the app icon"
cp -R native/res/. android/app/src/main/res/
echo "   -> launcher icons"

# ---------------------------------------------------------------- 6. build
cd android
if [ "$MODE" = release ]; then
  say "Building the signed app bundle (.aab) for Google Play"
  ./gradlew --no-daemon bundleRelease
  OUT="$ROOT/android/app/build/outputs/bundle/release/app-release.aab"
else
  say "Building a debug APK (first build downloads Gradle - be patient)"
  ./gradlew --no-daemon assembleDebug
  OUT="$ROOT/android/app/build/outputs/apk/debug/app-debug.apk"
fi
cd "$ROOT"
[ -f "$OUT" ] || die "Build finished but $OUT is missing."

# Prove our Kotlin was COMPILED into it. If the Kotlin plugin were missing,
# Gradle would skip the .kt files, still report success, and the app would
# crash on launch. Better to fail loudly here than on a tablet.
for cls in MainActivity PrintAgentService FastPosPrintPlugin UsbPrinter BtPrinter; do
  if ! unzip -p "$OUT" '*.dex' 2>/dev/null | LC_ALL=C grep -aq "Lin/fastpos/app/$cls;"; then
    die "$cls is NOT in $(basename "$OUT") — the app would crash. Is the Kotlin plugin applied?"
  fi
done
echo "   -> our Kotlin classes are in the build"

if [ "$MODE" = release ]; then
  # An unsigned bundle is useless to Google Play — check before anyone uploads it.
  keytool -printcert -jarfile "$OUT" 2>/dev/null | grep -q "SHA256:" \
    || die "The .aab is not signed. Check the FASTPOS_KEYSTORE settings."
  say "Done — ready for Google Play"
  echo "AAB: $OUT"
  echo "Version $FASTPOS_VERSION_NAME (code $FASTPOS_VERSION_CODE)"
else
  say "Done"
  echo "APK: $OUT"
  echo
  echo "Install on a plugged-in tablet (USB debugging on):"
  echo "    adb install -r \"$OUT\""
fi
