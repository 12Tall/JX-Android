#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
rev=5bf9317437e8c58b0d6c93413ca545a405a2db81
[[ $(git -C third_party/JX rev-parse HEAD) == "$rev" ]] || { echo 'Expected JX v0.8.0' >&2; exit 1; }
ndk=${ANDROID_NDK_HOME:-${ANDROID_HOME:?}/ndk/28.2.13676358}
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
[[ $# -gt 0 ]] || set -- arm64-v8a x86_64
for abi in "$@"; do
  case "$abi" in
    x86_64) target=x86_64-linux-android ;;
    arm64-v8a) target=aarch64-linux-android ;;
    *) exit 2 ;;
  esac
  work="$PWD/build/jx/$abi"
  mkdir -p "$work" "$work/jniLibs/$abi"
  src=$(mktemp -d "$work/export.XXXXXXXX")
  git -C third_party/JX archive "$rev" | tar -x -C "$src"
  for patch in patches/*.patch; do
    (cd "$src" && git apply --whitespace=error - < "$OLDPWD/$patch")
  done
  export CARGO_TARGET_DIR="$work/target"
  export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android26-clang"
  export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$bin/x86_64-linux-android26-clang"
  export RUSTFLAGS="--remap-path-prefix=$src=jx -C strip=symbols"
  cargo build -j 3 --manifest-path "$src/Cargo.toml" --release --locked --offline --target "$target"
  install -m 755 "$CARGO_TARGET_DIR/$target/release/jx" "$work/jniLibs/$abi/libjx.so"
  rm -rf "$src"
done
