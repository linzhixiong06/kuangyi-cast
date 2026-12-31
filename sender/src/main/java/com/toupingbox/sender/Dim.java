package com.toupingbox.sender;

import android.content.*;
import android.provider.Settings;

/** 投影时把手机屏幕调到最暗。原来的亮度存下来，就算 App 被杀，下次打开也会恢复。 */
final class Dim {
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("s", 0); }
    static boolean wanted(Context c) { return prefs(c).getBoolean("dim", false) && Settings.System.canWrite(c); }

    static synchronized void on(Context c) {
        if (!wanted(c) || prefs(c).contains("bright")) return;
        ContentResolver r = c.getContentResolver();
        try {
            int b = Settings.System.getInt(r, Settings.System.SCREEN_BRIGHTNESS, 120), m = Settings.System.getInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
            prefs(c).edit().putInt("bright", b).putInt("mode", m).commit();
            Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
            Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, 1);
        } catch (Exception ignored) { }
    }

    static synchronized void off(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.contains("bright") || !Settings.System.canWrite(c)) return;
        ContentResolver r = c.getContentResolver();
        try {
            Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, p.getInt("bright", 120));
            Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, p.getInt("mode", 0));
            p.edit().remove("bright").remove("mode").commit();
        } catch (Exception ignored) { }
    }
}
