package com.toupingbox.receiver;

import android.content.Context;
import android.media.*;
import android.os.*;
import android.util.Log;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/**
 * 接收“狂医投屏发送”安卓端的画面和声音。
 * 帧格式：1 字节类型 + 4 字节长度 + 8 字节时间戳（微秒）+ 内容。
 */
final class PhoneServer {
    static final int HELLO = 1, SIZE = 2, VIDEO = 3, AUDIO = 4, PING = 5, OK = 10, KEYFRAME = 11, STATS = 12, LOWER = 13, BYE = 14;
    private final Context ctx;
    private final ServerSocket server;
    private volatile Session cur;

    PhoneServer(Context c) throws IOException {
        ctx = c;
        ServerSocket s = null;
        for (int p = 8190; p < 8200 && s == null; p++) {
            ServerSocket t = new ServerSocket();
            try { t.setReuseAddress(true); t.bind(new InetSocketAddress(p)); s = t; } catch (IOException e) { t.close(); }
        }
        if (s == null) throw new IOException("镜像端口被占用");
        server = s;
        new Thread(new Runnable() { public void run() {
            while (!server.isClosed()) try {
                final Socket k = server.accept();
                new Thread(new Runnable() { public void run() { new Session(k).run(); } }, "phone-session").start();
            } catch (IOException e) { SystemClock.sleep(100); }
        } }, "phone-accept").start();
    }

    int port() { return server.getLocalPort(); }
    void stop() { try { server.close(); } catch (IOException ignored) { } Session s = cur; if (s != null) s.stop(); }

    private final class Session implements Mirror.Source {
        final Socket sock;
        final ExecutorService out = Executors.newSingleThreadExecutor();
        DataOutputStream os;
        String name = "手机";
        MirrorDecoder dec;
        Pcm pcm;

        Session(Socket s) { sock = s; }

