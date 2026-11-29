# Third-party software

## mGBA

Lantern's APK includes `libmgba_libretro.so`, built without changes from mGBA 0.10.5.

- Copyright © 2013–2025 Jeffrey Pfau and the mGBA contributors
- License: Mozilla Public License 2.0, https://www.mozilla.org/en-US/MPL/2.0/
- Source code: https://github.com/mgba-emu/mgba/tree/0.10.5

The libretro API header (`libretro.h`, used to build Lantern's native code) is © the
RetroArch team, under the MIT license; it ships with mGBA's source in
`src/platform/libretro/`.

## Khronos OpenXR loader

`libopenxr_loader.so` (arm64) and the OpenXR headers from `org.khronos.openxr:openxr_loader_for_android`
1.1.38 (Maven Central), used for VR mode on Meta Quest.

- Copyright © The Khronos Group Inc.
- License: Apache License 2.0, https://www.apache.org/licenses/LICENSE-2.0
- Source code: https://github.com/KhronosGroup/OpenXR-SDK-Source
