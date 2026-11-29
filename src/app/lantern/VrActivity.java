package app.lantern;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

import java.io.File;

/**
 * Full VR mode on Meta Quest (native/vr.c): the game on a floating screen, played with the
 * Touch controllers. The game comes over from window mode as a hand-off save state and goes
 * back the same way (the left controller's menu button).
 */
public class VrActivity extends Activity {
    static native boolean vrInit(Activity activity);
    static native int vrFrame();
    static native void vrShutdown();

    private static final int VR_FAST = 1 << 16, VR_EXIT = 1 << 17;

    private File rom, sav;
    private Settings settings;
    private AudioTrack audio;
    private Thread thread;
    private volatile boolean running;

    static File handoff(Activity a) {
        return new File(a.getCacheDir(), "handoff.state");
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        View black = new View(this);
        black.setBackgroundColor(Color.BLACK);
        setContentView(black);
        settings = new Settings(this);
        rom = new File(getIntent().getStringExtra("rom"));
        String base = rom.getName().replaceFirst("\\.[^.]+$", "");
        sav = new File(new File(getFilesDir(), "saves"), base + ".sav");
        if (!Core.load(rom.getAbsolutePath(), sav.getAbsolutePath(), getFilesDir().getAbsolutePath())) {
            back("Lantern couldn't start the game in VR.");
            return;
        }
        File h = handoff(this);
        if (h.exists())
            Core.loadState(h.getAbsolutePath());
        if (!vrInit(this)) {
            back("VR isn't available on this device.");
            return;
        }
        int rate = (int) Math.round(Core.sampleRate());
        int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        audio = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(Math.max(min, rate / 10 * 4) * 2)
                .build();
        audio.play();
        running = true;
        thread = new Thread(this::loop, "vr");
        thread.start();
    }

    private void loop() {
        double fps = Core.fps() > 0 ? Core.fps() : 59.73;
        short[] samples = new short[8192];
        long start = System.nanoTime(), done = 0;
        boolean exitHeld = false;
        while (running) {
            int r = vrFrame();          // waits for the headset's next frame
            if (r < 0) {
                runOnUiThread(this::finish);
                return;
            }
            if ((r & VR_EXIT) != 0) {
                exitHeld = true;
            } else if (exitHeld) {      // released: back to window mode
                runOnUiThread(() -> back(null));
                return;
            }
            Core.setButtons(r & 0xffff);
            // the game's frames that are due by now (the headset runs at 72-120 Hz)
            long due = (long) ((System.nanoTime() - start) / 1e9 * fps);
            int frames = (int) Math.min(4, Math.max(0, due - done));
            if (due - done > 8) done = due;   // fell behind: skip ahead
            if (frames > 0) {
                Core.run((r & VR_FAST) != 0 ? frames * settings.fastSpeed() : frames);
                done += frames;
            }
            float volume = settings.volume() / 100f;
            int n;
            while ((n = Core.readAudio(samples, samples.length / 2, volume)) > 0)
                audio.write(samples, 0, n * 2, AudioTrack.WRITE_NON_BLOCKING);
        }
    }

    /** Back to window mode (the game handed over as a save state), with a message if it failed. */
    private void back(String message) {
        if (message != null)
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        stop();
        if (message == null)
            Core.saveState(handoff(this).getAbsolutePath());
        else
            handoff(this).delete();
        Core.unload();
        Intent i = new Intent(this, GameActivity.class);
        i.putExtra("rom", rom.getAbsolutePath());
        i.putExtra("handoff", message == null);
        startActivity(i);
        finish();
    }

    private void stop() {
        running = false;
        if (thread != null) {
            try { thread.join(500); } catch (InterruptedException ignored) {}
            thread = null;
            vrShutdown();
        }
        if (audio != null) {
            audio.release();
            audio = null;
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        Core.saveBattery();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (running) {
            stop();
            Core.unload();
        }
    }
}
