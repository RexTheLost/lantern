# Lantern

A small Game Boy, Game Boy Color and Game Boy Advance emulator for Android, built on the
[mGBA](https://mgba.io) libretro core.

- Add games (.gb, .gbc, .gba) from your phone's storage; battery saves are kept
- Touch controls with an 8-way D-pad; drag and resize every button (Menu → Edit buttons),
  separate layouts for portrait and landscape
- Save states (4 slots per game), fast-forward (hold or toggle, 2x–8x)
- Bluetooth and USB controllers (right trigger: fast-forward; left trigger or guide: menu)
- Volume, button opacity, smooth or sharp pixels, vibration
- Updates itself from this repository's releases
- Meta Quest: a floating window (touch buttons hidden, play with a Bluetooth gamepad) or full
  VR (Menu → Play in VR): the game on a big screen in front of you, played with the Touch
  controllers. Out of the box it plays like a handheld (left stick: D-pad, A/B: A/B, X: Select,
  Y: Start, triggers: L/R, either grip held: fast-forward, left menu button: back to the
  window); every input can be changed in window mode under Menu → Settings → VR controls

Needs a 64-bit phone on Android 7 or newer, or a Meta Quest 2, Pro, 3 or 3S (sideloaded). Download `lantern.apk` from the latest release.

## Building

On Windows, with the Android SDK in `../sdk` (build-tools 34.0.0, platform android-34, NDK
26.3.11579264, CMake 3.22.1), mGBA 0.10.5 cloned into `../mgba`, and the Khronos OpenXR loader
for Android 1.1.38 (Maven Central) unpacked into `../openxr` (`include/openxr/*.h`, `lib/libopenxr_loader.so`, arm64):

1. Build the core: configure mGBA with the NDK toolchain into `../build/mgba-arm64`
   (`-DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 -DBUILD_LIBRETRO=ON`, everything
   else off) and build the `mgba_libretro` target.
2. `python build.py` → `out/lantern.apk`
3. `python release.py "notes"` builds and publishes the version in `AndroidManifest.xml` as a
   GitHub release (updates must be signed with the same `lantern-debug.keystore`, which is not
   in this repository).

## Third-party code

The emulation is mGBA's libretro core, © Jeffrey Pfau and contributors, under the Mozilla
Public License 2.0. Its unmodified source is at https://github.com/mgba-emu/mgba (tag 0.10.5).
See `THIRD_PARTY.md`.
