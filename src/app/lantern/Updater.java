package app.lantern;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.ProgressDialog;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Updates from the GitHub releases of RexTheLost/lantern: the latest release's tag ("v0.3")
 * against this version; a newer one's .apk is downloaded and handed to the package installer
 * (Android asks the player to confirm; UpdateReceiver shows that screen).
 */
final class Updater {
    static final String RELEASES = "https://api.github.com/repos/RexTheLost/lantern/releases/latest";
    private static boolean checkedThisRun;

    /** Check in the background; manual: also say when there's nothing new or it failed. */
    static void check(Activity a, boolean manual) {
        if (!manual) {
            if (checkedThisRun)
                return;
            checkedThisRun = true;
        }
        new Thread(() -> {
            try {
                JSONObject rel = new JSONObject(get(RELEASES));
                String tag = rel.getString("tag_name").replaceFirst("^v", "");
                String apk = null;
                JSONArray assets = rel.getJSONArray("assets");
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject as = assets.getJSONObject(i);
                    if (as.getString("name").endsWith(".apk"))
                        apk = as.getString("browser_download_url");
                }
                String mine = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
                String notes = rel.optString("body", "");
                if (apk != null && newer(tag, mine)) {
                    String url = apk;
                    a.runOnUiThread(() -> offer(a, tag, notes, url));
                } else if (manual) {
                    a.runOnUiThread(() -> Toast.makeText(a, "Lantern " + mine + " is the latest version.",
                            Toast.LENGTH_SHORT).show());
                }
            } catch (Exception e) {
                if (manual)
                    a.runOnUiThread(() -> Toast.makeText(a, "Couldn't check for updates: " + e.getMessage(),
                            Toast.LENGTH_LONG).show());
            }
        }, "update-check").start();
    }

    /** "0.10" > "0.9": compared number by number */
    static boolean newer(String theirs, String mine) {
        String[] t = theirs.split("\\."), m = mine.split("\\.");
        for (int i = 0; i < Math.max(t.length, m.length); i++) {
            int a = i < t.length ? num(t[i]) : 0, b = i < m.length ? num(m[i]) : 0;
            if (a != b)
                return a > b;
        }
        return false;
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9]", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "Lantern");
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0)
                out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static void offer(Activity a, String version, String notes, String url) {
        if (a.isFinishing())
            return;
        new AlertDialog.Builder(a)
                .setTitle("Lantern " + version + " is out")
                .setMessage(notes.isEmpty() ? "Download and install it now?" : notes)
                .setPositiveButton("Update", (d, w) -> download(a, url))
                .setNegativeButton("Later", null)
                .show();
    }

    @SuppressWarnings("deprecation")
    private static void download(Activity a, String url) {
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(a)
                    .setTitle("Allow updates")
                    .setMessage("Android needs your OK for Lantern to install its updates. Turn on "
                            + "\"Allow from this source\", come back, and tap Update again.")
                    .setPositiveButton("Open settings", (d, w) -> a.startActivity(new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName()))))
                    .setNegativeButton("Cancel", null)
                    .show();
            checkedThisRun = false;
            return;
        }
        ProgressDialog progress = new ProgressDialog(a);
        progress.setMessage("Downloading the update…");
        progress.setCancelable(false);
        progress.show();
        new Thread(() -> {
            File apk = new File(a.getCacheDir(), "update.apk");
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "Lantern");
                try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(apk)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0)
                        out.write(buf, 0, n);
                }
                install(a, apk);
                a.runOnUiThread(progress::dismiss);
            } catch (Exception e) {
                a.runOnUiThread(() -> {
                    progress.dismiss();
                    Toast.makeText(a, "The update didn't download: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }, "update-download").start();
    }

    private static void install(Activity a, File apk) throws Exception {
        PackageInstaller pi = a.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(a.getPackageName());
        int id = pi.createSession(params);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = s.openWrite("lantern.apk", 0, apk.length())) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0)
                    out.write(buf, 0, n);
                s.fsync(out);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent done = PendingIntent.getBroadcast(a, id, new Intent(a, UpdateReceiver.class), flags);
            s.commit(done.getIntentSender());
        }
    }

    private Updater() {}
}
