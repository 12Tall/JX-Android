#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
rev=f5fe5372bcd3b1ab15e0dfdd4b9188c0c80abb3c
[[ $(git -C third_party/JX rev-parse HEAD) == "$rev" ]] || { echo 'Expected JX v0.11.0' >&2; exit 1; }
ndk=${ANDROID_NDK_HOME:-${ANDROID_HOME:?}/ndk/28.2.13676358}
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
sqlite=sqlite-amalgamation-3550000
zip="$PWD/build/$sqlite.zip"
mkdir -p build
if [[ ! -f "$zip" ]]; then
  tmp=$(mktemp "$zip.XXXXXXXX")
  trap 'rm -f "$tmp"' EXIT
  curl -fsS --max-time 120 "https://www.sqlite.org/2026/$sqlite.zip" -o "$tmp"
  mv "$tmp" "$zip"
fi
echo "c3408626159420e3096ff78825648787eb92e3e1250ecbae1ea096cfeb1fd782  $zip" | sha256sum -c -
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
  unzip -q "$zip" "$sqlite/sqlite3.[ch]" -d "$src"
  cc="$bin/${target}26-clang"
  flags=(-O2 -fPIC -fvisibility=hidden -ffunction-sections -fdata-sections "-ffile-prefix-map=$src=jx")
  "$cc" "${flags[@]}" -DSQLITE_OMIT_LOAD_EXTENSION -DSQLITE_OMIT_SHARED_CACHE \
    -DSQLITE_OMIT_DEPRECATED -DSQLITE_TEMP_STORE=3 \
    -DSQLITE_DQS=0 -DSQLITE_DEFAULT_MEMSTATUS=0 -DSQLITE_MAX_EXPR_DEPTH=64 \
    -c "$src/$sqlite/sqlite3.c" -o "$src/sqlite.o"
  "$cc" "${flags[@]}" -Wall -Werror -c "$src/src/android.c" -o "$src/host.o"
  "$cc" "${flags[@]}" -Wall -Werror -I"$src/$sqlite" -c "$src/src/provider.c" -o "$src/provider.o"
  "$bin/llvm-ar" rcs "$src/libservices.a" "$src/"{host,provider,sqlite}.o
  export CARGO_TARGET_DIR="$work/target"
  export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android26-clang"
  export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$bin/x86_64-linux-android26-clang"
  export RUSTFLAGS="--remap-path-prefix=$src=jx -C strip=symbols -L $src -l static=services -l z -C link-arg=-Wl,-z,max-page-size=16384"
  cargo build -j 3 --manifest-path "$src/Cargo.toml" --release --locked --offline --target "$target"
  install -m 755 "$CARGO_TARGET_DIR/$target/release/jx" "$work/jniLibs/$abi/libjx.so"
  rm -rf "$src"
done
