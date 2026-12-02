#!/bin/bash
# Arin: rebuild + sign ANY edited/decoded APK project, or sign / merge an APK file, into an installable APK.
#
#   bash rebuild-sign.sh <decoded-dir | app.apk | app.apks | app.xapk | app.apkm | app.aab> [out.apk]
#
# - a folder made by `apkeditor d`  -> rebuilt with APKEditor (pure Java, no aapt2 needed)
# - a folder made by `apktool d`    -> rebuilt with apktool (using Arin's ARM aapt2)
# - split bundles (.apks/.xapk/.apkm) -> merged into one APK, then signed
# - .aab                            -> universal APK via bundletool, signed
# - a plain .apk                    -> re-signed (zip-aligned) so Android accepts it
# Progress and errors go to stderr; the finished APK's path is the LAST line on stdout.
set -o pipefail

IN="${1:?usage: rebuild-sign.sh <decoded-dir|apk|apks|xapk|apkm|aab> [out.apk]}"
[ "$IN" != "/" ] && IN="${IN%/}"
KS=/root/.arin/arin-rebuild.keystore
TOOLS=/opt/rea-android

say(){ echo "$*" >&2; }
die(){ say "ERROR: $*"; exit 1; }

[ -e "$IN" ] || die "No such path: $IN"

# ---- where the result goes (one name per app, so rebuilding two apps never overwrites each other) ----
base=$(basename "$IN"); base="${base%.*}"; [ -d "$IN" ] && base=$(basename "$IN")
OUT="${2:-/root/files/${base}-rebuilt-signed.apk}"

# ---- Java gets a heap sized to this phone (the default is too small for big apps -> "out of memory") ----
mem_kb=$(awk '/MemTotal/{print $2}' /proc/meminfo 2>/dev/null); mem_kb=${mem_kb:-4000000}
heap=$(( mem_kb / 1024 * 6 / 10 )); [ "$heap" -gt 4096 ] && heap=4096; [ "$heap" -lt 768 ] && heap=768
J(){ java "-Xmx${heap}m" "$@"; }

command -v java >/dev/null 2>&1 || die "Java isn't installed yet. Run: bash /root/.arin/setup-android-tools.sh"
for j in APKEditor.jar uber-apk-signer.jar; do
  [ -s "$TOOLS/$j" ] || die "$j is missing. Run: bash /root/.arin/setup-android-tools.sh"
done

# ---- the signing key is created on the spot if it is missing (never a reason to stop) ----
if [ ! -f "$KS" ]; then
  say "Creating the signing key…"
  mkdir -p "$(dirname "$KS")"
  keytool -genkeypair -keystore "$KS" -storepass arinrebuild -keypass arinrebuild -alias arin -keyalg RSA -keysize 2048 \
    -validity 10000 -dname 'CN=Arin, OU=Arin, O=Arin, L=Arin, ST=Arin, C=IN' >&2 || die "Couldn't create the signing key."
fi

mkdir -p /root/.arin
work=$(mktemp -d /root/.arin/work.XXXXXX 2>/dev/null) || work=$(mktemp -d) || die "Couldn't make a work folder (is the phone out of space?)"
trap 'rm -rf "$work"' EXIT
built="$work/rebuilt.apk"

# A real APK is a zip that contains AndroidManifest.xml.
is_apk(){ [ -s "$1" ] && unzip -l "$1" 2>/dev/null | grep -q 'AndroidManifest.xml'; }

