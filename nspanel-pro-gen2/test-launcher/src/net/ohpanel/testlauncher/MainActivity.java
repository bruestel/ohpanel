package net.ohpanel.testlauncher;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** A minimal app to try the panel's "launch app" setting. */
public class MainActivity extends Activity implements SensorEventListener {
    private static final String EWELINK = "com.eWeLinkControlPanel";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss", Locale.GERMANY);
    private final SimpleDateFormat date = new SimpleDateFormat("EEEE, d. MMMM", Locale.GERMANY);

    private TextView clock, day, proximity, info;
    private SensorManager sensors;
    private Sensor prox;
    private int nearCount;
    private long startedAt;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            Date now = new Date();
            clock.setText(time.format(now));
            day.setText(date.format(now));
            handler.postDelayed(this, 1000 - (System.currentTimeMillis() % 1000));
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        startedAt = System.currentTimeMillis();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.rgb(16, 32, 48));
        root.setPadding(24, 24, 24, 24);

        TextView title = text("Test Launcher", 18, Color.rgb(120, 200, 255));
        clock = text("--:--:--", 44, Color.WHITE);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        day = text("", 20, Color.LTGRAY);
        proximity = text("Annäherung: –", 18, Color.LTGRAY);
        info = text("", 14, Color.GRAY);

        Button back = new Button(this);
        back.setText("eWeLink öffnen");
        back.setOnClickListener(v -> {
            Intent i = getPackageManager().getLaunchIntentForPackage(EWELINK);
            if (i != null) startActivity(i);
        });

        root.addView(title);
        root.addView(clock);
        root.addView(day);
        root.addView(space());
        root.addView(proximity);
        root.addView(info);
        Button adb = new Button(this);
        adb.setText("ADB WLAN einschalten");
        adb.setOnClickListener(v -> enableWirelessDebugging());

        Button tcp = new Button(this);
        tcp.setText("ADB 5555 (root)");
        tcp.setOnClickListener(v -> enableAdbTcp());

        // Restart as the panel app does (SmatekManager.reboot -> status bar
        // -> PowerManager: shutdown broadcasts, clean unmount), never with a
        // bare `reboot`: twice a restart ended in a boot loop and a restore.
        Button reboot = new Button(this);
        reboot.setText("Neustart");
        reboot.setOnClickListener(v -> runRoot("Neustart", "svc power reboot"));

        root.addView(space());
        root.addView(row(adb, tcp));
        root.addView(row(reboot, back));
        setContentView(root);

        sensors = getSystemService(SensorManager.class);
        prox = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY);
    }

    private String adbState() {
        return Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", 0) == 1
                ? "ADB WLAN: an" : "ADB WLAN: aus";
    }

    /** Switches wireless debugging on (a random port, announced over mDNS),
     *  only when asked: setting it by itself at every start ended in a boot
     *  loop once. Needs WRITE_SECURE_SETTINGS, granted once over adb. */
    private void enableWirelessDebugging() {
        try {
            Settings.Global.putInt(getContentResolver(), "adb_wifi_enabled", 1);
        } catch (SecurityException e) {
            info.setText("ADB WLAN: keine Berechtigung");
            return;
        }
        info.setText(adbState());
    }

    /** ADB on port 5555 as the eWeLink app's RootManager does it ("rooted"),
     *  without its `killall sshd`. Needs root; whether this app may run su is
     *  what the button finds out. Only on a tap, never at start. */
    private void enableAdbTcp() {
        info.setText("ADB 5555: …");
        new Thread(() -> {
            String result;
            try {
                Process p = new ProcessBuilder("su", "0", "sh", "-c",
                        "setprop service.adb.tcp.port 5555; "
                        + "settings put global adb_enabled 1; "
                        + "stop adbd; start adbd; "
                        + "getprop service.adb.tcp.port")
                        .redirectErrorStream(true).start();
                StringBuilder out = new StringBuilder();
                try (java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) out.append(line).append(' ');
                }
                int code = p.waitFor();
                result = "ADB 5555: exit " + code + " " + out.toString().trim();
            } catch (Exception e) {
                result = "ADB 5555: " + e.getClass().getSimpleName() + " " + e.getMessage();
            }
            final String text = result;
            handler.post(() -> info.setText(text));
        }).start();
    }

    @Override protected void onResume() {
        super.onResume();
        hideBars();
        handler.post(tick);
        if (prox != null) sensors.registerListener(this, prox, SensorManager.SENSOR_DELAY_NORMAL);
        else proximity.setText("Annäherung: kein Sensor");
        info.setText("gestartet " + time.format(new Date(startedAt)) + " · " + adbState());
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
        if (prox != null) sensors.unregisterListener(this);
        super.onPause();
    }

    @Override public void onSensorChanged(SensorEvent e) {
        boolean near = e.values[0] < prox.getMaximumRange();
        if (near) nearCount++;
        proximity.setText("Annäherung: " + (near ? "nah" : "fern")
                + "  (" + e.values[0] + " / " + prox.getMaximumRange() + ", " + nearCount + "× nah)");
    }

    @Override public void onAccuracyChanged(Sensor s, int accuracy) { }

    private void hideBars() {
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    /** Runs a command as root (AOSP su: `su 0 sh -c`), shows the result. */
    private void runRoot(String label, String command) {
        info.setText(label + ": …");
        new Thread(() -> {
            String result;
            try {
                Process p = new ProcessBuilder("su", "0", "sh", "-c", command)
                        .redirectErrorStream(true).start();
                StringBuilder out = new StringBuilder();
                try (java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) out.append(line).append(' ');
                }
                result = label + ": exit " + p.waitFor() + " " + out.toString().trim();
            } catch (Exception e) {
                result = label + ": " + e.getClass().getSimpleName() + " " + e.getMessage();
            }
            final String text = result;
            handler.post(() -> info.setText(text));
        }).start();
    }

    private LinearLayout row(View a, View b) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        r.addView(a, lp);
        r.addView(b, new LinearLayout.LayoutParams(lp));
        return r;
    }

    private View space() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, 32));
        return v;
    }
}
