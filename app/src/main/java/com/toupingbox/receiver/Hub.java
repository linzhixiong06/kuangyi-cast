package com.toupingbox.receiver;

import android.content.*;
import android.media.AudioManager;
import android.os.*;
import com.toupingbox.receiver.core.Renderer;

/** 播放状态中心：网络线程发来的命令在这里转到主线程，再交给播放界面。 */
final class Hub implements Renderer {
    static final class Item {
        final String uri, title, mime, metadata;
        Item(String u, String t, String m, String d) { uri = u; title = t; mime = m; metadata = d; }
    }

    private static Hub instance;
    static void init(Context c) { if (instance == null) instance = new Hub(c.getApplicationContext()); }
    static Hub get() { return instance; }

    private final Context ctx;
    private final AudioManager audio;
    final Handler main = new Handler(Looper.getMainLooper());
    private PlayerActivity screen;
    volatile Item item = new Item("", "", "", "");
    volatile boolean wantPlay;
    volatile long pendingSeek = -1;
    private volatile String state = NO_MEDIA, error = "";
    private volatile long pos, posAt, dur;
    private volatile int volBeforeMute = -1;

    private Hub(Context c) {
        ctx = c;
        audio = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
    }

    // ---------- 命令 ----------

    @Override public void setUri(String uri, String title, String mime, String metadata) {
        item = new Item(uri, title, mime, metadata);
        pos = dur = 0;
        pendingSeek = -1;
        wantPlay = false;
        error = "";
        state = STOPPED;
        main.post(new Runnable() { public void run() { if (screen != null && !wantPlay) screen.halt(); } });
    }

    @Override public void play() {
        boolean loading = state.equals(TRANSITIONING);
        if (item.uri.isEmpty() || (wantPlay && (loading || state.equals(PLAYING)))) return;
        final boolean resume = loading || state.equals(PAUSED) || state.equals(PLAYING);
        wantPlay = true;
        error = "";
        state = resume && !loading ? PLAYING : TRANSITIONING;
        posAt = SystemClock.elapsedRealtime();
        main.post(new Runnable() { public void run() {
            Intent i = new Intent(ctx, PlayerActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // 别的 App 给的本地文件：把读取权限一起转交给播放界面
            boolean content = item.uri.startsWith("content:");
            if (content) i.setData(android.net.Uri.parse(item.uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (screen != null) {
                if (resume) { screen.resumePlay(); return; }
                if (content) try { ctx.startActivity(i); } catch (Exception ignored) { }
                screen.load(item);
                return;
            }
            try { ctx.startActivity(i); } catch (Exception e) { fail("无法打开播放界面"); return; }
            final Item asked = item;
            main.postDelayed(new Runnable() { public void run() {
                if (screen == null && item == asked && state.equals(TRANSITIONING))
                    fail("系统拦截了自动弹出，请先在投影仪上打开“狂医投屏”");
            } }, 15000);
        } });
    }

    @Override public void pause() {
        if (!state.equals(PLAYING) && !state.equals(TRANSITIONING)) return;
        wantPlay = false;
        if (state.equals(PLAYING)) { pos = position(); state = PAUSED; }
        main.post(new Runnable() { public void run() { if (screen != null) screen.pausePlay(); } });
    }

    @Override public void stop() {
        wantPlay = false;
        pendingSeek = -1;
        if (!state.equals(NO_MEDIA)) state = STOPPED;
        pos = 0;
        main.post(new Runnable() { public void run() { if (screen != null && !wantPlay) screen.linger(); } });
    }

    @Override public void seek(final long ms) {
        if (item.uri.isEmpty()) return;
        // 还没播放就快进：记下来，开始播放时从那里起播
        if (state.equals(STOPPED)) { pendingSeek = ms; return; }
        pos = ms;
        posAt = SystemClock.elapsedRealtime();
        pendingSeek = ms;
        main.post(new Runnable() { public void run() { if (screen != null) screen.applySeek(); } });
    }

    // ---------- 播放界面回报 ----------

    void attach(PlayerActivity a) { screen = a; if (state.equals(TRANSITIONING)) a.load(item); }

    /** byUser：用户按返回键或回桌面。命令触发的停止已改过状态，不能再改，否则会盖掉刚到的下一集。 */
    void detach(PlayerActivity a, boolean byUser) {
        if (screen != a) return;
        screen = null;
        if (!byUser) return;
        wantPlay = false;
        pos = 0;
        if (!state.equals(NO_MEDIA)) state = STOPPED;
    }

    void report(String s, long p, long d) {
        if (pendingSeek < 0) { pos = p; posAt = SystemClock.elapsedRealtime(); }
        dur = Math.max(0, d);
        state = s;
    }

    void fail(String msg) { error = msg; wantPlay = false; state = STOPPED; pos = 0; }

    boolean onScreen() { return screen != null; }

    // ---------- 查询 ----------

    @Override public String state() { return state; }
    @Override public String uri() { return item.uri; }
    @Override public String title() { return item.title; }
    @Override public String metadata() { return item.metadata; }
    @Override public String error() { return error; }
    @Override public long duration() { return dur; }

    @Override public long position() {
        long p = pos;
        if (state.equals(PLAYING)) p += Math.min(1500, SystemClock.elapsedRealtime() - posAt);
        return dur > 0 ? Math.min(p, dur) : p;
    }

    @Override public int volume() {
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        return max == 0 ? 0 : Math.round(audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max);
    }

    @Override public void setVolume(int v) {
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max / 100f), AudioManager.FLAG_SHOW_UI); } catch (SecurityException ignored) { }
        if (v > 0) volBeforeMute = -1;
    }

    @Override public boolean muted() { return volBeforeMute >= 0; }

    @Override public synchronized void setMuted(boolean m) {
        if (m && volBeforeMute < 0) { int v = volume(); setVolume(0); volBeforeMute = v; }
        else if (!m && volBeforeMute >= 0) { int v = volBeforeMute; volBeforeMute = -1; setVolume(v); }
    }
}
