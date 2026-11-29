package app.lantern;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Which Touch controller input does what in VR mode. native/vr.c reports the controller raw
 * (one bit per input in INPUTS order); map() turns that into game buttons. The player picks
 * the inputs in Settings → VR controls (window mode); the defaults hold it like a handheld.
 */
final class VrControls {
    /** Controller inputs, in the bit order of native/vr.c (VR_IN_*). */
    static final String[] INPUTS = {
        "A button", "B button", "X button", "Y button",
        "Left trigger", "Right trigger", "Left grip", "Right grip",
        "Left stick click", "Right stick click", "Menu button (left)",
        "Left stick up", "Left stick down", "Left stick left", "Left stick right",
        "Right stick up", "Right stick down", "Right stick left", "Right stick right",
    };
    static final int NONE = -1;
    private static final int A_BTN = 0, B_BTN = 1, X_BTN = 2, Y_BTN = 3, LTRIG = 4, RTRIG = 5,
            LGRIP = 6, RGRIP = 7, MENU = 10, LSTICK = 11, RSTICK = 15;

    /** What can be set: the game's buttons, then fast-forward and leaving VR. */
    static final String[] FUNCTIONS = { "A", "B", "Select", "Start", "L", "R", "Fast-forward (hold)", "Back to window" };
    private static final String[] KEYS = { "a", "b", "select", "start", "l", "r", "fast", "exit" };
    private static final int[] DEFAULTS = { A_BTN, B_BTN, X_BTN, Y_BTN, LTRIG, RTRIG, RGRIP, MENU };
    static final int FAST = 6, EXIT = 7;
    private static final int[] GAME_BITS = { Core.A, Core.B, Core.SELECT, Core.START, Core.L, Core.R };

    /** The D-pad is a whole stick (a stick's directions can also be picked as single buttons). */
    static final String[] DPADS = { "Left stick", "Right stick", "None" };

    private final SharedPreferences p;

    VrControls(Context c) {
        p = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    int input(int function) { return p.getInt("vr_" + KEYS[function], DEFAULTS[function]); }
    void input(int function, int input) { p.edit().putInt("vr_" + KEYS[function], input).apply(); }

    int dpad() { return p.getInt("vr_dpad", 0); }
    void dpad(int v) { p.edit().putInt("vr_dpad", v).apply(); }

    /** Fast-forward on both grips: held either one. */
    boolean bothGrips() { return p.getBoolean("vr_fast_both", true); }
    void bothGrips(boolean v) { p.edit().putBoolean("vr_fast_both", v).apply(); }

    void reset() {
        SharedPreferences.Editor e = p.edit();
        for (String k : KEYS) e.remove("vr_" + k);
        e.remove("vr_dpad").remove("vr_fast_both").apply();
    }

    static String name(int input) {
        return input == NONE ? "Nothing" : INPUTS[input];
    }

    /** "A button" or, for fast-forward with both grips, "Either grip". */
    String describe(int function) {
        if (function == FAST && bothGrips()) return "Either grip";
        return name(input(function));
    }

    /** A snapshot of the mapping, read once when VR starts. */
    Mapping mapping() {
        Mapping m = new Mapping();
        for (int f = 0; f < GAME_BITS.length; f++) m.game[f] = mask(input(f));
        m.fast = bothGrips() ? (1 << LGRIP) | (1 << RGRIP) : mask(input(FAST));
        m.exit = mask(input(EXIT));
        int d = dpad();
        m.stick = d == 0 ? LSTICK : d == 1 ? RSTICK : NONE;
        return m;
    }

    private static int mask(int input) {
        return input == NONE ? 0 : 1 << input;
    }

    static final class Mapping {
        final int[] game = new int[GAME_BITS.length];
        int fast, exit, stick;

        /** The game's buttons (Core bits) for these controller inputs. */
        int buttons(int raw) {
            int b = 0;
            for (int f = 0; f < game.length; f++)
                if ((raw & game[f]) != 0) b |= GAME_BITS[f];
            if (stick != NONE) {
                if ((raw & 1 << stick) != 0) b |= Core.UP;
                if ((raw & 1 << (stick + 1)) != 0) b |= Core.DOWN;
                if ((raw & 1 << (stick + 2)) != 0) b |= Core.LEFT;
                if ((raw & 1 << (stick + 3)) != 0) b |= Core.RIGHT;
            }
            return b;
        }

        boolean fast(int raw) { return (raw & fast) != 0; }
        boolean exit(int raw) { return (raw & exit) != 0; }
    }
}
