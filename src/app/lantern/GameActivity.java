package app.lantern;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Bundle;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.DateFormat;
import java.util.Date;

/** Runs a game: the emulation thread, sound, touch and controller input, and the menu. */
public class GameActivity extends Activity implements GameView.Listener {
    private static final int SLOTS = 4;

    private Settings settings;
    private GameView view;
    private File rom, saveDir, stateDir;
    private AudioTrack audio;
    private Thread thread;
    private volatile boolean running, paused;
    private volatile boolean fastHeld, fastToggled;
    private volatile int padMask;
    private int axisMask;
    private final BroadcastReceiver battery = new BatteryReceiver(this);

    /** The battery level and charging state for the gauge (a named class: d8 34.0 fails on it anonymous). */
    static final class BatteryReceiver extends BroadcastReceiver {
        private final GameActivity a;

        BatteryReceiver(GameActivity a) { this.a = a; }

        @Override
        public void onReceive(Context c, Intent i) {
            int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            if (a.view != null && level >= 0 && scale > 0)
                a.view.setBattery(level * 100 / scale, status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL);
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        settings = new Settings(this);
        rom = new File(getIntent().getStringExtra("rom"));
        saveDir = new File(getFilesDir(), "saves");
        stateDir = new File(getFilesDir(), "states");
        saveDir.mkdirs();
        stateDir.mkdirs();
        String base = rom.getName().replaceFirst("\\.[^.]+$", "");
        if (!Core.load(rom.getAbsolutePath(), new File(saveDir, base + ".sav").getAbsolutePath(),
                getFilesDir().getAbsolutePath())) {
            Toast.makeText(this, "Lantern couldn't start " + rom.getName(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (getIntent().getBooleanExtra("handoff", false)) {   // back from VR mode
            File h = VrActivity.handoff(this);
            if (h.exists()) {
                Core.loadState(h.getAbsolutePath());
                h.delete();
            }
        }
        view = new GameView(this, settings, this);
        setContentView(view);
        registerReceiver(battery, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        hideBars();
        startAudio();
        running = true;
        thread = new Thread(this::loop, "emulation");
        thread.start();
    }

    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus)
            hideBars();
    }

    private void startAudio() {
        int rate = (int) Math.round(Core.sampleRate());
        int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        audio = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(Math.max(min, rate / 10 * 4) * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        audio.play();
    }

    // ---- the emulation loop ----------------------------------------------------------------
    private void loop() {
        double fps = Core.fps();
        long frameNs = (long) (1e9 / (fps > 0 ? fps : 59.73));
        short[] samples = new short[8192];
        long next = System.nanoTime();
        while (running) {
            if (paused) {
                try { Thread.sleep(16); } catch (InterruptedException e) { return; }
                next = System.nanoTime();
                continue;
            }
            boolean fast = fastHeld || fastToggled;
            Core.setButtons(view.touchMask() | padMask);
            Core.run(fast ? settings.fastSpeed() : 1);
            synchronized (view.frameLock) {
                Core.copyFrame(view.bitmap);
                view.frameW = Core.frameWidth();
                view.frameH = Core.frameHeight();
            }
            view.postInvalidate();
            float volume = settings.volume() / 100f;
            int n;
            while ((n = Core.readAudio(samples, samples.length / 2, volume)) > 0)
                audio.write(samples, 0, n * 2, AudioTrack.WRITE_NON_BLOCKING);
            next += frameNs;
            long wait = next - System.nanoTime();
            if (wait > 0) {
                try { Thread.sleep(wait / 1000000, (int) (wait % 1000000)); } catch (InterruptedException e) { return; }
            } else if (wait < -frameNs * 4) {
                next = System.nanoTime();   // fell behind: don't try to catch up
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        paused = true;
        if (audio != null)
            audio.pause();
        Core.saveBattery();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (audio != null)
            audio.play();
        paused = false;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        running = false;
        try { unregisterReceiver(battery); } catch (IllegalArgumentException ignored) {}
        if (thread != null) {
            try { thread.join(500); } catch (InterruptedException ignored) {}
            Core.unload();
        }
        if (audio != null)
            audio.release();
    }

    // ---- touch-button callbacks ------------------------------------------------------------
    @Override
    public void onFastForward(boolean down) {
        if (settings.fastToggle()) {
            if (down)
                fastToggled = !fastToggled;
        } else {
            fastHeld = down;
        }
    }

    @Override
    public void onMenu() {
        showMenu();
    }

    @Override
    public void onEditDone() {
        paused = false;
    }

    @Override
    public void onBackPressed() {
        showMenu();
    }

    // ---- controllers -----------------------------------------------------------------------
    private static int keyMask(int code) {
        switch (code) {
        case KeyEvent.KEYCODE_BUTTON_A: return Core.A;
        case KeyEvent.KEYCODE_BUTTON_B: return Core.B;
        case KeyEvent.KEYCODE_BUTTON_X: return Core.B;
        case KeyEvent.KEYCODE_BUTTON_Y: return Core.A;
        case KeyEvent.KEYCODE_BUTTON_L1: return Core.L;
        case KeyEvent.KEYCODE_BUTTON_R1: return Core.R;
        case KeyEvent.KEYCODE_BUTTON_START: return Core.START;
        case KeyEvent.KEYCODE_BUTTON_SELECT: return Core.SELECT;
        case KeyEvent.KEYCODE_DPAD_UP: return Core.UP;
        case KeyEvent.KEYCODE_DPAD_DOWN: return Core.DOWN;
        case KeyEvent.KEYCODE_DPAD_LEFT: return Core.LEFT;
        case KeyEvent.KEYCODE_DPAD_RIGHT: return Core.RIGHT;
        default: return 0;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean pad = (e.getSource() & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK | InputDevice.SOURCE_DPAD)) != 0;
        if (code == KeyEvent.KEYCODE_BUTTON_R2) {
            fastHeld = down;
            return true;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_MODE || code == KeyEvent.KEYCODE_BUTTON_L2) {
            if (down && e.getRepeatCount() == 0)
                showMenu();
            return true;
        }
        int m = keyMask(code);
        if (m != 0 && (pad || code >= KeyEvent.KEYCODE_BUTTON_A)) {
            padMask = down ? padMask | m : padMask & ~m;
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) == 0)
            return super.onGenericMotionEvent(e);
        float x = e.getAxisValue(MotionEvent.AXIS_HAT_X), y = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
        if (Math.abs(x) < 0.5f && Math.abs(y) < 0.5f) {
            x = e.getAxisValue(MotionEvent.AXIS_X);
            y = e.getAxisValue(MotionEvent.AXIS_Y);
        }
        int m = 0;
        if (x < -0.5f) m |= Core.LEFT;
        if (x > 0.5f) m |= Core.RIGHT;
        if (y < -0.5f) m |= Core.UP;
        if (y > 0.5f) m |= Core.DOWN;
        int dirs = Core.UP | Core.DOWN | Core.LEFT | Core.RIGHT;
        padMask = (padMask & ~(axisMask & dirs)) | m;
        axisMask = m;
        fastHeld = e.getAxisValue(MotionEvent.AXIS_RTRIGGER) > 0.5f || e.getAxisValue(MotionEvent.AXIS_GAS) > 0.5f;
        return true;
    }

    // ---- the menu --------------------------------------------------------------------------
    private void showMenu() {
        paused = true;
        boolean quest = Settings.isQuest();
        String[] items = quest
                ? new String[] { "Resume", "Save state", "Load state", "Settings", "Edit buttons", "Reset game", "Quit to games", "Check for updates", "Play in VR" }
                : new String[] { "Resume", "Save state", "Load state", "Settings", "Edit buttons", "Reset game", "Quit to games", "Check for updates" };
        new AlertDialog.Builder(this)
                .setTitle(rom.getName().replaceFirst("\\.[^.]+$", ""))
                .setItems(items, (d, which) -> {
                    switch (which) {
                    case 1: slots(true); return;
                    case 2: slots(false); return;
                    case 3: settingsDialog(); return;
                    case 4: view.setEditing(true); return;   // resumes on Done
                    case 5: Core.reset(); break;
                    case 6: finish(); return;
                    case 7: Updater.check(this, true); break;
                    case 8: toVr(); return;
                    }
                    paused = false;
                })
                .setOnCancelListener(d -> paused = false)
                .show();
    }

    /** To full VR mode: the game handed over as a save state (VrActivity loads it). */
    private void toVr() {
        running = false;
        try { thread.join(500); } catch (InterruptedException ignored) {}
        Core.saveState(VrActivity.handoff(this).getAbsolutePath());
        Core.unload();
        thread = null;
        Intent i = new Intent(this, VrActivity.class);
        i.putExtra("rom", rom.getAbsolutePath());
        startActivity(i);
        finish();
    }

    private File slotFile(int slot) {
        return new File(stateDir, rom.getName().replaceFirst("\\.[^.]+$", "") + ".ss" + slot);
    }

    private void slots(boolean save) {
        String[] labels = new String[SLOTS];
        DateFormat df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
        for (int i = 0; i < SLOTS; i++) {
            File f = slotFile(i + 1);
            labels[i] = "Slot " + (i + 1) + (f.exists() ? "   " + df.format(new Date(f.lastModified())) : "   (empty)");
        }
        new AlertDialog.Builder(this)
                .setTitle(save ? "Save state" : "Load state")
                .setItems(labels, (d, which) -> {
                    File f = slotFile(which + 1);
                    boolean ok = save ? Core.saveState(f.getAbsolutePath()) : f.exists() && Core.loadState(f.getAbsolutePath());
                    Toast.makeText(this, ok ? (save ? "Saved to slot " : "Loaded slot ") + (which + 1)
                            : (save ? "Couldn't save" : "Nothing in that slot"), Toast.LENGTH_SHORT).show();
                    paused = false;
                })
                .setOnCancelListener(d -> paused = false)
                .show();
    }

    private void settingsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        slider(box, "Volume", 0, 100, settings.volume(), "%", settings::volume);
        slider(box, "Fast-forward speed", 2, 8, settings.fastSpeed(), "x", settings::fastSpeed);
        slider(box, "Touch button opacity", 10, 100, settings.opacity(), "%", v -> { settings.opacity(v); view.postInvalidate(); });
        check(box, "Fast-forward button toggles (tap on, tap off)", settings.fastToggle(), settings::fastToggle);
        check(box, "Smooth picture (off: sharp pixels)", settings.smooth(), settings::smooth);
        check(box, "Vibrate on button press", settings.vibrate(), settings::vibrate);
        check(box, "Show battery", settings.showBattery(), v -> { settings.showBattery(v); view.postInvalidate(); });
        check(box, "Show touch buttons", settings.showTouch(), v -> { settings.showTouch(v); view.postInvalidate(); });

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("Settings")
                .setView(box)
                .setPositiveButton("Done", (d, w) -> paused = false)
                .setOnCancelListener(d -> paused = false);
        if (Settings.isQuest())
            b.setNeutralButton("VR controls", (d, w) -> vrControls());
        b.show();
    }

    // ---- VR controls (VrControls): each game button picks a Touch controller input ------------
    private void vrControls() {
        VrControls c = new VrControls(this);
        int n = VrControls.FUNCTIONS.length;
        String[] rows = new String[n + 2];
        rows[0] = "D-pad:   " + VrControls.DPADS[c.dpad()];
        for (int f = 0; f < n; f++)
            rows[f + 1] = VrControls.FUNCTIONS[f] + ":   " + c.describe(f);
        rows[n + 1] = "Reset to defaults";
        new AlertDialog.Builder(this)
                .setTitle("VR controls")
                .setItems(rows, (d, which) -> {
                    if (which == 0) pickDpad(c);
                    else if (which == n + 1) { c.reset(); toast("VR controls reset"); vrControls(); }
                    else pickInput(c, which - 1);
                })
                .setPositiveButton("Done", (d, w) -> paused = false)
                .setOnCancelListener(d -> paused = false)
                .show();
    }

    private void pickDpad(VrControls c) {
        new AlertDialog.Builder(this)
                .setTitle("D-pad")
                .setSingleChoiceItems(VrControls.DPADS, c.dpad(), (d, which) -> { c.dpad(which); d.dismiss(); vrControls(); })
                .setOnCancelListener(d -> vrControls())
                .show();
    }

    private void pickInput(VrControls c, int f) {
        boolean fast = f == VrControls.FAST, exit = f == VrControls.EXIT;
        // fast-forward can also be "either grip"; going back to the window can't be nothing
        int extra = fast ? 1 : 0, none = exit ? 0 : 1;
        String[] items = new String[extra + VrControls.INPUTS.length + none];
        if (fast) items[0] = "Either grip";
        for (int i = 0; i < VrControls.INPUTS.length; i++)
            items[extra + i] = VrControls.INPUTS[i] + users(c, f, i);
        if (none == 1) items[items.length - 1] = "Nothing";
        int cur = c.input(f);
        int checked = fast && c.bothGrips() ? 0 : cur == VrControls.NONE ? items.length - 1 : extra + cur;
        new AlertDialog.Builder(this)
                .setTitle(VrControls.FUNCTIONS[f])
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    if (fast) c.bothGrips(which == 0);
                    if (!(fast && which == 0))
                        c.input(f, which == items.length - 1 && none == 1 ? VrControls.NONE : which - extra);
                    d.dismiss();
                    vrControls();
                })
                .setOnCancelListener(d -> vrControls())
                .show();
    }

    /** "  (now: Start)" when another function already uses this input. */
    private static String users(VrControls c, int f, int input) {
        StringBuilder s = new StringBuilder();
        for (int g = 0; g < VrControls.FUNCTIONS.length; g++)
            if (g != f && c.input(g) == input && !(g == VrControls.FAST && c.bothGrips()))
                s.append(s.length() == 0 ? "   (now: " : ", ").append(VrControls.FUNCTIONS[g]);
        return s.length() == 0 ? "" : s.append(")").toString();
    }

    interface IntSetter { void set(int v); }
    interface BoolSetter { void set(boolean v); }

    private void slider(LinearLayout box, String name, int min, int max, int value, String unit, IntSetter set) {
        TextView label = new TextView(this);
        label.setText(name + ": " + value + unit);
        box.addView(label);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(value - min);
        bar.setOnSeekBarChangeListener(new SliderListener(label, name, min, unit, set));
        box.addView(bar);
    }

    /** (a named class: d8 34.0 fails on this one as an anonymous class) */
    static final class SliderListener implements SeekBar.OnSeekBarChangeListener {
        private final TextView label;
        private final String name, unit;
        private final int min;
        private final IntSetter set;

        SliderListener(TextView label, String name, int min, String unit, IntSetter set) {
            this.label = label; this.name = name; this.min = min; this.unit = unit; this.set = set;
        }

        @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
            label.setText(name + ": " + (p + min) + unit);
            set.set(p + min);
        }
        @Override public void onStartTrackingTouch(SeekBar s) {}
        @Override public void onStopTrackingTouch(SeekBar s) {}
    }

    private void check(LinearLayout box, String name, boolean value, BoolSetter set) {
        CheckBox cb = new CheckBox(this);
        cb.setText(name);
        cb.setChecked(value);
        cb.setOnCheckedChangeListener((b, on) -> set.set(on));
        box.addView(cb);
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
