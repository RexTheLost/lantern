package app.lantern;

import android.content.Context;
import android.content.SharedPreferences;

/** The player's settings (SharedPreferences). */
final class Settings {
    private final SharedPreferences p;

    Settings(Context c) {
        p = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    /** On a Meta Quest (window mode there is played with a gamepad, or VR mode) */
    static boolean isQuest() {
        String m = android.os.Build.MANUFACTURER, model = android.os.Build.MODEL;
        return "Oculus".equalsIgnoreCase(m) || "Meta".equalsIgnoreCase(m) || model.toLowerCase().contains("quest");
    }

    boolean showTouch() { return p.getBoolean("show_touch", !isQuest()); } // the touch buttons
    void showTouch(boolean v) { p.edit().putBoolean("show_touch", v).apply(); }

    int volume() { return p.getInt("volume", 80); }              // 0-100
    void volume(int v) { p.edit().putInt("volume", v).apply(); }

    int fastSpeed() { return p.getInt("fast_speed", 3); }        // 2-8x
    void fastSpeed(int v) { p.edit().putInt("fast_speed", v).apply(); }

    boolean smooth() { return p.getBoolean("smooth", false); }   // smooth scaling, else sharp pixels
    void smooth(boolean v) { p.edit().putBoolean("smooth", v).apply(); }

    boolean vibrate() { return p.getBoolean("vibrate", true); }  // a tap on each button press
    void vibrate(boolean v) { p.edit().putBoolean("vibrate", v).apply(); }

    int opacity() { return p.getInt("opacity", 60); }            // touch buttons, 10-100
    void opacity(int v) { p.edit().putInt("opacity", v).apply(); }

    boolean fastToggle() { return p.getBoolean("fast_toggle", false); } // tap to toggle, else hold
    void fastToggle(boolean v) { p.edit().putBoolean("fast_toggle", v).apply(); }

    boolean autoUpdate() { return p.getBoolean("auto_update", true); } // check for a new version on start
    void autoUpdate(boolean v) { p.edit().putBoolean("auto_update", v).apply(); }

    boolean showBattery() { return p.getBoolean("show_battery", true); } // the battery gauge in game
    void showBattery(boolean v) { p.edit().putBoolean("show_battery", v).apply(); }

    String layout(String key) { return p.getString("layout_" + key, null); }
    void layout(String key, String value) { p.edit().putString("layout_" + key, value).apply(); }
}
