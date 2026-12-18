#!/usr/bin/env bash
# Checks release APKs of the Kotlin apps (catalog and the four apps):
#   1. application id is one of dev.rosty.{catalog,contacts,phone,messages,stops};
#   2. versionCode >= 100 for the four apps (the catalog keeps 1);
#   3. signer: prints SIGNED-RELEASE <sha256> or UNSIGNED-FOR-RELEASE (no signature or the debug cert);
#      --require-release makes the latter an error;
#   4. only lib/arm64-v8a/ native libraries;
#   5. librosty_ffi.so exports the eight RustNative JNI symbols;
#   6. dexdump: the dex holds Ldev/rosty/core/RustNative; (with its eight external funs by name), RustEvents (with
#      onEvent) and every manifest component class by its real name (R8 did not rename or strip them; E8.2).
# Usage: scripts/check-apk.sh [--require-release] [apk ...]   (default: the five release outputs)
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
# shellcheck source=android-env.sh
source scripts/android-env.sh

REQUIRE_RELEASE=0
APKS=()
for arg in "$@"; do
  if [[ "$arg" == "--require-release" ]]; then REQUIRE_RELEASE=1; else APKS+=("$arg"); fi
done

BT="$(ls -d "$ANDROID_HOME"/build-tools/* 2>/dev/null | sort -V | tail -1)"
[[ -n "$BT" ]] || { echo "build-tools not found under $ANDROID_HOME" >&2; exit 1; }

