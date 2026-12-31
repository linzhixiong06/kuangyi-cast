package com.toupingbox.receiver;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.net.nsd.*;
import android.os.*;
import android.util.Log;
import com.toupingbox.receiver.core.Net;
import io.github.jqssun.airplay.bridge.*;
import java.io.File;
import java.net.NetworkInterface;
import java.nio.*;
import java.security.SecureRandom;
import java.util.*;

/** AirPlay 屏幕镜像接收。协议部分是 UxPlay（C），这里负责启动、广播、转交画面和看门狗。 */
final class AirPlayServer implements RaopCallbackHandler, Mirror.Source {
    private static final String TAG = "AirPlay";
    private final Context ctx;
    private final Handler h;
    private final List<NsdManager.RegistrationListener> regs = new ArrayList<>();
    private volatile long handle;
    private volatile MirrorDecoder dec;
    private volatile long lastBeat;
    private volatile float volumeDb = 0;
    private volatile boolean mirroring, syncDone;
    private String nets = "";
    private int cushion;
    volatile String error = "";

    AirPlayServer(Context c) {
        ctx = c;
        HandlerThread t = new HandlerThread("airplay");
        t.start();
        h = new Handler(t.getLooper());
    }

    void start() { h.post(new Runnable() { public void run() { startNow(); } }); h.postDelayed(tick, 3000); }
    void restart() { h.post(new Runnable() { public void run() { stopNow(); startNow(); } }); }
    void shutdown() { h.post(new Runnable() { public void run() { h.removeCallbacksAndMessages(null); stopNow(); h.getLooper().quit(); } }); }

    // ---------- 服务启停（都在 airplay 线程） ----------

