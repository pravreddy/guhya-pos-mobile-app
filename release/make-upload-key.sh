#!/usr/bin/env bash
#
# ONE-TIME: make the "upload key" that signs FastPOS for Google Play, and put
# it into GitHub so the Actions build can sign every release.
#
#   ./release/make-upload-key.sh
#
# Writes (never into this repo):
#   ~/.fastpos-android/upload.jks     the key
#   ~/.fastpos-android/release.env    its password, for ./setup.sh release
#
# With Play App Signing (the default) Google keeps the real app-signing key;
# this is only the key that proves an upload came from you. If it is ever lost,
# Play Console -> Test and release -> App integrity -> "Request upload key reset".
# Still: keep a copy of ~/.fastpos-android somewhere safe.
set -euo pipefail

REPO="pravreddy/guhya-pos-mobile-app"
DIR="$HOME/.fastpos-android"
KS="$DIR/upload.jks"
ENVF="$DIR/release.env"
ALIAS="upload"

say()  { printf "\n\033[1;32m==> %s\033[0m\n" "$1"; }
die()  { printf "\033[1;31mXX %s\033[0m\n" "$1"; exit 1; }

# keytool comes with Java. Android Studio carries its own Java, so try that first.
KEYTOOL=""
for k in "/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/keytool" \
         "${JAVA_HOME:-/nonexistent}/bin/keytool"; do
  [ -x "$k" ] && { KEYTOOL="$k"; break; }
done
if [ -z "$KEYTOOL" ] && [ -x /usr/libexec/java_home ] && JH="$(/usr/libexec/java_home 2>/dev/null)"; then
  [ -x "$JH/bin/keytool" ] && KEYTOOL="$JH/bin/keytool"
fi
if [ -z "$KEYTOOL" ] && command -v keytool >/dev/null && keytool -help >/dev/null 2>&1; then
  KEYTOOL="$(command -v keytool)"
fi
[ -n "$KEYTOOL" ] || die "keytool not found. Install Android Studio (it includes Java) and run this again."

mkdir -p "$DIR"; chmod 700 "$DIR"

if [ -f "$KS" ]; then
  say "You already have an upload key: $KS (not touching it)"
  # shellcheck disable=SC1090
  . "$ENVF"
  PW="$FASTPOS_KEYSTORE_PASSWORD"
else
  say "Making the upload key"
  PW="$(openssl rand -base64 48 | tr -dc 'A-Za-z0-9' | head -c 32)"
  "$KEYTOOL" -genkeypair -keystore "$KS" -storetype PKCS12 -alias "$ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$PW" -keypass "$PW" \
    -dname "CN=FastPOS, O=Guhya Software Solutions Private Limited, L=Chittoor, ST=Andhra Pradesh, C=IN" \
    >/dev/null
  umask 077
  cat > "$ENVF" <<ENV
# FastPOS Android upload key — used by ./setup.sh release. Keep private.
FASTPOS_KEYSTORE="$KS"
FASTPOS_KEYSTORE_PASSWORD="$PW"
FASTPOS_KEY_ALIAS="$ALIAS"
ENV
  chmod 600 "$KS" "$ENVF"
  echo "   -> $KS"
fi

say "Its fingerprints (Play Console shows the same under App integrity)"
"$KEYTOOL" -list -v -keystore "$KS" -storepass "$PW" -alias "$ALIAS" 2>/dev/null \
  | grep -E "SHA1:|SHA256:" | sed 's/^\s*/   /'

B64="$DIR/upload.jks.base64.txt"
PWF="$DIR/password.txt"
base64 < "$KS" | tr -d '\n' > "$B64"; printf '%s' "$PW" > "$PWF"; chmod 600 "$B64" "$PWF"

say "Putting it into GitHub (repo $REPO -> Settings -> Secrets -> Actions)"
if command -v gh >/dev/null && gh auth status >/dev/null 2>&1; then
  read -r -p "Add the three secrets to $REPO now with the GitHub CLI? [y/N] " ok
  if [ "${ok:-}" = y ] || [ "${ok:-}" = Y ]; then
    gh secret set ANDROID_KEYSTORE_BASE64   -R "$REPO" < "$B64"
    printf '%s' "$PW"    | gh secret set ANDROID_KEYSTORE_PASSWORD -R "$REPO"
    printf '%s' "$ALIAS" | gh secret set ANDROID_KEY_ALIAS         -R "$REPO"
    say "Done. The next push builds a signed .aab (Actions tab -> the run -> Artifacts)."
    exit 0
  fi
fi

cat <<TXT

No GitHub CLI here, so add them on the website (2 minutes):

  1. Open https://github.com/$REPO/settings/secrets/actions
  2. "New repository secret", three times:

     Name: ANDROID_KEY_ALIAS          Value: $ALIAS
     Name: ANDROID_KEYSTORE_PASSWORD  Value: run  pbcopy < $PWF   then paste
     Name: ANDROID_KEYSTORE_BASE64    Value: run  pbcopy < $B64   then paste

Then push, and the Actions run builds a signed .aab under "Artifacts".
TXT