if [[ ${#APKS[@]} -eq 0 ]]; then
  # Unsigned without a keystore (<m>-release-unsigned.apk), <m>-release.apk when signed. phone/messages have a plain flavor.
  find_apk() { # module, flavor dir ("" or plain), file stem
    local base="android/$1/build/outputs/apk/${2:+$2/}release" f
    for f in "$base/$3-release.apk" "$base/$3-release-unsigned.apk"; do
      [[ -f "$f" ]] && { echo "$f"; return; }
    done
    echo "$base/$3-release-unsigned.apk"
  }
  APKS=("$(find_apk catalog "" catalog)" "$(find_apk contacts "" contacts)" "$(find_apk stops "" stops)"
    "$(find_apk phone plain phone-plain)" "$(find_apk messages plain messages-plain)")
fi

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
for APK in "${APKS[@]}"; do
  [[ -f "$APK" ]] || { echo "APK not found: $APK (run gradle assembleRelease)" >&2; exit 1; }
  name="$(basename "$APK")"
  badging="$("$BT/aapt2" dump badging "$APK")"
  id="$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<<"$badging")"
  code="$(sed -n "s/^package: .*versionCode='\([0-9]*\)'.*/\1/p" <<<"$badging")"
  case "$id" in
    dev.rosty.catalog) min=1 ;;
    dev.rosty.contacts | dev.rosty.phone | dev.rosty.messages | dev.rosty.stops) min=100 ;;
    *) echo "$name: unexpected application id '$id'" >&2; exit 1 ;;
  esac
  [[ "${code:-0}" -ge "$min" ]] || { echo "$name: versionCode $code < $min" >&2; exit 1; }

  # Signer: a debug certificate or no signature at all is not a release signature.
  if certs="$("$BT/apksigner" verify --print-certs "$APK" 2>/dev/null)"; then
    sha="$(sed -n -E 's/^(Signer #1|V[0-9] Signer:?) certificate SHA-256 digest: //p' <<<"$certs" | head -1)"
    dn="$(sed -n -E 's/^(Signer #1|V[0-9] Signer:?) certificate DN: //p' <<<"$certs" | head -1)"
    if [[ "$dn" == *"Android Debug"* ]]; then signer="UNSIGNED-FOR-RELEASE (debug certificate)"; else signer="SIGNED-RELEASE $sha"; fi
  else
    signer="UNSIGNED-FOR-RELEASE"
  fi
  if [[ "$signer" == UNSIGNED* && $REQUIRE_RELEASE -eq 1 ]]; then
    echo "$name: $signer, but --require-release was given" >&2; exit 1
  fi

  listing="$(unzip -l "$APK")"
  grep -q "lib/arm64-v8a/librosty_ffi.so" <<<"$listing" || { echo "$name: missing lib/arm64-v8a/librosty_ffi.so" >&2; exit 1; }
  other="$(grep -oE 'lib/[^/]+/' <<<"$listing" | sort -u | grep -v '^lib/arm64-v8a/$' || true)"
  [[ -z "$other" ]] || { echo "$name: native libraries for other ABIs: $(tr '\n' ' ' <<<"$other")" >&2; exit 1; }
  dir="$tmp/$(basename "$APK" .apk)"
  mkdir -p "$dir"
  unzip -q -o "$APK" "lib/arm64-v8a/librosty_ffi.so" -d "$dir"
  bash scripts/check-ffi-exports.sh "$dir/lib/arm64-v8a/librosty_ffi.so"
  # E8.8: 16 KB page size. Every LOAD segment of the library must be aligned to at least 0x4000 (Android 15+ devices with
  # 16 KB pages refuse to load a 4 KB aligned library), and the APK must be zip-aligned for 16 KB pages.
  while read -r align; do
    (( align >= 0x4000 )) || { echo "$name: librosty_ffi.so LOAD segment aligned to $align (< 16384)" >&2; exit 1; }
  done < <(llvm-readelf -lW "$dir/lib/arm64-v8a/librosty_ffi.so" | awk '$1 == "LOAD" { print $NF }')
  "$BT/zipalign" -c -P 16 4 "$APK" || { echo "$name: not 16 KB zip-aligned (zipalign -P 16)" >&2; exit 1; }

  # dexdump: what the JVM and the system look up by name must be in the dex under that name.
  unzip -q -o "$APK" 'classes*.dex' -d "$dir"
  dex_all="$(for d in "$dir"/classes*.dex; do "$BT/dexdump" -f "$d"; done)"
  descriptors="$(grep "Class descriptor" <<<"$dex_all" | sed -E "s/.*'(.*)'.*/\1/")"
  need=("Ldev/rosty/core/RustNative;" "Ldev/rosty/core/RustEvents;")
  # Manifest components (application, activity, service, receiver, provider) from the binary manifest.
  while IFS= read -r cls; do
    [[ -n "$cls" ]] && need+=("L${cls//./\/};")
  done < <("$BT/aapt2" dump xmltree --file AndroidManifest.xml "$APK" | awk '
    /^ *E: / { tag = $2 }
    # An activity-alias name is only a manifest label; the class that must survive is its targetActivity.
    tag == "activity-alias" && /android:targetActivity\(0x01010202\)=/ {
      match($0, /="[^"]*"/); print substr($0, RSTART + 2, RLENGTH - 3)
    }
    /android:name\(0x01010003\)=/ && (tag == "application" || tag == "activity" || tag == "service" || tag == "receiver" || tag == "provider") {
      match($0, /="[^"]*"/); print substr($0, RSTART + 2, RLENGTH - 3)
    }')
  missing=0
  for d in "${need[@]}"; do
    grep -qxF "$d" <<<"$descriptors" || { echo "$name: dex lacks class $d (renamed or stripped by R8?)" >&2; missing=1; }
  done
  # RustNative's external funs and RustEvents.onEvent by name (a JNI lookup by name and signature).
  native_block="$(awk '/Class descriptor.*Ldev\/rosty\/core\/RustNative;/{f=1;next} /Class descriptor/{f=0} f' <<<"$dex_all")"
  for fn in init call headless tile audioPush audioPull setEventSink release; do
    grep -q "name          : '$fn'" <<<"$native_block" || { echo "$name: RustNative.$fn missing from dex" >&2; missing=1; }
  done
  events_block="$(awk '/Class descriptor.*Ldev\/rosty\/core\/RustEvents;/{f=1;next} /Class descriptor/{f=0} f' <<<"$dex_all")"
  grep -q "name          : 'onEvent'" <<<"$events_block" || { echo "$name: RustEvents.onEvent missing from dex" >&2; missing=1; }
  [[ $missing -eq 0 ]] || exit 1
  echo "$name: dex holds $(wc -l <<<"$descriptors") classes; ${#need[@]} required descriptors present (RustNative, RustEvents, manifest components)"
  echo "$name: $id versionCode $code, $signer, arm64-v8a only, librosty_ffi.so exports ok"
done