# ---------------------------------------- 1. produce an unsigned APK ----------------------------------------
if [ -d "$IN" ]; then
  if [ -f "$IN/apktool.yml" ]; then
    say "Rebuilding $IN with apktool…"
    AAPT=""; [ -x /opt/android-sdk/arin/aapt2 ] && AAPT="--aapt /opt/android-sdk/arin/aapt2"
    if ! J -jar "$TOOLS/apktool.jar" b $AAPT -f -o "$built" "$IN" >&2; then
      say "apktool with Arin's aapt2 failed — trying its own defaults…"
      J -jar "$TOOLS/apktool.jar" b -f -o "$built" "$IN" >&2 || die "apktool couldn't rebuild $IN (see the messages above)."
    fi
  elif [ -f "$IN/AndroidManifest.xml" ] || [ -f "$IN/AndroidManifest.xml.json" ] || ls "$IN"/smali* >/dev/null 2>&1; then
    say "Rebuilding $IN with APKEditor…"
    J -jar "$TOOLS/APKEditor.jar" b -f -i "$IN" -o "$built" >&2 || die "APKEditor couldn't rebuild $IN (see the messages above)."
  else
    one=$(ls "$IN"/*.apk 2>/dev/null | head -1)
    [ -n "$one" ] || die "$IN doesn't look like a decoded app (no AndroidManifest.xml, smali or apktool.yml) and has no .apk in it."
    say "No decoded files in $IN — signing the APK inside it: $one"
    cp -f "$one" "$built"
  fi
else
  lower=$(echo "$IN" | tr 'A-Z' 'a-z')
  case "$lower" in
    *.aab)
      say "Making a universal APK from the .aab with bundletool…"
      command -v bundletool >/dev/null 2>&1 || die "bundletool isn't installed. Run: arin-tools update"
      bundletool build-apks --mode=universal --bundle="$IN" --output="$work/out.apks" --ks="$KS" \
        --ks-pass=pass:arinrebuild --ks-key-alias=arin --key-pass=pass:arinrebuild >&2 || die "bundletool couldn't convert the .aab."
      unzip -p "$work/out.apks" universal.apk > "$built" 2>/dev/null || die "bundletool produced no universal.apk."
      ;;
    *.apks|*.xapk|*.apkm|*.zip)
      n=$(unzip -Z1 "$IN" 2>/dev/null | grep -ci '\.apk$')
      if [ "${n:-0}" -gt 1 ]; then
        say "Merging the split APKs into one with APKEditor…"
        J -jar "$TOOLS/APKEditor.jar" m -f -i "$IN" -o "$built" >&2 || die "APKEditor couldn't merge the splits (see the messages above)."
      elif [ "${n:-0}" -eq 1 ]; then
        name=$(unzip -Z1 "$IN" | grep -i '\.apk$' | head -1)
        unzip -p "$IN" "$name" > "$built" 2>/dev/null || die "Couldn't unpack the APK inside $IN."
      else
        die "$IN has no APK inside it."
      fi
      ;;
    *)
      cp -f "$IN" "$built" || die "Couldn't read $IN."
      ;;
  esac
fi

is_apk "$built" || die "The rebuild produced no valid APK (no AndroidManifest.xml in the result). Check the messages above for the file that broke it."

# ---------------------------------------- 2. zip-align + sign ----------------------------------------
say "Signing…"
mkdir -p "$work/signed"
J -jar "$TOOLS/uber-apk-signer.jar" --allowResign -a "$built" --ks "$KS" --ksAlias arin --ksPass arinrebuild \
  --ksKeyPass arinrebuild --out "$work/signed" >&2 || die "Signing failed (see the messages above)."
signed=$(ls "$work"/signed/*.apk 2>/dev/null | head -1)
[ -n "$signed" ] || die "Signing produced no APK."

# A second opinion from Android's own verifier (only a warning: uber-apk-signer already verifies).
if command -v apksigner >/dev/null 2>&1; then
  apksigner verify "$signed" >/dev/null 2>&1 || say "Note: apksigner could not verify the signature, but the APK was built."
fi

mkdir -p "$(dirname "$OUT")"
cp -f "$signed" "$OUT" || die "Couldn't save the finished APK to $OUT."
say "Done: $OUT ($(du -h "$OUT" | cut -f1))"
echo "$OUT"
