#!/bin/sh
# Builds the libvlc.so that casts text subtitles, and puts it in the app.
# Needs the Android SDK and NDK: set ANDROID_SDK and ANDROID_NDK.
# Use --fetch-only to only get the sources and apply the patches.
set -e

HERE="$(cd "$(dirname "$0")"; pwd -P)"
ROOT="$(cd "$HERE/../.."; pwd -P)"
# The versions that the patches have been made for and tested with
LIBVLCJNI_HASH=0c32e70aff29b01a67f5c734f9f7fd72070bbe7b
LIB=libs/arm64-v8a/libvlc.so

cd "$ROOT"
if [ ! -d libvlcjni ]; then
    git clone https://code.videolan.org/videolan/libvlcjni.git -b libvlcjni-3.x
    git -C libvlcjni reset --hard "$LIBVLCJNI_HASH"
fi
cd libvlcjni
if [ ! -d vlc ]; then
    # get-vlc.sh applies all the patches of this folder on the VLC 3.0 sources
    cp "$HERE"/patches/*.patch libvlc/patches/
    # -b: its check of the applied patches doesn't find the ids written by recent git versions
    buildsystem/get-vlc.sh -b
else
    echo "libvlcjni/vlc already exists: using it as it is"
fi
[ "$1" = "--fetch-only" ] && exit 0

: "${ANDROID_SDK:?is not set}" "${ANDROID_NDK:?is not set}"
# "make install" wants this file, which is not generated for Android
cp -n vlc/share/org.videolan.vlc.appdata.xml.in.in vlc/share/org.videolan.vlc.appdata.xml || true
export ACLOCAL_PATH="${ACLOCAL_PATH:-/usr/share/aclocal}"
export PATH="$PWD/vlc/extras/tools/build/bin:$PATH"
buildsystem/compile-libvlc.sh -a arm64 --release --with-prebuilt-contribs

mkdir -p "$ROOT/application/app/src/main/jniLibs/arm64-v8a"
cp "libvlc/jni/$LIB" "$ROOT/application/app/src/main/jniLibs/arm64-v8a/"
echo "Engine ready. Build the app with: gradle :application:app:assembleDebug"
