package app.lantern;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

/** The game library: the ROMs copied into the app, "Add game" to copy one in. */
public class MainActivity extends Activity {
    private static final int PICK_ROM = 1;
    private LinearLayout list;

    static File romDir(Activity a) {
        File d = new File(a.getFilesDir(), "roms");
        d.mkdirs();
        return d;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Lantern");
        title.setTextColor(Theme.FG);
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Game Boy, Game Boy Color and Game Boy Advance games");
        sub.setTextColor(Theme.MUTED);
        sub.setPadding(0, 0, 0, dp(12));
        root.addView(sub);

        Button add = Theme.button(this, "Add game");
        add.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, PICK_ROM);
        });
        root.addView(add, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        root.addView(new android.view.View(this), new LinearLayout.LayoutParams(1, dp(8)));

        // updates (GitHub releases): a manual check, and whether to check on start
        Settings settings = new Settings(this);
        LinearLayout updates = new LinearLayout(this);
        updates.setGravity(Gravity.CENTER_VERTICAL);
        updates.setPadding(0, dp(4), 0, 0);
        Button check = Theme.button(this, "Check for updates");
        check.setOnClickListener(v -> Updater.check(this, true));
        root.addView(check, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        android.widget.CheckBox auto = new android.widget.CheckBox(this);
        auto.setText("Check when Lantern opens");
        auto.setTextColor(Theme.MUTED);
        auto.setChecked(settings.autoUpdate());
        auto.setOnCheckedChangeListener((b, on) -> settings.autoUpdate(on));
        updates.addView(auto);
        root.addView(updates);

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(12), 0, 0);
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        if (new Settings(this).autoUpdate())
            Updater.check(this, false);
    }

    private void refresh() {
        list.removeAllViews();
        File[] roms = romDir(this).listFiles();
        if (roms == null || roms.length == 0) {
            TextView empty = new TextView(this);
            empty.setText("No games yet. Tap Add game and pick a .gb, .gbc or .gba file.");
            empty.setTextColor(Theme.MUTED);
            empty.setPadding(0, dp(24), 0, 0);
            list.addView(empty);
            return;
        }
        Arrays.sort(roms);
        for (File rom : roms) {
            TextView row = new TextView(this);
            String name = rom.getName();
            row.setText(name.replaceFirst("\\.(gba|gbc|gb)$", ""));
            row.setTextColor(Theme.FG);
            row.setTextSize(18);
            row.setPadding(dp(14), dp(14), dp(14), dp(14));
            row.setBackgroundColor(Theme.CARD);
            row.setOnClickListener(v -> {
                Intent i = new Intent(this, GameActivity.class);
                i.putExtra("rom", rom.getAbsolutePath());
                startActivity(i);
            });
            row.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this)
                        .setTitle(name)
                        .setMessage("Remove this game from Lantern? Its saves stay.")
                        .setPositiveButton("Remove", (d, w) -> { rom.delete(); refresh(); })
                        .setNegativeButton("Cancel", null)
                        .show();
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            list.addView(row, lp);
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != PICK_ROM || result != RESULT_OK || data == null || data.getData() == null)
            return;
        Uri uri = data.getData();
        String name = displayName(uri);
        if (name == null || !name.toLowerCase().matches(".*\\.(gba|gbc|gb)$")) {
            Toast.makeText(this, "That isn't a .gb, .gbc or .gba file.", Toast.LENGTH_LONG).show();
            return;
        }
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(new File(romDir(this), name))) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0)
                out.write(buf, 0, n);
            Toast.makeText(this, "Added " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't copy the game: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        refresh();
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0)
                    return c.getString(i);
            }
        }
        return null;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
