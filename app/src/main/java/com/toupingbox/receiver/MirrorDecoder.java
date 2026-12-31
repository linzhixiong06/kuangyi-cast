package com.toupingbox.receiver;

import android.media.*;
import android.os.*;
import android.util.Log;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/** 镜像画面解码：H.264 硬件解码，直接输出到屏幕，尽量不积压。 */
final class MirrorDecoder {
    static final String TAG = "Mirror", AVC = "video/avc";
    interface Listener { void onKeyframeNeeded(); boolean canAskKeyframe(); }

    private static final class Frame {
        final byte[] data; final long ptsUs, at; final boolean key; final int w, h;
        Frame(byte[] d, long p, boolean k, int w, int h) { data = d; ptsUs = p; at = SystemClock.elapsedRealtime(); key = k; this.w = w; this.h = h; }
    }

    private static final int MAX_QUEUE = 90;
    private final ArrayDeque<Frame> queue = new ArrayDeque<>();
    private final Listener listener;
    private Surface surface;
    private boolean surfaceChanged;
    private int width = 1920, height = 1080;
    private volatile boolean running = true;
    private volatile boolean softwareOnly, forceKey;

    // 统计
    volatile int fps, kbps, backlog, latencyMs;
    volatile long frames, dropped;
    volatile String codecName = "";
    /** 最近一帧：上屏时间减去时间戳（微秒），用来和声音对齐。 */
    volatile long renderDeltaUs;

    MirrorDecoder(Listener l) {
        listener = l;
        Thread t = new Thread(new Runnable() { public void run() { loop(); } }, "mirror-decoder");
        t.setPriority(Thread.MAX_PRIORITY - 1);
        t.start();
    }

    void setSize(int w, int h) { synchronized (queue) { width = w; height = h; } }

    void setSurface(Surface s) {
        synchronized (queue) {
            if (s == surface) return;
            surface = s;
            surfaceChanged = true;
            queue.notifyAll();
            // 旧画布销毁前必须先让解码器放手，否则会崩
            long end = SystemClock.elapsedRealtime() + 1500;
            while (s == null && surfaceChanged && running && SystemClock.elapsedRealtime() < end)
                try { queue.wait(50); } catch (InterruptedException ignored) { }
        }
    }

    /** 可在网络线程调用。积压过多时阻塞，让发送端自己放慢。 */
    void feed(byte[] data, long ptsUs) {
        boolean key = isKey(data);
        synchronized (queue) {
            long end = SystemClock.elapsedRealtime() + 1000;
            while (queue.size() >= MAX_QUEUE && surface != null && running && SystemClock.elapsedRealtime() < end)
                try { queue.wait(100); } catch (InterruptedException ignored) { }
            if (key && queue.size() > 3) { dropped += queue.size(); queue.clear(); }   // 关键帧之前的都可以跳过
            // 落后约 1 秒以上：能要到关键帧就丢掉旧的，直接追到最新画面
            else if (queue.size() > 30 && surface != null && listener.canAskKeyframe()) { dropped += queue.size() + 1; queue.clear(); forceKey = true; return; }
            else if (queue.size() >= 300) return;
            queue.add(new Frame(data, ptsUs, key, width, height));
            queue.notifyAll();
        }
    }

    void reset() { synchronized (queue) { queue.clear(); } }

    void release() { running = false; synchronized (queue) { queue.notifyAll(); } }

