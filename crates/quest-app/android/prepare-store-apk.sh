#!/usr/bin/env bash
# Produce an unsigned, aligned APK. Keep store keys and distribution outside this build.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${APP_APK_OUT_DIR:-"$here/../target/android-apk"}
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-"$HOME/Android/Sdk"}}
tools="$sdk/build-tools/35.0.0"
name=jellyfin-3d-release
mkdir -p "$out"
work=$(mktemp -d "$out/.store-build.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
work=$(cd "$work" && pwd)

# xr-core links OpenXR statically. Horizon's upload validator additionally expects the
# official Android loader at the standard shared-library path in the store package.
version=1.1.60
sha=9a21ecea6b308d3a7fcf261412bec4cb1ae9148ba053d6b24da468fef96029c7
artifact=org/khronos/openxr/openxr_loader_for_android
curl --fail --silent --show-error --location --retry 3 -o "$work/loader.aar" \
    "https://repo.maven.apache.org/maven2/$artifact/$version/openxr_loader_for_android-$version.aar"
printf '%s  %s\n' "$sha" "$work/loader.aar" | sha256sum --check --status
lib=arm64-v8a/libopenxr_loader.so
mkdir -p "$work/lib/arm64-v8a"
unzip -p "$work/loader.aar" "jni/$lib" > "$work/lib/$lib"
test -s "$work/lib/$lib"

APP_ABI=arm64-v8a APP_APK_OUT_DIR="$work" "$here/build.sh" --release
# Use the harness's unsigned intermediate, never its debug-signed sideload APK.
(
    cd "$work"
    "$tools/aapt" add -0 so "$name-unaligned.apk" "lib/$lib"
    "$tools/zipalign" -P 16 4 "$name-unaligned.apk" unsigned.apk
    "$tools/zipalign" -c -P 16 4 unsigned.apk
    unzip -tq unsigned.apk "lib/$lib" "lib/arm64-v8a/libquest_app.so"
)
mv "$work/unsigned.apk" "$out/jellyfin-3d-store-unsigned.apk"
printf 'Ready for store signing: %s\n' "$out/jellyfin-3d-store-unsigned.apk"
