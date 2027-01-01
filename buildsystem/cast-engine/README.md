# VLC for Android with cast and automatic subtitles

This branch holds two features:

- **Subtitles on Chromecast**: text subtitles (SRT, ASS/SSA, WebVTT, MP4 text), built in
  or in a separate file, are shown when casting a video stored on the phone. Hebrew and
  Arabic lines are laid out right-to-left. Bitmap subtitles are not supported.
- **Automatic subtitles**: when a video starts, the subtitles in the preferred language
  are picked, or found on OpenSubtitles and checked against the video.

## Building

Casting needs changes in the VLC engine, which is a separate repository. They are in
`patches/`, to apply after the patches of libvlcjni. Patches 21 to 24 come from
[VideoLAN merge request 10438](https://code.videolan.org/videolan/vlc/-/merge_requests/10438)
by Conor Mahany.

1. `ANDROID_SDK=... ANDROID_NDK=... buildsystem/cast-engine/build-engine.sh`
   (tested with NDK 27.0.12077973). With GCC 15, the m4 of `extras/tools` has to be built
   with `CC="gcc -std=gnu17"`.
2. `gradle :application:app:assembleDebug`, for arm64-v8a phones (tested with Gradle 9.6.0
   and JDK 21). Without the web files of VLC's remote access, which
   `buildsystem/compile-remoteaccess.sh` gets, only that feature is missing.

The automatic search needs an OpenSubtitles key: set `open_subtitles_personal_api_key` in
`~/.gradle/gradle.properties`. The key ends up inside the APK, so don't share that APK.
