package com.toupingbox.receiver;

import android.app.Activity;
import android.content.Context;
import android.graphics.*;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.*;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.*;
import androidx.media3.exoplayer.*;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import com.toupingbox.receiver.core.Renderer;
import com.toupingbox.receiver.core.Xml;
import java.io.*;
import java.net.*;
import java.util.*;

/** 全屏播放。先用 ExoPlayer；它不支持的格式再交给系统播放器试一次。 */
@UnstableApi
public class PlayerActivity extends Activity {
    private static final String UA = "Mozilla/5.0 (Linux; Android 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    /** 有的服务器只认特定播放器标识，被拒绝时依次换着试。 */
    private static final String[] AGENTS = {UA, "stagefright/1.2 (Linux;Android 9)", "okhttp/4.9.3", UA};
    private int agent;
    /** 断线后最多等这么久，期间每 4 秒重连一次。 */
    private static final long WAIT_MS = 15 * 60000;
    private boolean played;
    private long lostAt, stallAt;
    private final Handler h = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private PlayerView view;
    private ImageView image;
    private SurfaceView sysView;
    private LinearLayout bar;
    private TextView title, time, center;
    private ProgressBar progress, spin;
    private ExoPlayer exo;
    private MediaPlayer sys;
    private boolean sysReady, picture, triedHls, triedSys, closing;
    private Hub.Item item;
    private int gen;
    private long barUntil;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        Point s = new Point();
        getWindowManager().getDefaultDisplay().getSize(s);
        float u = Math.min(s.x / 960f, s.y / 540f);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        view = new PlayerView(this);
        view.setUseController(false);
        view.setShutterBackgroundColor(Color.BLACK);
        root.addView(view, -1, -1);
        image = new ImageView(this);
        image.setBackgroundColor(Color.BLACK);
        image.setVisibility(View.GONE);
        root.addView(image, -1, -1);
        spin = new ProgressBar(this);
        root.addView(spin, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        center = label(26, u);
        center.setGravity(Gravity.CENTER);
        root.addView(center, new FrameLayout.LayoutParams(Math.round(700 * u), -2, Gravity.CENTER));

        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(0xB0000000);
        int p = Math.round(24 * u);
        bar.setPadding(p * 2, p / 2, p * 2, p);
        title = label(20, u);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        time = label(17, u);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        bar.addView(title);
        bar.addView(progress, new LinearLayout.LayoutParams(-1, Math.round(16 * u)));
        bar.addView(time);
        bar.setVisibility(View.GONE);
        root.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        App.noFocusTint(root);
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        root.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggle(); } });
        Hub.get().attach(this);
        h.post(tick);
    }

    private TextView label(int size, float u) {
        TextView v = new TextView(this);
        v.setTextColor(Color.WHITE);
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * u);
        return v;
    }

    // ---------- 由 Hub 调用（主线程） ----------

    void load(Hub.Item it) {
        release();
        item = it;
        closing = triedHls = triedSys = false;
        agent = 0;
        played = false;
        lostAt = stallAt = 0;
        center.setText("");
        spin.setVisibility(View.VISIBLE);
        title.setText(it.title.isEmpty() ? "投屏" : it.title);
        showBar(4000);
        final int g = gen;
        String mime = it.mime.toLowerCase(Locale.US), path = String.valueOf(Uri.parse(it.uri).getPath()).toLowerCase(Locale.US);
        String kind = null;
        if (mime.startsWith("image/") || path.matches(".*\\.(jpe?g|png|gif|webp|bmp|heic)")) kind = "image";
        else if (path.endsWith(".m3u8") || mime.contains("mpegurl") || mime.contains("m3u8")) kind = "hls";
        else if (path.endsWith(".mpd") || mime.contains("dash+xml")) kind = "dash";
        else if (it.uri.startsWith("file:") || it.uri.startsWith("content:") || path.matches(".*\\.(mp4|m4v|mov|mkv|webm|ts|flv|avi|m2ts|mp3|m4a|flac|wav|aac|ogg|3gp|wmv|mpg|rmvb)")) kind = "file";
        if (kind != null) { open(kind, g); return; }
        final String url = it.uri;
        new Thread(new Runnable() { public void run() {
            final String k = probe(url);
            h.post(new Runnable() { public void run() { open(k, g); } });
        } }).start();
    }

    /** 停止后先留 1.5 秒黑屏等下一集，没有再关闭。 */
    void linger() {
        release();
        spin.setVisibility(View.GONE);
        bar.setVisibility(View.GONE);
        center.setText("");
        final int g = gen;
        h.postDelayed(new Runnable() { public void run() { if (g == gen && !Hub.get().wantPlay) close(false); } }, 1500);
    }

    @Override protected void onNewIntent(android.content.Intent i) { super.onNewIntent(i); setIntent(i); }

    void halt() {
        linger();
        spin.setVisibility(View.VISIBLE);
    }

    void resumePlay() {
        if (exo != null) exo.play();
        else if (sys != null && sysReady) sys.start();
        showBar(3000);
    }

    void pausePlay() {
        if (exo != null) exo.pause();
        else if (sys != null && sysReady && sys.isPlaying()) sys.pause();
        showBar(3600000);
    }

    void applySeek() {
        Hub hub = Hub.get();
        long to = hub.pendingSeek;
        if (to < 0) return;
        if (exo != null && exo.getPlaybackState() != Player.STATE_IDLE) exo.seekTo(to);
        else if (sys != null && sysReady) sys.seekTo((int) to);
        else return;
        hub.pendingSeek = -1;
        showBar(3000);
    }

    /** 立即和 Hub 脱钩，这样紧接着推送的下一集会打开新的播放界面，不会丢。 */
    void close(boolean byUser) {
        if (closing) return;
        closing = true;
        h.removeCallbacksAndMessages(null);
        release();
        Hub.get().detach(this, byUser);
        finish();
    }

    // ---------- 播放 ----------

    /** 链接看不出格式时，读开头一小段来判断。 */
    private static String probe(String url) {
        try {
            for (int hop = 0; hop < 6; hop++) {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(6000);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent", UA);
                c.setRequestProperty("Range", "bytes=0-1023");
                try {
                    int code = c.getResponseCode();
                    String loc = c.getHeaderField("Location");
                    if (code / 100 == 3 && loc != null) { url = new URL(new URL(url), loc).toString(); continue; }
                    String t = String.valueOf(c.getContentType()).toLowerCase(Locale.US);
                    if (t.contains("mpegurl")) return "hls";
                    if (t.contains("dash+xml")) return "dash";
                    if (t.startsWith("image/")) return "image";
                    byte[] b = new byte[512];
                    int n = 0, k;
                    InputStream in = c.getInputStream();
                    while (n < b.length && (k = in.read(b, n, b.length - n)) > 0) n += k;
                    String s = new String(b, 0, n, "ISO-8859-1");
                    if (s.contains("#EXTM3U")) return "hls";
                    if (s.contains("<MPD")) return "dash";
                    return "file";
                } finally { c.disconnect(); }
            }
        } catch (Exception ignored) { }
        return "file";
    }

    private void open(String kind, int g) {
        if (g != gen || closing) return;
        if (kind.equals("image")) { openImage(g); return; }
        picture = false;
        image.setVisibility(View.GONE);
        if (kind.equals("hls")) triedHls = true;
        DefaultHttpDataSource.Factory net = new DefaultHttpDataSource.Factory().setUserAgent(AGENTS[agent])
                .setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(15000).setReadTimeoutMs(20000);
        exo = new ExoPlayer.Builder(this, new DefaultRenderersFactory(this).setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER))
                .setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, net)))
                .setLoadControl(buffer()).setSeekParameters(SeekParameters.CLOSEST_SYNC).build();
        exo.setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true);
        view.setVisibility(View.VISIBLE);
        view.setPlayer(exo);
        MediaItem.Builder m = new MediaItem.Builder().setUri(item.uri);
        if (kind.equals("hls")) m.setMimeType(MimeTypes.APPLICATION_M3U8);
        if (kind.equals("dash")) m.setMimeType(MimeTypes.APPLICATION_MPD);
        final ExoPlayer me = exo;
        final String how = kind;
        exo.addListener(new Player.Listener() {
            @Override public void onPlayerError(PlaybackException e) {
                if (me != exo) return;
                boolean unknown = e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                        || e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED;
                if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) { exo.seekToDefaultPosition(); exo.prepare(); return; }
                if (unknown && !triedHls && item.uri.startsWith("http")) { switchTo("hls"); return; }
                HttpDataSource.InvalidResponseCodeException bad = refused(e);
                // 已经放起来又断了（多半是手机把投屏软件冻结了）：保留进度，等它恢复
                if (played && e.errorCode >= 2000 && e.errorCode < 3000 && (bad == null || onLan(item.uri) || bad.responseCode >= 500) && waitLine(me)) return;
                if (bad != null) {
                    if (agent + 1 < AGENTS.length) { agent++; retry(how); }
                    else failed(explain(bad));
                    return;
                }
                boolean network = e.errorCode >= 2000 && e.errorCode < 3000;
                if (!triedSys && !network) { switchToSystem(); return; }
                failed(network ? "网络打不开这个视频（" + e.getErrorCodeName() + "）" : "这台投影仪不支持该视频格式（" + e.getErrorCodeName() + "）");
            }
            @Override public void onPlaybackStateChanged(int s) {
                if (me != exo) return;
                if (s == Player.STATE_READY) { played = true; agent = 0; lostAt = stallAt = 0; center.setText(""); }
                if (s == Player.STATE_ENDED) ended();
            }
            @Override public void onTracksChanged(Tracks t) {
                // 有画面或声音却解不了时 ExoPlayer 会默默跳过，这时换系统播放器
                if (me == exo && !triedSys && ((t.containsType(C.TRACK_TYPE_VIDEO) && !t.isTypeSupported(C.TRACK_TYPE_VIDEO, true))
                        || (t.containsType(C.TRACK_TYPE_AUDIO) && !t.isTypeSupported(C.TRACK_TYPE_AUDIO, true))))
                    h.post(new Runnable() { public void run() { if (me == exo) switchToSystem(); } });
            }
        });
        exo.setMediaItem(m.build());
        exo.setPlayWhenReady(Hub.get().wantPlay);
        exo.prepare();
        applySeek();
    }

    private boolean waitLine(final ExoPlayer me) {
        long now = SystemClock.elapsedRealtime();
        if (lostAt == 0) lostAt = now;
        if (now - lostAt > WAIT_MS) return false;
        center.setText(stallText());
        h.postDelayed(new Runnable() { public void run() { if (me == exo) me.prepare(); } }, 4000);
        return true;
    }

    private String stallText() {
        return onLan(item.uri) ? "手机停止传送视频了\n请把手机上的投屏软件切回前台，会自动接着放" : "网络断了，正在重连…";
    }

    /** 视频是否由局域网里的手机转发。 */
    private static boolean onLan(String uri) {
        String host = String.valueOf(Uri.parse(uri).getHost());
        return host.matches("(10|192\\.168|172\\.(1[6-9]|2\\d|3[01]))\\..*");
    }

    /** 尽量多缓冲，手机短暂掉线时不卡；上限按可用内存定。 */
    private static LoadControl buffer() {
        long b = Math.max(24L << 20, Math.min(160L << 20, Runtime.getRuntime().maxMemory() / 3));
        return new DefaultLoadControl.Builder().setBufferDurationsMs(600000, 600000, 2500, 5000)
                .setTargetBufferBytes((int) b).setPrioritizeTimeOverSizeThresholds(false).build();
    }

    private static HttpDataSource.InvalidResponseCodeException refused(Throwable t) {
        for (; t != null; t = t.getCause())
            if (t instanceof HttpDataSource.InvalidResponseCodeException) return (HttpDataSource.InvalidResponseCodeException) t;
        return null;
    }

    private static String explain(HttpDataSource.InvalidResponseCodeException e) {
        int c = e.responseCode;
        String why = c == 401 || c == 403 ? "对方拒绝了投影仪的访问" : c == 404 || c == 410 ? "视频链接已失效"
                : c == 429 ? "请求太频繁，稍等再试" : c >= 500 ? "视频服务器出错" : "服务器没有给出视频";
        return why + "（错误 " + c + "，来自 " + e.dataSpec.uri.getHost() + "）";
    }

    /** 稍等一下再用下一种标识重试，从原来的进度继续。 */
    private void retry(final String kind) {
        long p = keep();
        release();
        Hub.get().pendingSeek = p;
        spin.setVisibility(View.VISIBLE);
        final int g = gen;
        h.postDelayed(new Runnable() { public void run() { open(kind, g); } }, 700L * agent);
    }

    private void switchTo(String kind) { long p = keep(); release(); Hub.get().pendingSeek = p; spin.setVisibility(View.VISIBLE); open(kind, gen); }

    private long keep() {
        long q = Hub.get().pendingSeek;
        return q >= 0 ? q : exo != null && exo.getCurrentPosition() > 0 ? exo.getCurrentPosition() : -1;
    }

    private void switchToSystem() {
        triedSys = true;
        Hub.get().pendingSeek = keep();
        release();
        spin.setVisibility(View.VISIBLE);
        view.setVisibility(View.GONE);
        sysView = new SurfaceView(this);
        root.addView(sysView, 0, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        final int g = gen;
        sysView.getHolder().addCallback(new SurfaceHolder.Callback() {
            public void surfaceCreated(SurfaceHolder sh) { if (g == gen && sys == null) openSystem(sh, g); }
            public void surfaceChanged(SurfaceHolder sh, int f, int w, int he) { }
            public void surfaceDestroyed(SurfaceHolder sh) { }
        });
    }

    private void openSystem(SurfaceHolder sh, final int g) {
        final MediaPlayer m = sys = new MediaPlayer();
        try {
            m.setDisplay(sh);
            m.setAudioStreamType(AudioManager.STREAM_MUSIC);
            m.setScreenOnWhilePlaying(true);
            Map<String, String> hd = new HashMap<>();
            if (item.uri.startsWith("http")) hd.put("User-Agent", AGENTS[agent]);
            m.setDataSource(this, Uri.parse(item.uri), hd);
            m.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                public void onVideoSizeChanged(MediaPlayer p, int w, int he) {
                    if (g != gen || sysView == null || w == 0 || he == 0) return;
                    float k = Math.min(root.getWidth() / (float) w, root.getHeight() / (float) he);
                    sysView.setLayoutParams(new FrameLayout.LayoutParams(Math.round(w * k), Math.round(he * k), Gravity.CENTER));
                }
            });
            m.setOnPreparedListener(new MediaPlayer.OnPreparedListener() { public void onPrepared(MediaPlayer p) {
                if (g != gen) return;
                sysReady = true;
                applySeek();
                if (Hub.get().wantPlay) p.start();
            } });
            m.setOnCompletionListener(new MediaPlayer.OnCompletionListener() { public void onCompletion(MediaPlayer p) { if (g == gen) ended(); } });
            m.setOnErrorListener(new MediaPlayer.OnErrorListener() { public boolean onError(MediaPlayer p, int a, int b) {
                if (g == gen) systemFailed();
                return true;
            } });
            m.prepareAsync();
        } catch (Exception e) { systemFailed(); }
    }

    /** 系统播放器也不行：回到 ExoPlayer，能放出画面或声音中的一样也好；再失败就报错。 */
    private void systemFailed() {
        release();
        spin.setVisibility(View.VISIBLE);
        open(triedHls ? "hls" : "file", gen);
    }

    private void openImage(final int g) {
        picture = true;
        view.setVisibility(View.GONE);
        final String url = item.uri;
        final int max = Math.max(1280, Math.max(root.getWidth(), root.getHeight()));
        new Thread(new Runnable() { public void run() {
            Bitmap b = null;
            try { b = decode(url, max); } catch (Throwable ignored) { }
            final Bitmap r = b;
            h.post(new Runnable() { public void run() {
                if (g != gen) return;
                if (r == null) { failed("这张图片打不开"); return; }
                image.setImageBitmap(r);
                image.setVisibility(View.VISIBLE);
                spin.setVisibility(View.GONE);
                bar.setVisibility(View.GONE);
                Hub.get().report(Renderer.PLAYING, 0, 0);
            } });
        } }).start();
    }

    private Bitmap decode(String url, int max) throws IOException {
        File f;
        if (url.startsWith("content:")) try (InputStream in = getContentResolver().openInputStream(Uri.parse(url))) { return BitmapFactory.decodeStream(in); }
        boolean tmp = !url.startsWith("file:");
        if (tmp) {
            f = File.createTempFile("img", null, getCacheDir());
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", UA);
            try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(f)) {
                byte[] b = new byte[65536];
                int n;
                long total = 0;
                while ((n = in.read(b)) > 0 && (total += n) < (100L << 20)) o.write(b, 0, n);
            }
        } else f = new File(Uri.parse(url).getPath());
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            o.inSampleSize = 1;
            while (Math.max(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= max) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
            int r = new android.media.ExifInterface(f.getPath()).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
            int deg = r == 6 ? 90 : r == 3 ? 180 : r == 8 ? 270 : 0;
            if (b != null && deg != 0) {
                Matrix m = new Matrix();
                m.postRotate(deg);
                b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            }
            return b;
        } finally { if (tmp) f.delete(); }
    }

    private void ended() {
        Hub.get().stop();
    }

    private void failed(String msg) {
        release();
        Hub.get().fail(msg);
        spin.setVisibility(View.GONE);
        center.setText(msg);
        final int g = gen;
        h.postDelayed(new Runnable() { public void run() { if (g == gen && !Hub.get().wantPlay) close(false); } }, 8000);
    }

    private void release() {
        gen++;
        picture = false;
        image.setVisibility(View.GONE);
        image.setImageBitmap(null);
        if (exo != null) { ExoPlayer e = exo; exo = null; view.setPlayer(null); e.release(); }
        if (sys != null) { MediaPlayer m = sys; sys = null; sysReady = false; try { m.release(); } catch (Exception ignored) { } }
        if (sysView != null) { root.removeView(sysView); sysView = null; }
    }

    // ---------- 界面与遥控器 ----------

    private final Runnable tick = new Runnable() { public void run() {
        Hub hub = Hub.get();
        long p = 0, d = 0;
        String s = null;
        if (exo != null) {
            p = exo.getCurrentPosition();
            d = exo.getDuration() == C.TIME_UNSET ? 0 : exo.getDuration();
            int st = exo.getPlaybackState();
            if (st == Player.STATE_BUFFERING) s = hub.wantPlay ? Renderer.TRANSITIONING : Renderer.PAUSED;
            else if (st == Player.STATE_READY) s = exo.getPlayWhenReady() ? Renderer.PLAYING : Renderer.PAUSED;
            else if (st == Player.STATE_IDLE && lostAt > 0) s = hub.wantPlay ? Renderer.TRANSITIONING : Renderer.PAUSED;
            boolean stuck = st == Player.STATE_BUFFERING || lostAt > 0;
            if (st != Player.STATE_BUFFERING) stallAt = 0;
            else if (stallAt == 0) stallAt = SystemClock.elapsedRealtime();
            else if (played && SystemClock.elapsedRealtime() - stallAt > 6000) center.setText(stallText());
            spin.setVisibility(stuck && center.length() == 0 ? View.VISIBLE : View.GONE);
        } else if (sys != null && sysReady) {
            p = sys.getCurrentPosition();
            d = sys.getDuration();
            s = sys.isPlaying() ? Renderer.PLAYING : Renderer.PAUSED;
            spin.setVisibility(View.GONE);
        }
        if (s != null) {
            hub.wantPlay = !s.equals(Renderer.PAUSED);
            hub.report(s, p, d);
        }
        progress.setProgress(d > 0 ? (int) (p * 1000 / d) : 0);
        time.setText((Renderer.PAUSED.equals(s) ? "已暂停  " : "") + Xml.time(p) + (d > 0 ? " / " + Xml.time(d) : ""));
        if (SystemClock.elapsedRealtime() > barUntil) bar.setVisibility(View.GONE);
        h.postDelayed(this, 400);
    } };

    private void showBar(long ms) {
        barUntil = SystemClock.elapsedRealtime() + ms;
        if (!picture) bar.setVisibility(View.VISIBLE);
    }

    private void toggle() {
        Hub hub = Hub.get();
        if (hub.state().equals(Renderer.PAUSED)) hub.play(); else hub.pause();
    }

    private void jump(long ms) {
        Hub hub = Hub.get();
        long d = hub.duration();
        if (d <= 0) return;
        hub.seek(Math.max(0, Math.min(d - 1000, hub.position() + ms)));
    }

    @Override public boolean onKeyDown(int k, KeyEvent e) {
        AudioManager a = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_SPACE: case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (e.getRepeatCount() == 0) toggle();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY: Hub.get().play(); return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: Hub.get().pause(); return true;
            case KeyEvent.KEYCODE_MEDIA_STOP: Hub.get().stop(); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_MEDIA_REWIND: jump(e.getRepeatCount() > 5 ? -30000 : -10000); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: jump(e.getRepeatCount() > 5 ? 30000 : 10000); return true;
            case KeyEvent.KEYCODE_DPAD_UP: a.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: a.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); return true;
        }
        return super.onKeyDown(k, e);
    }

    @Override protected void onStop() { super.onStop(); if (!isFinishing()) close(true); }

    @Override protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        release();
        Hub.get().detach(this, true);
        super.onDestroy();
    }
}
