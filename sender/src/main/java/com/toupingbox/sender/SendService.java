package com.toupingbox.sender;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.content.res.Configuration;
import android.graphics.Point;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import android.util.Log;
import android.view.*;
import java.io.*;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import org.json.JSONObject;

/** 录屏、编码、发送。断线自动重连；跟不上时自动降清晰度。 */
public class SendService extends Service {
    static final int HELLO = 1, SIZE = 2, VIDEO = 3, AUDIO = 4, PING = 5, OK = 10, KEYFRAME = 11, STATS = 12, LOWER = 13, BYE = 14;
    static final String TAG = "Send";
    static volatile boolean running;
    static volatile String status = "";

    private static final class Pkt { int type; long pts; byte[] data; boolean key; }

    private MediaProjection proj;
    private VirtualDisplay vd;
    private MediaCodec enc;
    private Surface input;
    private HandlerThread et;
    private Handler eh;
    private final ArrayDeque<Pkt> queue = new ArrayDeque<>();
    private volatile Socket sock;
    private volatile boolean linked, needKey = true;
    private volatile int level = 0;        // 0: 1080p  1: 720p  2: 720p 低码率
    private volatile int maxW = 1920, maxH = 1080;
    private int encW, encH, overflow;
    private long lowerAt;
    private String host, name;
    private int port;
    private PowerManager.WakeLock wake;
    private int savedVol = -1;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int f, int id) {
        if (i == null) { stopSelf(); return START_NOT_STICKY; }
        if ("stop".equals(i.getAction())) { quit("已停止"); return START_NOT_STICKY; }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("s", "投影", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent st = PendingIntent.getService(this, 1, new Intent(this, SendService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
        startForeground(1, new Notification.Builder(this, "s").setSmallIcon(R.drawable.ic_stat).setContentTitle("正在投影到 " + i.getStringExtra("name")).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "停止投影", st).build()).setOngoing(true).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        if (running) { release(); }
        host = i.getStringExtra("host");
        port = i.getIntExtra("port", 8190);
        name = i.getStringExtra("name");
        level = 0; overflow = 0; needKey = true;
        Intent data = i.getParcelableExtra("data");
        proj = ((MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE)).getMediaProjection(Activity.RESULT_OK, data);
        if (proj == null) { quit("系统没有允许录屏"); return START_NOT_STICKY; }
        running = true;
        status = "正在连接 " + name + " …";
        final MediaProjection mine = proj;
        proj.registerCallback(new MediaProjection.Callback() { @Override public void onStop() { if (proj == mine) quit("系统停止了录屏（锁屏也会停止）"); } }, new Handler(Looper.getMainLooper()));
        // 屏幕熄灭或锁屏会中断录屏，所以投影期间保持亮屏
        wake = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "touping:send");
        wake.acquire(4 * 3600000L);
        Dim.on(this);
        et = new HandlerThread("encoder");
        et.start();
        eh = new Handler(et.getLooper());
        final Object token = proj;
        new Thread(new Runnable() { public void run() { net(token); } }, "net").start();
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            new Thread(new Runnable() { public void run() { audio(mine); } }, "audio").start();
        return START_NOT_STICKY;
    }

    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); reconfigure(); }

    // ---------- 网络 ----------

    private boolean alive(Object token) { return running && proj == token; }

    private void net(Object token) {
        long lost = 0;
        while (alive(token)) {
            Socket s = null;
            try {
                s = Lan.connect(this, host, port, 4000);
                s.setTcpNoDelay(true);
                s.setSendBufferSize(256 * 1024);
                s.setSoTimeout(12000);
                sock = s;
                final DataInputStream in = new DataInputStream(s.getInputStream());
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 1 << 16));
                write(out, HELLO, 0, new JSONObject().put("magic", "TPB1").put("name", Build.MODEL).toString().getBytes("UTF-8"));
                out.flush();
                if (in.readUnsignedByte() != OK) throw new IOException("bad reply");
                JSONObject ok = new JSONObject(new String(body(in), "UTF-8"));
                maxW = ok.optInt("maxW", 1920);
                maxH = ok.optInt("maxH", 1080);
                synchronized (queue) { queue.clear(); }
                linked = true;
                needKey = true;
                lost = 0;
                encW = 0;                 // 强制重新发送尺寸和关键帧
                reconfigure();
                status = "正在投影到 " + name;
                final Socket fs = s;
                Thread rd = new Thread(new Runnable() { public void run() { read(in, fs); } }, "net-read");
                rd.start();
                long ping = 0;
                while (alive(token) && !s.isClosed()) {
                    Pkt p;
                    synchronized (queue) {
                        if (queue.isEmpty()) queue.wait(500);
                        p = queue.poll();
                    }
                    long now = SystemClock.elapsedRealtime();
                    if (p != null) write(out, p.type, p.pts, p.data);
                    if (p == null && now - ping > 1500) { ping = now; write(out, PING, 0, new byte[0]); }
                    if (p == null || queue.isEmpty()) out.flush();
                }
                if (!alive(token)) { write(out, BYE, 0, new byte[0]); out.flush(); }
            } catch (Exception e) { Log.i(TAG, "link: " + e); }
            linked = false;
            if (s != null) try { s.close(); } catch (IOException ignored) { }
            if (!alive(token)) return;
            if (lost == 0) lost = SystemClock.elapsedRealtime();
            if (SystemClock.elapsedRealtime() - lost > 120000) { quit("连不上投影仪，已停止"); return; }
            status = "断开了，正在重新连接…";
            SystemClock.sleep(1000);
        }
    }

    private static byte[] body(DataInputStream in) throws IOException {
        int n = in.readInt();
        in.readLong();
        if (n < 0 || n > 65536) throw new IOException("bad length");
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }

    private static void write(DataOutputStream o, int t, long pts, byte[] b) throws IOException { o.writeByte(t); o.writeInt(b.length); o.writeLong(pts); o.write(b); }

    private void read(DataInputStream in, Socket s) {
        try {
            while (true) {
                int t = in.readUnsignedByte();
                body(in);
                if (t == KEYFRAME) key();
                else if (t == LOWER) lower();
                else if (t == BYE) { quit("投影仪端结束了投影"); return; }
            }
        } catch (Exception e) { try { s.close(); } catch (IOException ignored) { } synchronized (queue) { queue.notifyAll(); } }
    }

    private void send(int type, long pts, byte[] d, boolean key) {
        if (!linked) return;
        synchronized (queue) {
            if (type == VIDEO) {
                if (needKey && !key) return;
                needKey = false;
                int v = 0;
                for (Pkt p : queue) if (p.type == VIDEO) v++;
                if (v > 25) {      // 网络发不动：丢掉积压，从新的关键帧开始
                    queue.clear();
                    needKey = true;
                    key();
                    if (++overflow >= 3) { overflow = 0; lower(); }
                    return;
                }
            }
            Pkt p = new Pkt();
            p.type = type; p.pts = pts; p.data = d; p.key = key;
            queue.add(p);
            queue.notifyAll();
        }
    }

    // ---------- 画面 ----------

    private void key() {
        Handler h = eh;
        if (h != null) h.post(new Runnable() { public void run() {
            if (enc == null) return;
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            try { enc.setParameters(b); } catch (Exception ignored) { }
        } });
    }

    private void lower() {
        long now = SystemClock.elapsedRealtime();
        if (level >= 2 || now - lowerAt < 8000) return;
        lowerAt = now;
        level++;
        Log.i(TAG, "lower to level " + level);
        reconfigure();
    }

    private void reconfigure() { Handler h = eh; if (h != null) h.post(new Runnable() { public void run() { configure(); } }); }

    /** 按当前屏幕方向和档位重建编码器。Android 14 起一次授权只能建一个虚拟屏，所以只换尺寸和画布。 */
    private void configure() {
        if (!running || proj == null || !linked) return;
        Point p = new Point();
        Display d = ((DisplayManager) getSystemService(DISPLAY_SERVICE)).getDisplay(Display.DEFAULT_DISPLAY);
        d.getRealSize(p);
        int mw = Math.min(maxW, level > 0 ? 1280 : 1920), mh = Math.min(maxH, level > 0 ? 720 : 1080);
        double k = Math.min(1, Math.min(mw / (double) p.x, mh / (double) p.y));
        int w = (int) Math.round(p.x * k / 16) * 16, h = (int) Math.round(p.y * k / 2) * 2;
        if (h > 1072) h = 1080;
        int rate = level == 0 ? (w * h > 1000000 ? 6000000 : 4000000) : level == 1 ? 2500000 : 1200000;
        String size = w + "x" + h + "@" + rate;
        if (enc != null && size.equals(encKey) && encW == w) { key(); return; }
        encKey = size; encW = w; encH = h;
        try {
            MediaFormat f = MediaFormat.createVideoFormat("video/avc", w, h);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            f.setInteger(MediaFormat.KEY_BIT_RATE, rate);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            f.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, 30);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 5);
            f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 200000);   // 画面不动也持续出帧
            f.setInteger(MediaFormat.KEY_LATENCY, 1);
            f.setInteger(MediaFormat.KEY_PRIORITY, 0);
            f.setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 0);
            final MediaCodec old = enc;
            final Surface oldIn = input;
            final MediaCodec c = MediaCodec.createEncoderByType("video/avc");
            c.setCallback(new MediaCodec.Callback() {
                byte[] head = new byte[0];
                public void onInputBufferAvailable(MediaCodec m, int i) { }
                public void onOutputBufferAvailable(MediaCodec m, int i, MediaCodec.BufferInfo b) {
                    try {
                        ByteBuffer o = m.getOutputBuffer(i);
                        o.position(b.offset); o.limit(b.offset + b.size);
                        boolean cfg = (b.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0, kf = (b.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        if (cfg) { head = new byte[b.size]; o.get(head); }
                        else if (b.size > 0) {
                            byte[] x = new byte[b.size + (kf ? head.length : 0)];
                            if (kf) System.arraycopy(head, 0, x, 0, head.length);
                            o.get(x, x.length - b.size, b.size);
                            if (m == enc) send(VIDEO, b.presentationTimeUs, x, kf);
                        }
                        m.releaseOutputBuffer(i, false);
                    } catch (IllegalStateException ignored) { }
                }
                public void onError(MediaCodec m, MediaCodec.CodecException e) { Log.e(TAG, "encoder", e); if (m == enc) { encKey = ""; lower(); reconfigure(); } }
                public void onOutputFormatChanged(MediaCodec m, MediaFormat mf) {
                    if (head.length > 0) return;
                    ByteBuffer a = mf.getByteBuffer("csd-0"), b = mf.getByteBuffer("csd-1");
                    if (a == null || b == null) return;
                    head = new byte[a.remaining() + b.remaining()];
                    int n = a.remaining();
                    a.duplicate().get(head, 0, n);
                    b.duplicate().get(head, n, head.length - n);
                }
            }, eh);
            c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            input = c.createInputSurface();
            enc = c;
            needKey = true;
            send(SIZE, 0, new JSONObject().put("w", w).put("h", h).toString().getBytes("UTF-8"), false);
            c.start();
            int dpi = getResources().getDisplayMetrics().densityDpi;
            if (vd == null) vd = proj.createVirtualDisplay("touping", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, null);
            else { vd.setSurface(null); vd.resize(w, h, dpi); vd.setSurface(input); }
            if (old != null) { try { old.stop(); } catch (Exception ignored) { } old.release(); }
            if (oldIn != null) oldIn.release();
            Log.i(TAG, "encoder " + c.getName() + " " + size);
        } catch (Exception e) {
            Log.e(TAG, "configure", e);
            encKey = "";
            if (level < 2) { level++; reconfigure(); } else quit("手机的视频编码器打不开");
        }
    }
    private String encKey = "";

    // ---------- 声音 ----------

    private void audio(MediaProjection p) {
        AudioRecord r = null;
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        try {
            AudioPlaybackCaptureConfiguration c = new AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build();
            AudioFormat f = new AudioFormat.Builder().setSampleRate(48000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build();
            r = new AudioRecord.Builder().setAudioFormat(f).setBufferSizeInBytes(48000 * 4 / 5).setAudioPlaybackCaptureConfig(c).build();
            r.startRecording();
            savedVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);     // 内录不受音量影响，手机静音避免两边同时响
            byte[] b = new byte[48000 * 4 / 50];                      // 20 毫秒
            while (running && proj == p) {
                int n = r.read(b, 0, b.length);
                if (n < 0) break;
                if (n == b.length) send(AUDIO, System.nanoTime() / 1000 - 20000, b.clone(), false);
            }
        } catch (Exception e) { Log.w(TAG, "audio", e); }
        finally {
            if (r != null) { try { r.stop(); } catch (Exception ignored) { } r.release(); }
            restoreVolume();
        }
    }

    private synchronized void restoreVolume() {
        if (savedVol < 0) return;
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        // 投影中用户自己调过音量就不再改
        if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) am.setStreamVolume(AudioManager.STREAM_MUSIC, savedVol, 0);
        savedVol = -1;
    }

    // ---------- 结束 ----------

    private void quit(final String why) {
        new Handler(Looper.getMainLooper()).post(new Runnable() { public void run() {
            release();
            status = why;
            stopForeground(true);
            stopSelf();
        } });
    }

    private void release() {
        running = false;
        linked = false;
        synchronized (queue) { queue.notifyAll(); }
        final Socket s = sock;
        sock = null;
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() { public void run() { new Thread(new Runnable() { public void run() { if (s != null) try { s.close(); } catch (IOException ignored) { } } }).start(); } }, 400);
        MediaProjection p = proj;
        proj = null;
        if (vd != null) { vd.release(); vd = null; }
        if (enc != null) { MediaCodec c = enc; enc = null; try { c.stop(); } catch (Exception ignored) { } c.release(); }
        if (input != null) { input.release(); input = null; }
        encKey = "";
        if (et != null) { et.quitSafely(); et = null; eh = null; }
        if (p != null) p.stop();
        if (wake != null && wake.isHeld()) wake.release();
        restoreVolume();
        Dim.off(this);
    }

    @Override public void onDestroy() { release(); super.onDestroy(); }
}
