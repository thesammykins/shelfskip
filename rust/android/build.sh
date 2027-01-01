#!/usr/bin/env bash
# Builds the shared core for both Android ABIs and generates its Kotlin binding.
# Gradle runs this as :core:rust:buildRustCore. Usage: build.sh <ndk> <min-sdk> <out-dir>
set -euo pipefail

ndk=$1 api=$2 out=$3
cd "$(dirname "${BASH_SOURCE[0]}")/.."
export PATH="$HOME/.cargo/bin:$PATH"
command -v cargo >/dev/null || { echo "Rust is missing. Install rustup, then: rustup target add armv7-linux-androideabi aarch64-linux-android" >&2; exit 1; }

case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) host=linux-x86_64 ;;
  Darwin-*) host=darwin-x86_64 ;;
  *) echo "No NDK toolchain for $(uname -s) $(uname -m)" >&2; exit 1 ;;
esac
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"

export CC_armv7_linux_androideabi="$bin/armv7a-linux-androideabi$api-clang" AR_armv7_linux_androideabi="$bin/llvm-ar"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$bin/armv7a-linux-androideabi$api-clang"
export CC_aarch64_linux_android="$bin/aarch64-linux-android$api-clang" AR_aarch64_linux_android="$bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android$api-clang"
# Android 15 devices may use 16 KB pages.
page="-C link-arg=-Wl,-z,max-page-size=16384"

rm -rf "$out" && mkdir -p "$out/jniLibs/armeabi-v7a" "$out/jniLibs/arm64-v8a" "$out/kotlin"
for pair in armv7-linux-androideabi:armeabi-v7a aarch64-linux-android:arm64-v8a; do
  target=${pair%%:*} abi=${pair##*:}
  RUSTFLAGS=$page cargo build --locked --profile android -p shelfskip-android --lib --target "$target"
  cp "target/$target/android/libshelfskip_android.so" "$out/jniLibs/$abi/"
done
# The generator reads the interface from an unstripped library, so it gets a host build of its own.
cargo build --locked -p shelfskip-android --lib
host_lib=target/debug/libshelfskip_android.so
[ -f "$host_lib" ] || host_lib=target/debug/libshelfskip_android.dylib
cargo run --locked -p shelfskip-android --features cli --bin uniffi-bindgen -- \
  generate --library "$host_lib" --config android/uniffi.toml --language kotlin --no-format --out-dir "$out/kotlin"
[ -n "$(find "$out/kotlin" -name '*.kt')" ] || { echo "No Kotlin binding was generated" >&2; exit 1; }