    private void startNow() {
        if (handle != 0) return;
        try {
            nets = Net.lan().values().toString();
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            NativeBridge.nativeSetDefaultStreamValues(num(am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)), num(am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)));
            long n = NativeBridge.nativeInit(this, mac(), CastService.name(ctx), new File(ctx.getFilesDir(), "airplay.pem").getAbsolutePath(), true, false);
            if (n == 0) throw new IllegalStateException("初始化失败");
            handle = n;
            audioConfig(0);
            NativeBridge.nativeSetH265Enabled(n, false);
            NativeBridge.nativeSetCodecs(n, false, true);
            NativeBridge.nativeSetHlsEnabled(n, false);
            NativeBridge.nativeSetFeature(n, NativeBridge.FT_MIRROR, true);
            NativeBridge.nativeSetFeature(n, NativeBridge.FT_AUDIO, true);
            applySize();
            int port = NativeBridge.nativeStart(n, 7000);
            for (int p = 7010; port <= 0 && p < 7015; p++) port = NativeBridge.nativeStart(n, p);
            if (port <= 0) throw new IllegalStateException("端口被占用");
            register(NativeBridge.nativeGetRaopServiceName(n), "_raop._tcp", port, NativeBridge.nativeGetRaopTxtRecords(n));
            register(NativeBridge.nativeGetServerName(n), "_airplay._tcp", port, NativeBridge.nativeGetAirplayTxtRecords(n));
            error = "";
            Log.i(TAG, "started on " + port);
        } catch (Throwable e) {
            Log.e(TAG, "start", e);
            error = String.valueOf(e.getMessage());
            stopNow();
        }
    }

    private void applySize() {
        long n = handle;
        if (n == 0) return;
        boolean low = Mirror.low(ctx);
        NativeBridge.nativeSetDisplaySize(n, low ? 1280 : 1920, low ? 720 : 1080, 60);
        NativeBridge.nativeSetPlist(n, "maxFPS", 30);   // 30 帧足够流畅，发热和丢帧都少得多
    }

    private void audioConfig(int cushionMs) {
        cushion = cushionMs;
        NativeBridge.nativeServerAudioConfigure(handle, cushionMs, 95, 0, true, true, true, false, false);
    }

    private void stopNow() {
        NsdManager m = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
        for (NsdManager.RegistrationListener r : regs) try { m.unregisterService(r); } catch (Exception ignored) { }
        regs.clear();
        long n = handle;
        handle = 0;
        if (n != 0) { NativeBridge.nativeStop(n); synchronized (dbg) { NativeBridge.nativeDestroy(n); } }
        finishSession();
    }

    private void finishSession() {
        mirroring = false;
        dec = null;
        Mirror.end(this, true);
    }

    private void register(String name, final String type, int port, Map<String, String> txt) {
        NsdServiceInfo i = new NsdServiceInfo();
        i.setServiceName(name);
        i.setServiceType(type);
        i.setPort(port);
        if (txt != null) for (Map.Entry<String, String> e : txt.entrySet()) i.setAttribute(e.getKey(), e.getValue());
        NsdManager.RegistrationListener l = new NsdManager.RegistrationListener() {
            public void onRegistrationFailed(NsdServiceInfo s, int c) { error = "广播失败 " + c; Log.e(TAG, type + " failed " + c); }
            public void onUnregistrationFailed(NsdServiceInfo s, int c) { }
            public void onServiceRegistered(NsdServiceInfo s) { Log.i(TAG, type + " registered " + s.getServiceName()); }
            public void onServiceUnregistered(NsdServiceInfo s) { }
        };
        ((NsdManager) ctx.getSystemService(Context.NSD_SERVICE)).registerService(i, NsdManager.PROTOCOL_DNS_SD, l);
        regs.add(l);
    }

    /** 每 3 秒：换网络则重启；iPad 突然消失（走远、没电）则清理，好让它能重连；对齐声音和画面。 */
    private final Runnable tick = new Runnable() { public void run() {
        String now = Net.lan().values().toString();
        long t = SystemClock.elapsedRealtime();
        if (!now.equals(nets) && !now.equals("[]") || handle == 0) { stopNow(); startNow(); }
        else if (mirroring && t - lastBeat > 25000) { Log.w(TAG, "sender lost"); stopNow(); startNow(); }
        else if (mirroring && !syncDone && t - Mirror.startedAt > 8000) syncAudio();
        h.postDelayed(this, 3000);
    } };

    /** 画面解码慢的机器，把声音也推迟同样的时间。每次镜像只调一次，避免反复断音。 */
    private void syncAudio() {
        MirrorDecoder d = dec;
        if (d == null || d.frames < 60) return;
        syncDone = true;
        int want = d.latencyMs > 110 ? Math.min(600, d.latencyMs) : 0;
        if (Math.abs(want - cushion) > 50) { Log.i(TAG, "audio cushion " + want); audioConfig(want); }
    }

    // ---------- Mirror.Source ----------

    @Override public void stop() { restart(); }
    @Override public void requestKeyframe() { }   // AirPlay 没有请求关键帧的办法
    @Override public boolean canAskKeyframe() { return false; }
    @Override public String label() { return "AirPlay"; }

    @Override public void onWeak() {
        if (Mirror.low(ctx)) return;
        Mirror.setLow(true);
        h.post(new Runnable() { public void run() { applySize(); } });
        Mirror.toast("投影仪跟不上 1080p，已改为 720p。请在 iPad 上断开后重新连接一次");
    }

    private final ByteBuffer dbg = ByteBuffer.allocateDirect(64).order(ByteOrder.LITTLE_ENDIAN);
    @Override public String audioInfo() {
        synchronized (dbg) {
        long n = handle;
        if (n == 0 || !NativeBridge.nativeServerAudioDebug(n, dbg)) return "声音：无";
        }
        return "声音缓冲 " + (dbg.getShort(0) & 0xFFFF) + " 毫秒  断音 " + dbg.getInt(16) + " 次  解码错误 " + dbg.getInt(34);
    }

    // ---------- C 层回调 ----------

    @Override public void onMirrorRunning(boolean on) {
        Log.i(TAG, "mirror " + on);
        if (on) { mirroring = true; syncDone = false; lastBeat = SystemClock.elapsedRealtime(); dec = Mirror.begin(this); }
        else finishSession();
    }
    @Override public void onVideoSize(float sw, float sh, float w, float he) {
        if (dec == null) { mirroring = true; lastBeat = SystemClock.elapsedRealtime(); dec = Mirror.begin(this); }
        Mirror.size((int) w, (int) he);
    }
    @Override public void onVideoData(byte[] d, long ns, boolean h265) { MirrorDecoder x = dec; lastBeat = SystemClock.elapsedRealtime(); if (x != null && !h265) x.feed(d, ns / 1000); }
    @Override public void onAudioFormat(int ct, int spf, boolean screen) {
        long n = handle;
        if (n == 0) return;
        NativeBridge.nativeServerAudioStart(n);
        NativeBridge.nativeServerAudioFormat(n, ct, spf);
        applyGain();
        Log.i(TAG, "audio ct=" + ct + " spf=" + spf);
    }
    @Override public void onFeedback() { lastBeat = SystemClock.elapsedRealtime(); }
    @Override public void onClientVolume(float db) { volumeDb = db; applyGain(); }
    @Override public float onClientVolumeQuery() { return volumeDb; }
    private void applyGain() { long n = handle; if (n != 0) NativeBridge.nativeServerAudioSetClientGain(n, volumeDb <= -144 ? 0 : (float) Math.pow(10, Math.min(0, volumeDb) / 20)); }
    @Override public void onConnectionReset(int r) { Log.w(TAG, "reset " + r); }
    @Override public void onConnectionInit() { }
    @Override public void onConnectionDestroy() { }
    @Override public void onAudioTeardown() { }
    @Override public void onDisplayPin(String p) { }
    @Override public void onMetadata(byte[] d) { }
    @Override public void onCoverArt(byte[] d) { }
    @Override public void onProgress(long a, long b, long c) { }
    @Override public void onDacpId(String a, String b) { }
    @Override public void onVideoPlay(String l, float s) { }
    @Override public void onVideoScrub(float s) { }
    @Override public void onVideoRate(float r) { }
    @Override public void onVideoStop() { }
    @Override public void onVideoSessionPoll() { }
    @Override public void onLog(String m) { Log.i(TAG, m); }

    // ---------- 工具 ----------

    private static int num(String s) { try { return Integer.parseInt(s); } catch (Exception e) { return 0; } }

    /** 设备标识要固定，不然 iPad 会把它当成新设备。 */
    private byte[] mac() {
        SharedPreferences p = App.prefs(ctx);
        String s = p.getString("mac", null);
        if (s == null) {
            byte[] b = new byte[6];
            new SecureRandom().nextBytes(b);
            b[0] = (byte) (b[0] & 0xF0 | 0x0A);
            StringBuilder t = new StringBuilder();
            for (byte x : b) t.append(String.format("%02x", x));
            p.edit().putString("mac", s = t.toString()).apply();
        }
        byte[] b = new byte[6];
        for (int i = 0; i < 6; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }
}
