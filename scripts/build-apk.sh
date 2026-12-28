#!/usr/bin/env bash
# Build an unsigned ARM64 release. Signing is intentionally external.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-$SDK/ndk/26.3.11579264}}"
HOST="${ANDROID_NDK_HOST_TAG:-linux-x86_64}"
TOOLS="$NDK/toolchains/llvm/prebuilt/$HOST/bin"
TARGET=aarch64-linux-android
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLS/aarch64-linux-android26-clang"
export CC_aarch64_linux_android="$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
export AR_aarch64_linux_android="$TOOLS/llvm-ar"
export CARGO_TARGET_DIR="$ROOT/engine/target"

for command in cargo gradle python3; do
    command -v "$command" >/dev/null || { echo "Missing $command" >&2; exit 1; }
done
[[ -n "$SDK" && -x "$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER" ]] || {
    echo "Set ANDROID_HOME and install NDK r26c for $HOST." >&2
    exit 1
}
export ANDROID_HOME="$SDK"
python3 "$ROOT/scripts/check-jni.py"
cd "$ROOT/engine"
cargo build --locked -p lf-jni --target "$TARGET" --release
LIB="$ROOT/app-project/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$LIB"
cp "$CARGO_TARGET_DIR/$TARGET/release/liblibrefiles.so" "$LIB/liblibrefiles.so"
cd "$ROOT/app-project"
gradle --no-daemon assembleRelease
APK="$ROOT/app-project/app/build/outputs/apk/release/app-release-unsigned.apk"
[[ -s "$APK" ]] || { echo "Expected unsigned APK not found." >&2; exit 1; }
printf 'Unsigned APK: %s\n' "$APK"
