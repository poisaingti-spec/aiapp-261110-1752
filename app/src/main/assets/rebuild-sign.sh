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
    # apktool's own aapt2 is an x86-64 program: on an ARM phone it dies with exit code 132 (illegal instruction).
    # So apktool always gets a native aapt2 for this CPU, fetched on the spot if the phone doesn't have one yet.
    A2=/opt/android-sdk/arin/aapt2
    ARCH=$(uname -m)
    if [ "$ARCH" != "x86_64" ] && ! "$A2" version >/dev/null 2>&1; then
      sys=$(command -v aapt2 2>/dev/null || true)
      if [ -n "$sys" ] && "$sys" version >/dev/null 2>&1; then
        mkdir -p "$(dirname "$A2")"; ln -sf "$sys" "$A2"
      else
        say "Getting a native aapt2 for $ARCH (apktool's own one can't run on this phone)…"
        mkdir -p "$(dirname "$A2")"; rm -rf "$work/a2"; mkdir -p "$work/a2"
        for REPO in lzhiyong/android-sdk-tools hamza72x/android-sdk-linux-arm64; do
          URL=$(curl -fsSL "https://api.github.com/repos/$REPO/releases" 2>/dev/null | grep -o 'https://[^"]*\.\(zip\|tar\.gz\|tar\.xz\)' \
                | grep -i "$ARCH" | grep -iv 'windows\|darwin\|macos' | head -1 || true)
          [ -n "$URL" ] || continue
          curl -fL --retry 3 -sS -o "$work/a2/pkg" "$URL" || continue
          case "$URL" in *.zip) unzip -q -o "$work/a2/pkg" -d "$work/a2" ;; *) tar -xf "$work/a2/pkg" -C "$work/a2" ;; esac
          F=$(find "$work/a2" -type f -name aapt2 | head -1)
          [ -n "$F" ] && { cp -f "$F" "$A2"; chmod +x "$A2"; }
          "$A2" version >/dev/null 2>&1 && break
        done
        if ! "$A2" version >/dev/null 2>&1; then
          apt-get install -y --no-install-recommends aapt >/dev/null 2>&1 || { apt-get update >/dev/null 2>&1; apt-get install -y --no-install-recommends aapt >/dev/null 2>&1; } || true
          sys=$(command -v aapt2 2>/dev/null || true)
          [ -n "$sys" ] && "$sys" version >/dev/null 2>&1 && ln -sf "$sys" "$A2"
        fi
      fi
    fi
    if [ "$ARCH" = "x86_64" ]; then
      J -jar "$TOOLS/apktool.jar" b -f -o "$built" "$IN" >&2 || die "apktool couldn't rebuild $IN (see the messages above)."
    else
      "$A2" version >/dev/null 2>&1 || die "No aapt2 that runs on this phone ($ARCH) could be installed — check the internet connection and tap Resume rebuild."
      say "Using native aapt2: $("$A2" version 2>/dev/null | head -1)"
      # A leftover build folder from the failed run can hold half-compiled resources: start clean.
      rm -rf "$IN/build"
      SRC="$IN"
      # A full, real copy (never hard links: in the built-in Linux, PRoot fakes hard links by renaming the original file to
      # .proot.l2s.* and leaving a link in its place — that changed the decoded folder and made apktool warn
      # "Unknown file type, ignoring … .proot.l2s…"). Links are followed and PRoot's .proot.l2s.* files are left out.
      clean_copy(){
        rm -rf "$2"
        cp -rL "$1" "$2" || die "Couldn't copy $1 (is the phone out of space?)"
        find "$2" -name '.proot.l2s.*' -exec rm -f {} + 2>/dev/null
        rm -rf "$2/build"
      }
      # An earlier rebuild may have left PRoot's .proot.l2s.* files in the decoded folder: build from a clean copy then.
      if find "$IN" -name '.proot.l2s.*' -print -quit 2>/dev/null | grep -q .; then
        say "Building from a clean copy (leaving out PRoot's .proot.l2s files)…"
        SRC="$work/src"; clean_copy "$IN" "$SRC"
      fi
      # Apps built with Android's inline vector drawables have generated resources named like '$avd_hide_password__0'.
      # apktool decodes them as files with a '$' in the name, and aapt2 refuses them ("invalid entry name"). Rename them
      # (and every reference to them) in a work copy — your decoded folder is not changed — keeping their resource IDs.
      # The names can be files (res/drawable/$x.xml) and/or entries in res/values*/*.xml (public.xml: name="$x"): find both.
      { find "$IN/res" -type f -name '$*' 2>/dev/null | sed 's#.*/\$##; s#\.[^.]*$##'
        grep -rhoE 'name="\$[A-Za-z0-9_.]+"' "$IN/res" --include='*.xml' 2>/dev/null | sed 's#^name="\$##; s#"$##'
      } | grep -E '^[A-Za-z0-9_.]+$' | sort -u > "$work/dollar.txt"
      if [ -s "$work/dollar.txt" ]; then
        say "Renaming $(wc -l < "$work/dollar.txt") generated '\$' resources aapt2 can't compile (in a work copy)…"
        SRC="$work/src"
        clean_copy "$IN" "$SRC"
        find "$SRC/res" -type f -name '$*' | while IFS= read -r f; do
          mv -f "$f" "$(dirname "$f")/arin_dollar_$(basename "$f" | cut -c2-)"
        done
        awk '{n=$0; gsub(/\./,"\\.",n); print "s/\\$" n "\\b/arin_dollar_" $0 "/g"}' "$work/dollar.txt" > "$work/dollar.sed"
        grep -rlF '$' "$SRC/res" --include='*.xml' 2>/dev/null | while IFS= read -r x; do sed -i -f "$work/dollar.sed" "$x"; done
      fi
      # The native aapt2 is an Android (bionic) program: it looks for Android's time-zone file, which Linux doesn't have,
      # and prints "couldn't find any tzdata when looking for Asia/Kolkata". An empty TZ means UTC with no file lookup.
      if ! TZ= J -jar "$TOOLS/apktool.jar" b --aapt "$A2" -f -o "$built" "$SRC" 2>&1 | tee "$work/apktool.log" >&2; then
        # aapt2's own reason (apktool only says "exit code = 1").
        why=$(grep -E 'error:|: error|E/|invalid|not found' "$work/apktool.log" | grep -v 'BrutException' | head -3 | tr '\n' ' ' | cut -c1-260)
        # Big / obfuscated apps often have resources aapt2 refuses to recompile even when nobody touched them.
        # If the resources and manifest were NOT edited, keep the original APK's compiled resources as they are and
        # rebuild only the code (smali), assets and libs — same result as `apktool d -r`, without re-decoding.
        edited=$(find "$IN/res" "$IN/AndroidManifest.xml" -newer "$IN/apktool.yml" -type f 2>/dev/null | head -1)
        orig_name=$(sed -n 's/^apkFileName:[[:space:]]*//p' "$IN/apktool.yml" | head -1 | tr -d "\"'")
        orig=""
        if [ -n "$orig_name" ]; then
          for d in "$(dirname "$IN")" /root/files /root /sdcard /storage/emulated/0; do
            c=$(find "$d" -maxdepth 4 -type f -name "$orig_name" 2>/dev/null | head -1)
            [ -n "$c" ] && is_apk "$c" && { orig="$c"; break; }
          done
        fi
        [ -n "$edited" ] && die "aapt2 couldn't compile the app's resources: ${why:-see the messages above}. You edited $edited — check that file, then tap Resume rebuild."
        [ -n "$orig" ] || die "aapt2 couldn't compile the app's resources: ${why:-see the messages above}. To rebuild without recompiling them, put the original ${orig_name:-APK} in /root/files and tap Resume rebuild."
        say "aapt2 couldn't recompile the resources (${why:-unknown reason}). They weren't edited, so keeping the original ones from $orig and rebuilding only the code…"
        raw="$work/raw"
        clean_copy "$IN" "$raw"
        rm -rf "$raw/res" "$raw/build" "$raw/AndroidManifest.xml" "$raw/resources.arsc"
        (cd "$raw" && unzip -q -o "$orig" 'resources.arsc' 'AndroidManifest.xml' 'res/*' 2>/dev/null) || true
        [ -f "$raw/resources.arsc" ] && [ -f "$raw/AndroidManifest.xml" ] || die "The original APK $orig has no resources.arsc/AndroidManifest.xml to reuse."
        TZ= J -jar "$TOOLS/apktool.jar" b --aapt "$A2" -f -o "$built" "$raw" >&2 \
          || die "apktool couldn't rebuild the code of $IN either (see the messages above)."
      fi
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