    static boolean isKey(byte[] d) {
        int n = Math.min(d.length - 4, 4096);
        for (int i = 0; i < n; i++)
            if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1) {
                int t = d[i + 3] & 0x1F;
                if (t == 5 || t == 7) return true;
                if (t == 1) return false;
            }
        return false;
    }

    // ---------- 解码线程 ----------

    private void loop() {
        MediaCodec codec = null;
        int cw = 0, ch = 0, fails = 0;
        Frame cur = null;
        boolean needKey = true;
        long lastAsk = 0, statAt = SystemClock.elapsedRealtime(), lastOut = 0;
        int nf = 0, nb = 0;
        final long[] sent = new long[64], sentPts = new long[64];
        int si = 0;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (running) {
            Surface s;
            boolean stop = false;
            synchronized (queue) {
                if (surfaceChanged) { surfaceChanged = false; stop = true; queue.notifyAll(); }
                s = surface;
                if (!stop && cur == null) {
                    if (queue.isEmpty()) try { queue.wait(codec == null ? 200 : 6); } catch (InterruptedException ignored) { }
                    if (s != null) { cur = queue.poll(); if (cur != null) queue.notifyAll(); }
                    backlog = queue.size();
                }
            }
            try {
                if (stop) {
                    if (codec != null) { quiet(codec); codec = null; }
                    // 画布还没好时先攒着的关键帧要留着
                    if (cur != null && !cur.key) cur = null;
                    needKey = true;
                    continue;
                }
                if (cur != null && codec != null && cur.key && (cur.w != cw || cur.h != ch)) { quiet(codec); codec = null; needKey = true; }
                if (forceKey) { forceKey = false; needKey = true; }
                if (cur != null && needKey && !cur.key) {
                    cur = null;
                    dropped++;
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastAsk > 1000) { lastAsk = now; listener.onKeyframeNeeded(); }
                    continue;
                }
                if (cur != null && codec == null) {
                    cw = cur.w; ch = cur.h;
                    codec = open(s, cw, ch);
                }
                if (cur != null) needKey = false;
                if (codec == null) continue;
                if (cur != null) {
                    int i = codec.dequeueInputBuffer(8000);
                    if (i >= 0) {
                        ByteBuffer b = codec.getInputBuffer(i);
                        b.clear();
                        b.put(cur.data);
                        codec.queueInputBuffer(i, 0, cur.data.length, cur.ptsUs, 0);
                        sent[si] = cur.at; sentPts[si] = cur.ptsUs; si = (si + 1) % sent.length;
                        nf++; nb += cur.data.length; frames++;
                        cur = null;
                    }
                }
                // 只显示最新解出的一帧，追上进度
                int last = -1; long lastPts = 0;
                while (true) {
                    int o = codec.dequeueOutputBuffer(info, 0);
                    if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break;
                    if (o < 0) continue;
                    if (last >= 0) { codec.releaseOutputBuffer(last, false); dropped++; }
                    last = o; lastPts = info.presentationTimeUs;
                }
                if (last >= 0) {
                    codec.releaseOutputBuffer(last, System.nanoTime());
                    fails = 0;
                    lastOut = SystemClock.elapsedRealtime();
                    renderDeltaUs = System.nanoTime() / 1000 - lastPts;
                    for (int k = 0; k < sent.length; k++) if (sentPts[k] == lastPts && sent[k] > 0) {
                        int l = (int) (lastOut - sent[k]);
                        latencyMs = latencyMs == 0 ? l : (latencyMs * 7 + l) / 8;
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "decoder error", e);
                if (codec != null) { quiet(codec); codec = null; }
                cur = null;
                needKey = true;
                if (++fails >= 3) softwareOnly = !softwareOnly;
                listener.onKeyframeNeeded();
                SystemClock.sleep(100);
            }
            long now = SystemClock.elapsedRealtime();
            if (now - statAt >= 1000) {
                fps = (int) (nf * 1000L / (now - statAt));
                kbps = (int) (nb * 8L / (now - statAt));
                nf = nb = 0;
                statAt = now;
            }
        }
        if (codec != null) quiet(codec);
    }

    private static void quiet(MediaCodec c) {
        try { c.stop(); } catch (Exception ignored) { }
        try { c.release(); } catch (Exception ignored) { }
    }

    private MediaCodec open(Surface s, int w, int h) throws Exception {
        MediaCodecInfo hw = softwareOnly ? null : pick(true), sw = pick(false);
        Exception last = null;
        for (int step = 0; step < 3; step++) {
            MediaCodecInfo i = step < 2 ? hw : sw;
            if (i == null) continue;
            MediaCodec c = null;
            try {
                c = MediaCodec.createByCodecName(i.getName());
                MediaFormat f = MediaFormat.createVideoFormat(AVC, w, h);
                f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(w * h * 3 / 4, 1 << 20));
                if (step == 0) { f.setInteger("low-latency", 1); f.setInteger("vdec-lowlatency", 1); f.setInteger("priority", 0); }
                c.configure(f, s, null, 0);
                c.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT);
                c.start();
                codecName = (i == sw ? "软解 " : "硬解 ") + i.getName();
                Log.i(TAG, "decoder " + codecName + " " + w + "x" + h);
                return c;
            } catch (Exception e) { last = e; if (c != null) try { c.release(); } catch (Exception ignored) { } }
        }
        throw last == null ? new IllegalStateException("no decoder") : last;
    }

    static MediaCodecInfo pick(boolean hardware) {
        for (MediaCodecInfo i : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (i.isEncoder()) continue;
            String n = i.getName().toLowerCase(java.util.Locale.US);
            boolean soft = n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains("ffmpeg") || n.contains(".sw.") || n.endsWith(".secure");
            if (n.endsWith(".secure") || soft == hardware) continue;
            for (String t : i.getSupportedTypes()) if (t.equalsIgnoreCase(AVC)) return i;
        }
        return null;
    }

    /** 开机时按硬件能力决定用 1080p 还是 720p。 */
    static boolean can1080(android.content.Context c) {
        MediaCodecInfo i = pick(true);
        if (i == null) return false;
        android.app.ActivityManager.MemoryInfo m = new android.app.ActivityManager.MemoryInfo();
        ((android.app.ActivityManager) c.getSystemService(android.content.Context.ACTIVITY_SERVICE)).getMemoryInfo(m);
        if (m.totalMem < (700L << 20)) return false;
        try { return i.getCapabilitiesForType(AVC).getVideoCapabilities().areSizeAndRateSupported(1920, 1080, 30); }
        catch (Exception e) { return true; }
    }
}
