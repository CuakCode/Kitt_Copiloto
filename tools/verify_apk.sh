#!/usr/bin/env bash
# Auditoría final de un APK de Kitt Copiloto:
#   - ausencia de permisos de red / trackers en el manifiesto compilado (aapt2 dump permissions)
#   - alineación ZIP de 16 KB (zipalign -c -P 16)
#   - alineación ELF de 16 KB (PT_LOAD p_align >= 0x4000) de todos los .so arm64-v8a
# Uso: tools/verify_apk.sh app/build/outputs/apk/debug/app-debug.apk
set -euo pipefail

APK="${1:?Uso: $0 <ruta.apk>}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK="${ANDROID_HOME:-/usr/local/android-sdk}"
BT="$SDK/build-tools/36.1.0"
NDK="$SDK/ndk/30.0.16248370"
READELF="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
NM="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm"
AAPT2="$BT/aapt2"
ZIPALIGN="$BT/zipalign"
JAVAP="${JAVA_HOME:+$JAVA_HOME/bin/javap}"
if [ -z "$JAVAP" ] || [ ! -x "$JAVAP" ]; then
  JAVAP="$(command -v javap || true)"
fi

fail=0

echo "== Permisos del APK =="
PERMS="$("$AAPT2" dump permissions "$APK")"
echo "$PERMS"
for forbidden in android.permission.INTERNET android.permission.ACCESS_NETWORK_STATE android.permission.ACCESS_WIFI_STATE android.permission.QUERY_ALL_PACKAGES android.permission.WRITE_CONTACTS android.permission.BLUETOOTH_SCAN android.permission.ACCESS_FINE_LOCATION android.permission.ACCESS_COARSE_LOCATION; do
  if grep -q "$forbidden" <<<"$PERMS"; then
    echo "ERROR: permiso prohibido presente: $forbidden"
    fail=1
  fi
done

echo "== zipalign -c -P 16 -v 4 =="
if "$ZIPALIGN" -c -P 16 -v 4 "$APK" > /tmp/copiloto-zipalign.txt 2>&1; then
  echo "OK: APK alineado a páginas de 16 KB"
else
  echo "ERROR: zipalign falló"
  tail -20 /tmp/copiloto-zipalign.txt
  fail=1
fi

echo "== Alineación ELF de librerías arm64-v8a =="
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
unzip -q "$APK" 'lib/arm64-v8a/*.so' -d "$TMP" 2>/dev/null || true
found=0
for so in "$TMP"/lib/arm64-v8a/*.so; do
  [ -f "$so" ] || continue
  found=1
  name="$(basename "$so")"
  align="$("$READELF" -l "$so" | awk '/LOAD/{print $NF}' | sort -u | tr '\n' ' ')"
  echo "$name: LOAD align = $align"
  bad=0
  for a in $align; do
    # Los valores son hex (0x4000 = 16384). Cualquier alineación menor a 0x4000 falla.
    if [ $((a)) -lt 16384 ]; then bad=1; fi
  done
  if [ "$bad" -ne 0 ]; then
    echo "ERROR: $name tiene segmentos LOAD con alineación < 16 KB"
    fail=1
  fi
done
if [ "$found" -eq 0 ]; then
  echo "ERROR: no se encontraron librerías arm64-v8a en el APK"
  fail=1
fi

echo "== Verificación de declaraciones external fun / símbolos JNI =="
VARIANT=debug
CAP=Debug
case "$(basename "$APK")" in
  *release*) VARIANT=release; CAP=Release ;;
esac
CLASSES_DIR="$ROOT/core/ml-native/build/intermediates/built_in_kotlinc/$VARIANT/compile${CAP}Kotlin/classes"
if [ ! -f "$CLASSES_DIR/com/copiloto/core/mlnative/NativeBindingsKt.class" ] && [ ! -f "$CLASSES_DIR/com/copiloto/core/mlnative/WhisperNative.class" ]; then
  CLASS_FILE="$(find "$ROOT/core/ml-native/build" -type f -path "*/$VARIANT/*/com/copiloto/core/mlnative/WhisperNative.class" 2>/dev/null | grep -v UnitTest | head -1)"
  if [ -n "$CLASS_FILE" ]; then
    CLASSES_DIR="${CLASS_FILE%/com/copiloto/core/mlnative/WhisperNative.class}"
  else
    CLASSES_DIR=""
  fi
fi
if [ -z "$CLASSES_DIR" ] || [ -z "$JAVAP" ]; then
  echo "ERROR: no se pudieron localizar las clases compiladas de core:ml-native o javap"
  fail=1
else
  if ! python3 "$ROOT/tools/verify_jni_symbols.py" "$CLASSES_DIR" "$TMP/lib/arm64-v8a/libcopiloto_native.so" "$JAVAP" "$NM"; then
    echo "ERROR: la verificación de símbolos JNI falló"
    fail=1
  fi
fi

if [ "$fail" -ne 0 ]; then
  echo "AUDITORÍA APK: FALLÓ"
  exit 1
fi
echo "AUDITORÍA APK: OK"
