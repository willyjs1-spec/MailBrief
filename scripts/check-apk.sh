#!/usr/bin/env bash
# Static checks that decide whether an APK installs on current Android versions.
set -uo pipefail
APK="$1"
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
OUT=apk-check.txt
FAIL=0
{
  echo "APK: $APK ($(du -h "$APK" | cut -f1))"
  echo "Build tools: $(basename "$BT")"
  echo
  echo "== Manifest (package, SDK levels) =="
  "$BT/aapt2" dump badging "$APK" | grep -E "^package:|sdkVersion|targetSdkVersion|application-label:" || FAIL=1
  echo
  echo "== Play Protect sensitive permissions (must be none: browser sideloads are blocked in Indonesia) =="
  BAD=$("$BT/aapt2" dump xmltree "$APK" --file AndroidManifest.xml | grep -oE "BIND_NOTIFICATION_LISTENER_SERVICE|BIND_ACCESSIBILITY_SERVICE|READ_SMS|RECEIVE_SMS" | sort -u || true)
  if [ -z "$BAD" ]; then echo "none: OK"; else echo "FOUND: $BAD"; FAIL=1; fi
  echo
  echo "== Signature (v2/v3 required on Android 11+) =="
  "$BT/apksigner" verify --verbose "$APK" | grep -E "Verifies|v1 scheme|v2 scheme|v3 scheme|v3.1 scheme|Number of signers" || FAIL=1
  "$BT/apksigner" verify "$APK" || FAIL=1
  echo
  echo "== Native libraries (16 KB page-size rule, Android 15+) =="
  LIBS=$(unzip -l "$APK" | awk '{print $4}' | grep -E '^lib/.+\.so$' || true)
  if [ -z "$LIBS" ]; then echo "No native .so libraries: 16 KB page-size rule does not apply."; else echo "$LIBS"; fi
  echo
  echo "== ELF segment alignment of 64-bit libraries (must be >= 16 KB) =="
  TMP=$(mktemp -d); unzip -q -o "$APK" 'lib/*' -d "$TMP" 2>/dev/null || true
  for so in $(find "$TMP/lib" -path '*64*' -name '*.so' 2>/dev/null); do
    MIN=$(readelf -lW "$so" | awk '$1=="LOAD"{print $NF}' | sort -u | head -1)
    ALIGN=$((MIN))
    if [ "$ALIGN" -ge 16384 ]; then R=OK; else R=FAIL; FAIL=1; fi
    echo "$R  ${so#$TMP/}  LOAD align=$MIN"
  done
  rm -rf "$TMP"
  echo
  echo "== Zip alignment (4 bytes; 16 KB for any .so) =="
  if "$BT/zipalign" -c -P 16 -v 4 "$APK" | tail -1; then echo "alignment OK"; else echo "alignment FAILED"; FAIL=1; fi
  echo
  echo "== testOnly flag (blocks normal install) =="
  if "$BT/aapt2" dump xmltree "$APK" --file AndroidManifest.xml | grep -q "testOnly"; then echo "testOnly is set: FAIL"; FAIL=1; else echo "not set: OK"; fi
} > "$OUT" 2>&1
cat "$OUT"
exit $FAIL
