package com.toupingbox.receiver;

import android.content.*;
import android.os.*;
import android.util.Log;
import java.io.*;

/** 当前的镜像会话。AirPlay 和安卓发送端共用同一个画面窗口，后来的顶掉先来的。 */
final class Mirror {
    interface Source { void stop(); void requestKeyframe(); boolean canAskKeyframe(); void onWeak(); String label(); String audioInfo(); }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Context ctx;
    private static Source source;
    private static MirrorDecoder decoder;
    static volatile MirrorActivity screen;
    static volatile int w, h;
    static volatile long startedAt;
    private static int weakTicks;

    static void init(Context c) { ctx = c.getApplicationContext(); }

    static boolean low(Context c) { return App.prefs(c).getBoolean("p720", !MirrorDecoder.can1080(c)); }
    static void setLow(boolean v) { App.prefs(ctx).edit().putBoolean("p720", v).apply(); }

    static synchronized MirrorDecoder begin(final Source s) {
        if (source != null && source != s) { Source old = source; end(old, false); old.stop(); }
        if (source == s && decoder != null) return decoder;
        source = s;
        weakTicks = 0;
        startedAt = SystemClock.elapsedRealtime();
        decoder = new MirrorDecoder(new MirrorDecoder.Listener() {
            public void onKeyframeNeeded() { s.requestKeyframe(); }
            public boolean canAskKeyframe() { return s.canAskKeyframe(); }
        });
        Hub.get().stop();
        main.post(new Runnable() { public void run() {
            MirrorActivity a = screen;
            if (a != null && !a.isFinishing()) { a.attach(); return; }
            try { ctx.startActivity(new Intent(ctx, MirrorActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (Exception e) { Log.w("Mirror", "start activity", e); }
        } });
        main.removeCallbacks(watch);
        main.postDelayed(watch, 5000);
        return decoder;
    }

    static void size(final int nw, final int nh) {
        if (nw <= 0 || nh <= 0) return;
        w = nw; h = nh;
        MirrorDecoder d = decoder;
        if (d != null) d.setSize(nw, nh);
        main.post(new Runnable() { public void run() { if (screen != null) screen.relayout(); } });
    }

    static synchronized void end(Source s, boolean closeScreen) {
        if (source != s) return;
        source = null;
        final MirrorDecoder d = decoder;
        decoder = null;
        if (d != null) d.release();
        main.removeCallbacks(watch);
        if (closeScreen) main.post(new Runnable() { public void run() { if (screen != null && source == null) screen.waitOrClose(); } });
    }

    static synchronized MirrorDecoder decoder() { return decoder; }
    static synchronized boolean active() { return source != null; }

    /** 用户按返回键：断开发送端。 */
    static void userStop() {
        final Source s;
        synchronized (Mirror.class) { s = source; }
        if (s == null) return;
        end(s, false);
        new Thread(new Runnable() { public void run() { s.stop(); } }).start();
    }

    /** 每 2 秒看一次：连续约 12 秒跟不上，就认定需要降到 720p。 */
    private static final Runnable watch = new Runnable() { public void run() {
        MirrorDecoder d; Source s;
        synchronized (Mirror.class) { d = decoder; s = source; }
        if (d == null) return;
        boolean weak = d.fps > 0 && (d.backlog > 8 || d.latencyMs > 350);
        weakTicks = weak ? weakTicks + 1 : Math.max(0, weakTicks - 1);
        if (weakTicks >= 6) { weakTicks = -30; s.onWeak(); }
        main.postDelayed(this, 2000);
    } };

    static void toast(final String t) { main.post(new Runnable() { public void run() { if (screen != null) screen.tip(t); } }); }

    static String info() {
        MirrorDecoder d; Source s;
        synchronized (Mirror.class) { d = decoder; s = source; }
        if (d == null || s == null) return "";
        long sec = (SystemClock.elapsedRealtime() - startedAt) / 1000;
        return s.label() + "  " + w + "×" + h + "  " + d.fps + " 帧/秒  " + d.kbps / 100 / 10f + " Mbps\n" + d.codecName + "  解码延迟 " + d.latencyMs
                + " 毫秒  积压 " + d.backlog + "  跳帧 " + d.dropped + "\n" + s.audioInfo() + "\n已镜像 " + sec / 60 + " 分 " + sec % 60 + " 秒" + temp();
    }

    /** 读芯片温度，读不到就不显示。 */
    static String temp() {
        int max = 0;
        File[] z = new File("/sys/class/thermal").listFiles();
        if (z != null) for (File f : z) if (f.getName().startsWith("thermal_zone"))
            try (BufferedReader r = new BufferedReader(new FileReader(new File(f, "temp")))) {
                int t = Integer.parseInt(r.readLine().trim());
                if (t > 1000) t /= 1000;
                if (t > max && t < 150) max = t;
            } catch (Exception ignored) { }
        return max == 0 ? "" : "  芯片 " + max + "℃";
    }
}
