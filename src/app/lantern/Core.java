package app.lantern;

import android.graphics.Bitmap;

/** The native side (native/frontend.c): the mGBA libretro core, run a frame at a time. */
final class Core {
    static {
        System.loadLibrary("lantern");
    }

    // RETRO_DEVICE_ID_JOYPAD_* bits
    static final int B = 1, Y = 1 << 1, SELECT = 1 << 2, START = 1 << 3, UP = 1 << 4, DOWN = 1 << 5,
            LEFT = 1 << 6, RIGHT = 1 << 7, A = 1 << 8, X = 1 << 9, L = 1 << 10, R = 1 << 11;

    static native boolean load(String rom, String sav, String systemDir);
    static native void unload();
    static native double fps();
    static native double sampleRate();
    static native void run(int frames);
    static native void reset();
    static native void setButtons(int mask);
    static native int frameWidth();
    static native int frameHeight();
    static native void copyFrame(Bitmap bitmap);
    static native int readAudio(short[] out, int maxFrames, float volume);
    static native int audioQueued();
    static native boolean saveState(String path);
    static native boolean loadState(String path);
    static native void saveBattery();

    private Core() {}
}
