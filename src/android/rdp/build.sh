#!/usr/bin/env bash
# Linux x86_64 or WSL. Requires cmake, make, gcc, perl, python3, curl, tar.
set -euo pipefail
proj="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$HOME/.cache/pairly-rdp-3.35"
cd "$HOME/.cache/pairly-rdp-3.35"
fetch() {
  if [ ! -f "$1" ]; then curl -fLsS "$2" -o "$1.part"; mv "$1.part" "$1"; fi
  echo "$3  $1" | sha256sum --check
}
fetch ndk.zip https://dl.google.com/android/repository/android-ndk-r27d-linux.zip 601246087a682d1944e1e16dd85bc6e49560fe8b6d61255be2829178c8ed15d9
fetch src.tar.gz https://github.com/FreeRDP/FreeRDP/releases/download/3.35.0/freerdp-3.35.0.tar.gz 573106E98D0A5CC74D7321AC0966BC0A73A5E02F2C0ACCA72A2DE30FBE39ACB8
fetch openssl.tar.gz https://github.com/openssl/openssl/releases/download/openssl-3.5.10/openssl-3.5.10.tar.gz 809c73022dfbda5dc7c6c6908cb838d59cbbace61c02f4e6b5cbf0b3c456ca03
if [ ! -d android-ndk-r27d ]; then
python3 - <<'PY'
import os,zipfile,stat
with zipfile.ZipFile("ndk.zip") as z:
 for e in z.infolist():
  mode=e.external_attr>>16
  if e.is_dir(): os.makedirs(e.filename,exist_ok=True)
  elif stat.S_ISLNK(mode): os.symlink(z.read(e).decode(),e.filename)
  else: os.chmod(z.extract(e),mode&0o777)
PY
fi
if [ ! -d freerdp-3.35.0 ]; then tar xf src.tar.gz; fi
for abi in arm64-v8a x86_64; do
if [ "$abi" = arm64-v8a ]; then target=aarch64-linux-android; arch=android-arm64; else target=x86_64-linux-android; arch=android-x86_64; fi
export ANDROID_NDK_ROOT="$PWD/android-ndk-r27d"
export PATH="$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
mkdir -p "$abi"
base="$PWD/$abi"
if [ ! -f "$base/ssl/lib/libssl.a" ] || [ ! -f "$base/ssl/.staged-prefix" ]; then
tar -xf openssl.tar.gz -C "$abi"
(
 cd "$abi/openssl-3.5.10"
 ./Configure "$arch" -D__ANDROID_API__=26 no-shared no-tests no-apps no-docs no-module -fPIC --prefix=/ssl --libdir=lib
 make -j8 build_libs
 make DESTDIR="$base" install_dev
 touch "$base/ssl/.staged-prefix"
) > "$abi/openssl.log" 2>&1 || { tail -20 "$abi/openssl.log"; exit 1; }
fi
base="$PWD/$abi"
cmake -S freerdp-3.35.0 -B "$base/rdp" \
  -DCMAKE_TOOLCHAIN_FILE="$PWD/android-ndk-r27d/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$abi" \
  -DANDROID_PLATFORM=26 \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
  -DCMAKE_INTERPROCEDURAL_OPTIMIZATION=OFF \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
  -DBUILD_SHARED_LIBS=OFF \
  -DWITH_CLIENT=OFF \
  -DWITH_CLIENT_COMMON=OFF \
  -DWITH_CHANNELS=OFF \
  -DWITH_SERVER=OFF \
  -DWITH_SERVER_INTERFACE=OFF \
  -DWITH_SAMPLE=OFF \
  -DWITH_MANPAGES=OFF \
  -DWITH_FFMPEG=OFF \
  -DWITH_OPENH264=OFF \
  -DWITH_SWSCALE=OFF \
  -DWITH_WEBP=OFF \
  -DWITH_OPUS=OFF \
  -DWITH_JPEG=OFF \
  -DWITH_PNG=OFF \
  -DWITH_JSON_DISABLED=ON \
  -DWITH_SMARTCARD_EMULATE=OFF \
  -DWITH_KRB5=OFF \
  -DWITH_OPENSSL=ON \
  -DOPENSSL_INCLUDE_DIR="$base/ssl/include" \
  -DOPENSSL_CRYPTO_LIBRARY="$base/ssl/lib/libcrypto.a" \
  -DOPENSSL_SSL_LIBRARY="$base/ssl/lib/libssl.a" \
  -DWITH_LIBUSB=OFF \
  -DWITH_X11=OFF \
  -DWITH_WAYLAND=OFF \
  -DWITH_FUSE=OFF \
  -DWITH_CUPS=OFF \
  -DWITH_AAD=OFF \
  -DWITH_TIMEZONE_ICU=OFF \
  -DWITH_ICU=OFF \
  -DWITH_TOOLS=OFF > "$base/config.log" 2>&1 || { tail -25 "$base/config.log"; exit 1; }
cmake --build "$base/rdp" --target freerdp -j8 > "$base/rdp.log" 2>&1 || { tail -22 "$base/rdp.log"; exit 1; }
find "$base/rdp" -name '*.a'
base="$PWD/$abi"
bin="$PWD/android-ndk-r27d/toolchains/llvm/prebuilt/linux-x86_64/bin"
out="$proj/app/src/main/jniLibs/$abi"
mkdir -p "$out"
"$bin/${target}26-clang" -shared -std=gnu11 -fPIC -O2 -fvisibility=hidden -fstack-protector-strong -Wl,-z,max-page-size=16384 -Wl,-z,defs -Wl,-z,relro,-z,now -Wl,--version-script="$proj/rdp/exports.map" -Wl,--gc-sections -Wl,-s \
  -I freerdp-3.35.0/include \
  -I "$base/rdp/include" \
  -I freerdp-3.35.0/winpr/include \
  -I "$base/rdp/winpr/include" \
  -I "$base/ssl/include" "$proj/rdp/session.c" "$base/rdp/libfreerdp/libfreerdp3.a" "$base/rdp/winpr/libwinpr/libwinpr3.a" "$base/ssl/lib/libssl.a" "$base/ssl/lib/libcrypto.a" -llog -lz -landroid -ldl -lm -o "$out/libpairly_rdp.so"
ls -lh "$out/libpairly_rdp.so"
done
