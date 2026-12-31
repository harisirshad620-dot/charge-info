package com.example.chargeinfo;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.WindowManager;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

public class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView text;

    // Current charging session
    private boolean wasPlugged = false;
    private long startTime, duration;
    private int startLevel, endLevel;
    private double startMah = -1, endMah = -1;
    private double avgMa = -1; // smoothed current for the time estimate

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            update();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        text = new TextView(this);
        text.setTextSize(18);
        text.setTextColor(Color.WHITE);
        text.setPadding(48, 96, 48, 48);
        text.setLineSpacing(0, 1.3f);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(16, 20, 28));
        scroll.addView(text);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
    }

    private void update() {
        Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return;
        BatteryManager bm = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);

        int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / scale;
        int plugged = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        int status = b.getIntExtra(BatteryManager.EXTRA_STATUS, 0);
        int health = b.getIntExtra(BatteryManager.EXTRA_HEALTH, 0);
        double temp = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0;
        String tech = b.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY);

        // Most phones report millivolts, a few report volts
        double volts = b.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
        if (volts > 100) volts /= 1000.0;

        // Should be microamps, but some phones report milliamps
        int rawCurrent = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
        double ma = -1;
        if (rawCurrent != Integer.MIN_VALUE && rawCurrent != 0) {
            ma = Math.abs((double) rawCurrent);
            if (ma >= 10000) ma /= 1000.0;
        }

        // Charge now stored in the battery
        int rawCounter = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        double mah = -1;
        if (rawCounter > 0) {
            mah = rawCounter;
            if (mah >= 20000) mah /= 1000.0;
        }

        boolean isPlugged = plugged != 0;
        long now = SystemClock.elapsedRealtime();
        if (isPlugged) {
            if (!wasPlugged) {
                startTime = now;
                startLevel = level;
                startMah = mah;
            }
            duration = now - startTime;
            endLevel = level;
            endMah = mah;
        }
        wasPlugged = isPlugged;

        StringBuilder s = new StringBuilder();
        s.append(isPlugged ? "\u26A1 CONNECTED\n\n" : "NOT CONNECTED\n\n");
        s.append("Battery: ").append(level).append("%\n");
        s.append("Status: ").append(statusName(status)).append("\n");
        s.append("Source: ").append(sourceName(plugged)).append("\n");

        boolean charging = isPlugged && status == BatteryManager.BATTERY_STATUS_CHARGING;
        if (charging && ma >= 0) {
            avgMa = avgMa < 0 ? ma : avgMa * 0.9 + ma * 0.1;
        } else {
            avgMa = -1;
        }
        if (status == BatteryManager.BATTERY_STATUS_FULL || level >= 100) {
            s.append("Time to full: Full\n");
        } else if (charging) {
            long left = Build.VERSION.SDK_INT >= 28 ? bm.computeChargeTimeRemaining() : -1;
            if (left <= 0) left = estimate(level, mah, avgMa);
            s.append("Time to full: ")
                    .append(left > 0 ? "about " + time(left) : "calculating...").append("\n");
        }
        s.append("\n");

        s.append(String.format(Locale.US, "Voltage: %.2f V\n", volts));
        if (ma >= 0) {
            s.append(String.format(Locale.US, "Battery current: %.0f mA\n", ma));
            s.append(String.format(Locale.US, "Battery power: %.2f W\n", volts * ma / 1000.0));
        } else {
            s.append("Current: not supported on this phone\n");
        }
        s.append(String.format(Locale.US, "Temperature: %.1f \u00B0C\n", temp));
        s.append("Health: ").append(healthName(health)).append("\n");
        s.append("Type: ").append(tech == null ? "Unknown" : tech).append("\n\n");

        if (mah >= 0) {
            s.append(String.format(Locale.US, "Charge in battery: %.0f mAh\n", mah));
            if (level >= 20) {
                s.append(String.format(Locale.US, "Estimated full capacity: %.0f mAh\n",
                        mah * 100 / level));
            }
        } else {
            s.append("mAh: not supported on this phone\n");
        }

        if (startTime > 0) {
            s.append(isPlugged ? "\nTHIS SESSION\n" : "\nLAST SESSION\n");
            s.append("Time charging: ").append(time(duration)).append("\n");
            s.append("Level: ").append(startLevel).append("% \u2192 ")
                    .append(endLevel).append("%\n");
            if (startMah >= 0 && endMah >= 0) {
                s.append(String.format(Locale.US, "Added: %.0f mAh\n", endMah - startMah));
            }
        }

        text.setText(s.toString());
    }

    // Charging slows down near the end, so count the part above 80% twice
    private static long estimate(int level, double mah, double ma) {
        if (level <= 0 || mah <= 0 || ma < 50) return -1;
        double full = mah * 100 / level;
        double fast = full * Math.max(0, 80 - level) / 100;
        double slow = full * (100 - Math.max(80, level)) / 100;
        return (long) ((fast + slow * 2) / ma * 3600000);
    }

    private static String time(long ms) {
        long sec = ms / 1000;
        return String.format(Locale.US, "%dh %02dm %02ds", sec / 3600, sec / 60 % 60, sec % 60);
    }

    private static String sourceName(int p) {
        if (p == BatteryManager.BATTERY_PLUGGED_AC) return "AC (wall charger or power bank)";
        if (p == BatteryManager.BATTERY_PLUGGED_USB) return "USB (computer or power bank)";
        if (p == BatteryManager.BATTERY_PLUGGED_WIRELESS) return "Wireless";
        return p == 0 ? "Battery only" : "Other";
    }

    private static String statusName(int s) {
        switch (s) {
            case BatteryManager.BATTERY_STATUS_CHARGING: return "Charging";
            case BatteryManager.BATTERY_STATUS_DISCHARGING: return "Discharging";
            case BatteryManager.BATTERY_STATUS_FULL: return "Full";
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING: return "Not charging";
            default: return "Unknown";
        }
    }

    private static String healthName(int h) {
        switch (h) {
            case BatteryManager.BATTERY_HEALTH_GOOD: return "Good";
            case BatteryManager.BATTERY_HEALTH_OVERHEAT: return "Overheating";
            case BatteryManager.BATTERY_HEALTH_DEAD: return "Dead";
            case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE: return "Over voltage";
            case BatteryManager.BATTERY_HEALTH_COLD: return "Cold";
            default: return "Unknown";
        }
    }
}
