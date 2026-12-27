#!/usr/bin/env bash
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP="$ROOT/app"
WORK="$ROOT/.tdlib-build"
TDLIB_SRC="$WORK/td"
HOST_BUILD="$WORK/host"
ANDROID_BUILD="$WORK/android"
OPENSSL_SRC="$WORK/openssl"
ZLIB_SRC="$WORK/zlib"
OPENSSL_PREFIX="$WORK/prefix/openssl"
ZLIB_PREFIX="$WORK/prefix/zlib"
ANDROID_API="24"
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"

if [[ -z "$NDK" || ! -d "$NDK" ]]; then
  echo "Android NDK not found. Set ANDROID_NDK_HOME or ANDROID_NDK_ROOT." >&2
  exit 2
fi

mkdir -p "$WORK" "$APP/src/main/java/org/drinkless/tdlib" "$APP/src/main/jniLibs/arm64-v8a"

TDLIB_COMMIT="61f2c63ee8aa0020f00d1d937b3eefb47a466767" # TDLib 1.8.73
if [[ ! -d "$TDLIB_SRC/.git" ]]; then
  git init -q "$TDLIB_SRC"
fi
git -C "$TDLIB_SRC" fetch --depth 1 https://github.com/tdlib/td.git "$TDLIB_COMMIT"
git -C "$TDLIB_SRC" checkout -q --detach "$TDLIB_COMMIT"

# Build TDLib's code generators on the host.
cmake -S "$TDLIB_SRC" -B "$HOST_BUILD" \
  -DCMAKE_BUILD_TYPE=Release \
  -DTD_ENABLE_JNI=ON \
  -DTD_ENABLE_LTO=OFF
cmake --build "$HOST_BUILD" --target prepare_cross_compiling td_generate_java_api --parallel "$(nproc)"

JAVA_ROOT="$APP/src/main/java"
JAVA_PACKAGE="$JAVA_ROOT/org/drinkless/tdlib"
mkdir -p "$JAVA_PACKAGE"
cp "$TDLIB_SRC/example/java/org/drinkless/tdlib/Client.java" "$JAVA_PACKAGE/Client.java"
"$HOST_BUILD/td/generate/td_generate_java_api" \
  TdApi \
  "$TDLIB_SRC/td/generate/auto/tlo/td_api.tlo" \
  "$JAVA_ROOT" \
  org/drinkless/tdlib

test -s "$JAVA_PACKAGE/TdApi.java"

# Build OpenSSL 1.1.1w for Android arm64. This keeps the native dependency set
# pinned and reproducible instead of silently linking the host OpenSSL.
if [[ ! -f "$OPENSSL_PREFIX/lib/libcrypto.a" ]]; then
  if [[ ! -d "$OPENSSL_SRC/.git" ]]; then
    git clone --depth 1 --branch OpenSSL_1_1_1w https://github.com/openssl/openssl.git "$OPENSSL_SRC"
  fi
  export ANDROID_NDK_ROOT="$NDK"
  export PATH="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
  pushd "$OPENSSL_SRC" >/dev/null
  ./Configure android-arm64 -D__ANDROID_API__="$ANDROID_API" no-shared no-tests --prefix="$OPENSSL_PREFIX"
  make -j"$(nproc)"
  make install_sw
  popd >/dev/null
fi

# Build static zlib for the same Android ABI.
if [[ ! -f "$ZLIB_PREFIX/lib/libz.a" ]]; then
  if [[ ! -d "$ZLIB_SRC/.git" ]]; then
    git clone --depth 1 --branch v1.3.1 https://github.com/madler/zlib.git "$ZLIB_SRC"
  fi
  cmake -S "$ZLIB_SRC" -B "$WORK/zlib-android" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM="android-$ANDROID_API" \
    -DCMAKE_INSTALL_PREFIX="$ZLIB_PREFIX" \
    -DCMAKE_INSTALL_LIBDIR=lib \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DBUILD_SHARED_LIBS=OFF \
    -DZLIB_BUILD_EXAMPLES=OFF
  cmake --build "$WORK/zlib-android" --target install --parallel "$(nproc)"
fi

# Compile the actual TDLib sources and its JNI bridge for Android.
cmake -S "$APP/src/main/cpp" -B "$ANDROID_BUILD" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM="android-$ANDROID_API" \
  -DANDROID_STL=c++_shared \
  -DCMAKE_BUILD_TYPE=Release \
  -DTD_ENABLE_JNI=ON \
  -DTDLIB_SOURCE_DIR="$TDLIB_SRC" \
  -DOPENSSL_ROOT_DIR="$OPENSSL_PREFIX" \
  -DOPENSSL_USE_STATIC_LIBS=TRUE \
  -DOPENSSL_INCLUDE_DIR="$OPENSSL_PREFIX/include" \
  -DOPENSSL_CRYPTO_LIBRARY="$OPENSSL_PREFIX/lib/libcrypto.a" \
  -DOPENSSL_SSL_LIBRARY="$OPENSSL_PREFIX/lib/libssl.a" \
  -DZLIB_ROOT="$ZLIB_PREFIX" \
  -DZLIB_INCLUDE_DIR="$ZLIB_PREFIX/include" \
  -DZLIB_LIBRARY="$ZLIB_PREFIX/lib/libz.a" \
  -DCMAKE_FIND_ROOT_PATH="$OPENSSL_PREFIX;$ZLIB_PREFIX" \
  -DTD_ENABLE_LTO=OFF
cmake --build "$ANDROID_BUILD" --target tdjni --parallel "$(nproc)"

JNI_OUTPUT="$(find "$ANDROID_BUILD" -type f -name 'libtdjni.so' -print -quit)"
if [[ -z "$JNI_OUTPUT" ]]; then
  echo "TDLib native JNI library was not produced." >&2
  exit 3
fi
cp "$JNI_OUTPUT" "$APP/src/main/jniLibs/arm64-v8a/libtdjni.so"

CXX_SHARED="$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so"
if [[ ! -f "$CXX_SHARED" ]]; then
  echo "NDK libc++_shared.so not found at $CXX_SHARED" >&2
  exit 4
fi
cp "$CXX_SHARED" "$APP/src/main/jniLibs/arm64-v8a/libc++_shared.so"

echo "Built TDLib 1.8.73 ($TDLIB_COMMIT) for arm64-v8a."