        void run() {
            try {
                sock.setSoTimeout(10000);
                sock.setTcpNoDelay(true);
                DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 1 << 17));
                os = new DataOutputStream(sock.getOutputStream());
                if (in.readUnsignedByte() != HELLO) return;
                byte[] b = body(in, 4096);
                JSONObject j = new JSONObject(new String(b, "UTF-8"));
                if (!"TPB1".equals(j.optString("magic"))) return;
                name = j.optString("name", name);
                boolean low = Mirror.low(ctx);
                cur = this;
                dec = Mirror.begin(this);
                send(OK, new JSONObject().put("name", CastService.name(ctx)).put("maxW", low ? 1280 : 1920).put("maxH", low ? 720 : 1080));
                long statAt = 0;
                while (true) {
                    int t = in.readUnsignedByte();
                    int len = in.readInt();
                    long pts = in.readLong();
                    if (len < 0 || len > 8 << 20) return;
                    byte[] d = new byte[len];
                    in.readFully(d);
                    if (t == SIZE) { JSONObject s = new JSONObject(new String(d, "UTF-8")); Mirror.size(s.getInt("w"), s.getInt("h")); }
                    else if (t == VIDEO) dec.feed(d, pts);
                    else if (t == AUDIO) { if (pcm == null) pcm = new Pcm(dec); pcm.put(d, pts); }
                    else if (t == BYE) return;
                    long now = SystemClock.elapsedRealtime();
                    if (now - statAt > 1000) { statAt = now; send(STATS, new JSONObject().put("backlog", dec.backlog).put("latency", dec.latencyMs).put("fps", dec.fps)); }
                }
            } catch (Exception e) { Log.i("Phone", "session end: " + e); }
            finally {
                if (cur == this) cur = null;
                try { sock.close(); } catch (IOException ignored) { }
                out.shutdownNow();
                if (pcm != null) pcm.release();
                Mirror.end(this, true);
            }
        }

        private byte[] body(DataInputStream in, int max) throws IOException {
            int n = in.readInt();
            in.readLong();
            if (n < 0 || n > max) throw new IOException("bad length");
            byte[] b = new byte[n];
            in.readFully(b);
            return b;
        }

        void send(final int type, final JSONObject j) {
            try { out.execute(new Runnable() { public void run() {
                try {
                    byte[] b = j == null ? new byte[0] : j.toString().getBytes("UTF-8");
                    os.writeByte(type); os.writeInt(b.length); os.writeLong(0); os.write(b); os.flush();
                } catch (Exception ignored) { }
            } }); } catch (RejectedExecutionException ignored) { }
        }

        @Override public void stop() { send(BYE, null); SystemClock.sleep(150); try { sock.close(); } catch (IOException ignored) { } }
        @Override public boolean canAskKeyframe() { return true; }
        @Override public void requestKeyframe() { send(KEYFRAME, null); }
        @Override public void onWeak() { send(LOWER, null); Mirror.toast("投影仪有点跟不上，已自动降低清晰度"); }
        @Override public String label() { return name; }
        @Override public String audioInfo() { return pcm == null ? "声音：无" : pcm.info(); }
    }

    /** 播放 PCM，并按时间戳向画面靠拢：声音早了就补静音，晚了就丢一小段。 */
    private static final class Pcm {
        static final int RATE = 48000, FRAME = 4;
        final BlockingQueue<Object[]> q = new ArrayBlockingQueue<>(50);
        final MirrorDecoder dec;
        volatile boolean run = true;
        volatile int queuedMs, skewMs, gaps, trims;

        Pcm(MirrorDecoder d) {
            dec = d;
            Thread t = new Thread(new Runnable() { public void run() { loop(); } }, "phone-audio");
            t.setPriority(Thread.MAX_PRIORITY - 1);
            t.start();
        }

        void put(byte[] d, long pts) { if (!q.offer(new Object[]{d, pts})) { q.poll(); q.offer(new Object[]{d, pts}); trims++; } }
        void release() { run = false; }
        String info() { return "声音缓冲 " + queuedMs + " 毫秒  与画面相差 " + skewMs + " 毫秒  断音 " + gaps + " 次"; }

        private void loop() {
            int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            AudioTrack t = new AudioTrack(AudioManager.STREAM_MUSIC, RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 2, RATE * FRAME / 2), AudioTrack.MODE_STREAM);
            try {
                long written = 0;
                double skew = 0;
                int since = 0;
                byte[] lead = new byte[RATE * FRAME * 60 / 1000 / FRAME * FRAME];
                t.play();
                while (run) {
                    Object[] o = q.poll(500, TimeUnit.MILLISECONDS);
                    if (o == null) continue;
                    byte[] d = (byte[]) o[0];
                    long head = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                    long left = written - head;
                    if (left <= 0) {           // 刚开始或断流后：先垫一点静音当缓冲
                        if (written > 0) gaps++;
                        t.write(lead, 0, lead.length);
                        written += lead.length / FRAME;
                        left = written - head;
                        since = 0;
                    }
                    queuedMs = (int) (left * 1000 / RATE);
                    if (dec.renderDeltaUs != 0) {
                        double k = (System.nanoTime() / 1000 + left * 1000000L / RATE - (Long) o[1] - dec.renderDeltaUs) / 1000.0;
                        skew = since == 0 ? k : skew * 0.95 + k * 0.05;
                        skewMs = (int) skew;
                        if (++since > 100) {   // 约 2 秒调一次
                            since = 1;
                            if (skew < -60) { int ms = (int) Math.min(300, -skew); byte[] z = new byte[ms * (RATE / 1000) * FRAME]; t.write(z, 0, z.length); written += z.length / FRAME; skew += ms; }
                            else if (skew > 50 && queuedMs > 60) {      // 差得多就连续丢，差得少就隔几段丢一段，不明显
                                trims++;
                                skew -= d.length * 1000.0 / FRAME / RATE;
                                since = skew > 200 ? 100 : 94;
                                continue;
                            }
                        }
                    }
                    t.write(d, 0, d.length);
                    written += d.length / FRAME;
                }
            } catch (Exception e) { Log.w("Phone", "audio", e); }
            finally { try { t.pause(); t.flush(); } catch (Exception ignored) { } t.release(); }
        }
    }
}
