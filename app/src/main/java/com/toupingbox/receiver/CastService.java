package com.toupingbox.receiver;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import com.toupingbox.receiver.core.*;
import com.toupingbox.receiver.core.HttpServer.*;
import java.io.*;
import java.net.URLDecoder;
import java.util.*;
import org.json.JSONObject;

/** 常驻服务：保持设备能被搜到，并处理 DLNA 和网页请求。 */
public class CastService extends Service implements Handler {
    static volatile int port;
    static volatile String startError = "";
    private HttpServer http;
    private Ssdp ssdp;
    private Dlna dlna;
    static AirPlayServer airplay;
    private PhoneServer phone;
    private volatile int phonePort;
    private WifiManager.MulticastLock mlock;
    private WifiManager.WifiLock wlock;
    private volatile File uploading, uploaded;

    static void start(Context c) {
        Intent i = new Intent(c, CastService.class);
        try { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i); } catch (Exception ignored) { }
    }

    static String name(Context c) {
        SharedPreferences p = App.prefs(c);
        String n = p.getString("name", null);
        if (n == null) {
            n = "投影仪-" + (1000 + new Random().nextInt(9000));
            p.edit().putString("name", n).apply();
        }
        return n;
    }

    @Override public IBinder onBind(Intent i) { return null; }
    @Override public int onStartCommand(Intent i, int f, int id) { return START_STICKY; }

    @Override public void onCreate() {
        super.onCreate();
        Hub.init(this);
        Mirror.init(this);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(
                    new NotificationChannel("cast", "投屏接收", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, "cast");
        } else b = new Notification.Builder(this);
        startForeground(1, b.setSmallIcon(R.drawable.ic_stat).setContentTitle("狂医投屏正在运行").setContentText(name(this))
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, HomeActivity.class),
                        Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0)).build());

        WifiManager w = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (w != null) try {
            mlock = w.createMulticastLock("cast");
            mlock.acquire();
            wlock = w.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "cast");
            wlock.acquire();
        } catch (RuntimeException ignored) { }

        SharedPreferences p = App.prefs(this);
        String id = p.getString("uuid", null);
        if (id == null) p.edit().putString("uuid", id = UUID.randomUUID().toString()).apply();
        File[] old = dir().listFiles();
        if (old != null) for (File f : old) f.delete();
        try {
            dlna = new Dlna(Hub.get(), "uuid:" + id, name(this));
            http = new HttpServer(8090, this);
            http.start();
            port = http.port();
            dlna.start();
            ssdp = new Ssdp("uuid:" + id, port);
            ssdp.start();
            phone = new PhoneServer(this);
            phonePort = phone.port();
        } catch (IOException e) { startError = String.valueOf(e.getMessage()); }
        airplay = new AirPlayServer(this);
        airplay.start();
    }

    @Override public void onDestroy() {
        if (ssdp != null) ssdp.stop();
        if (dlna != null) dlna.stop();
        if (http != null) http.stop();
        if (phone != null) phone.stop();
        if (airplay != null) airplay.shutdown();
        if (mlock != null && mlock.isHeld()) mlock.release();
        if (wlock != null && wlock.isHeld()) wlock.release();
        super.onDestroy();
    }

    /** 上传缓存放在剩余空间更大的位置。 */
    private File dir() {
        File a = new File(getCacheDir(), "up"), e = getExternalCacheDir();
        File b = e == null ? a : new File(e, "up");
        a.mkdirs();
        b.mkdirs();
        return b.isDirectory() && b.getUsableSpace() > a.getUsableSpace() ? b : a;
    }

    // ---------- HTTP ----------

    @Override public Response handle(Request r) throws Exception {
        Response d = dlna.handle(r);
        if (d != null) return d;
        switch (r.path) {
            case "/": return new Response(200, "text/html; charset=utf-8", asset("index.html")).with("Cache-Control", "no-cache");
            case "/icon.png": return new Response(200, "image/png", asset("icon.png"));
            case "/api/status": return json(status());
        }
        if (!r.path.startsWith("/api/")) return Response.text(404, "text/plain", "not found");
        // 自定义请求头让别的网站无法借用户浏览器偷偷控制投影仪
        if (!"1".equals(r.header("x-cast")) || r.method.equals("GET")) return Response.text(403, "text/plain", "forbidden");
        Hub h = Hub.get();
        Map<String, String> q = form(r.path.equals("/api/upload") || r.path.equals("/api/apk") ? r.query : r.text());
        switch (r.path) {
            case "/api/play": {
                String u = value(q, "url").trim();
                if (!u.matches("(?i)https?://\\S+")) return err("请填写 http 或 https 开头的视频链接");
                h.setUri(u, value(q, "title"), "", "");
                h.play();
                return json(status());
            }
            case "/api/cmd":
                switch (value(q, "c")) {
                    case "play": h.play(); break;
                    case "pause": h.pause(); break;
                    case "stop": h.stop(); break;
                    case "seek": h.seek(Math.max(0, Long.parseLong(value(q, "v")))); break;
                    case "volume": h.setVolume(Math.max(0, Math.min(100, Integer.parseInt(value(q, "v"))))); break;
                }
                return json(status());
            case "/api/name": {
                String n = value(q, "name").trim();
                if (n.isEmpty() || n.length() > 30) return err("名称需要 1 到 30 个字");
                App.prefs(this).edit().putString("name", n).apply();
                dlna.setName(n);
                airplay.restart();
                return json(status());
            }
            case "/api/quality":
                Mirror.setLow("720".equals(value(q, "v")));
                airplay.restart();
                return json(status());
            case "/api/apk": return apk(r);
            case "/api/upload": return upload(r, value(q, "name"), value(q, "type"));
        }
        return Response.text(404, "text/plain", "not found");
    }

    private Response upload(Request r, String name, String type) throws Exception {
        if (r.length <= 0) return err("文件是空的");
        synchronized (this) {
            if (uploading != null) return err("正在接收另一个文件，请稍等");
            uploading = new File(dir(), "f" + System.currentTimeMillis());
        }
        File f = uploading;
        boolean ok = false;
        try {
            if (uploaded != null) { Hub.get().stop(); uploaded.delete(); uploaded = null; }
            if (f.getParentFile().getUsableSpace() < r.length + (50L << 20)) return err("投影仪剩余空间不够，放不下这个文件");
            long left = r.length;
            try (OutputStream o = new FileOutputStream(f)) {
                byte[] b = new byte[65536];
                int n;
                while (left > 0 && (n = r.body.read(b)) > 0) { o.write(b, 0, n); left -= n; }
            }
            if (left > 0) return err("传输中断");
            ok = true;
            uploaded = f;
            Hub.get().setUri(Uri.fromFile(f).toString(), name, type, "");
            Hub.get().play();
            return json(status());
        } finally {
            if (!ok) f.delete();
            uploading = null;
        }
    }

    private Response apk(Request r) throws Exception {
        if (r.length <= 0) return err("文件是空的");
        synchronized (this) {
            if (uploading != null) return err("正在接收另一个文件，请稍等");
            uploading = new File(dir(), "app.apk");
        }
        File f = uploading;
        boolean ok = false;
        try {
            if (f.getParentFile().getUsableSpace() < r.length * 2 + (50L << 20)) return err("投影仪剩余空间不够");
            long left = r.length;
            try (OutputStream o = new FileOutputStream(f)) {
                byte[] b = new byte[65536];
                int n;
                while (left > 0 && (n = r.body.read(b)) > 0) { o.write(b, 0, n); left -= n; }
            }
            if (left > 0) return err("传输中断，没有安装");
            String m;
            try { m = Installer.open(this, f); } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
            ok = true;
            return Response.text(200, "text/plain; charset=utf-8", m);
        } finally {
            if (!ok) f.delete();
            uploading = null;
        }
    }

    private JSONObject status() throws Exception {
        Hub h = Hub.get();
        return new JSONObject().put("name", name(this)).put("app", "TouPingBox").put("mirrorPort", phonePort).put("p720", Mirror.low(this)).put("mirroring", Mirror.active()).put("mirrorInfo", Mirror.info()).put("state", h.state()).put("title", h.title()).put("error", h.error())
                .put("position", h.position()).put("duration", h.duration()).put("volume", h.volume());
    }

    private static Response json(JSONObject o) { return Response.text(200, "application/json; charset=utf-8", o.toString()).with("Cache-Control", "no-store"); }
    private static Response err(String m) { return Response.text(400, "text/plain; charset=utf-8", m); }
    private static String value(Map<String, String> m, String k) { String v = m.get(k); return v == null ? "" : v; }

    private static Map<String, String> form(String s) throws IOException {
        Map<String, String> m = new HashMap<>();
        for (String p : s.split("&")) {
            int i = p.indexOf('=');
            if (i > 0) m.put(URLDecoder.decode(p.substring(0, i), "UTF-8"), URLDecoder.decode(p.substring(i + 1), "UTF-8"));
        }
        return m;
    }

    private byte[] asset(String n) throws IOException {
        try (InputStream in = getAssets().open(n)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int k;
            while ((k = in.read(b)) > 0) o.write(b, 0, k);
            return o.toByteArray();
        }
    }
}
