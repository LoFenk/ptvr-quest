#!/bin/sh
set -eu
cd "$(dirname "$0")"
NDK=${ANDROID_NDK_HOME:-"$ANDROID_HOME/ndk/27.1.12297006"}
case "$(uname -s)" in
Darwin) host=darwin-x86_64 ;;
Linux) host=linux-x86_64 ;;
*) echo "Use macOS or Linux with the Android NDK" >&2; exit 1 ;;
esac
bin=$NDK/toolchains/llvm/prebuilt/$host/bin
export CC_aarch64_linux_android=$bin/aarch64-linux-android34-clang
export AR_aarch64_linux_android=$bin/llvm-ar
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$CC_aarch64_linux_android
export CFLAGS_aarch64_linux_android="-D__ANDROID_API__=34"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
cargo build --manifest-path ../ptvr-node/Cargo.toml --target aarch64-linux-android --release --lib "$@"
mkdir -p app/src/main/jniLibs/arm64-v8a
cp ../ptvr-node/target/aarch64-linux-android/release/libptvr.so app/src/main/jniLibs/arm64-v8a/
