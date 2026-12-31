package com.toupingbox.sender;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.*;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.util.List;

public class MainActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView state, hint;
    private LinearLayout list;
    private Button stop, search;
    private Lan.Device chosen, apkTo;
    private android.net.Uri shared;
    private boolean sending;
    private boolean searching;
    private Switch dim;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(0xFF111A22);
        sc.setFitsSystemWindows(true);
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(dp(20), dp(24), dp(20), dp(32));
        sc.addView(r);
        text(r, "投到投影仪", 28, 0xFFFFFFFF, 0).setTypeface(Typeface.DEFAULT_BOLD);
        state = text(r, "", 17, 0xFFF2B84B, 8);
        stop = button(r, "停止投影", true);
        stop.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { startService(new Intent(MainActivity.this, SendService.class).setAction("stop")); } });
        text(r, "选择投影仪", 18, 0xFFA9B8C6, 24);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        r.addView(list);
        hint = text(r, "", 15, 0xFFA9B8C6, 10);
        search = button(r, "重新搜索", false);
        search.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { search(); } });
        text(r, "搜不到时，填投影仪屏幕上显示的地址：", 15, 0xFFA9B8C6, 24);
        final EditText ip = new EditText(this);
        ip.setHint("例如 192.168.1.2");
        ip.setTextColor(0xFFFFFFFF);
        ip.setHintTextColor(0xFF7F91A1);
        ip.setSingleLine();
        ip.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        ip.setText(prefs().getString("ip", ""));
        r.addView(ip);
        Button go = button(r, "连接这个地址", false);
        go.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,3}(?:\\.\\d{1,3}){3})(?::(\\d+))?").matcher(ip.getText());
            if (!m.find()) { hint.setText("请填写像 192.168.1.2 这样的地址"); return; }
            final String host = m.group(1);
            final int port = m.group(2) == null ? 8090 : Integer.parseInt(m.group(2));
            prefs().edit().putString("ip", host).apply();
            hint.setText("正在连接 " + host + " …");
            new Thread(new Runnable() { public void run() {
                final Lan.Device d = Lan.ask(MainActivity.this, host, port);
                h.post(new Runnable() { public void run() {
                    if (d == null) hint.setText("连不上这个地址。请确认投影仪上的“狂医投屏”是 2.0 或更新的版本，并且在同一个 Wi-Fi");
                    else { hint.setText(""); list.removeAllViews(); add(d); }
                } });
            } }).start();
        } });
        dim = new Switch(this);
        dim.setText("省电：投影时把手机屏幕调到最暗");
        dim.setTextColor(0xFFFFFFFF);
        dim.setTextSize(17);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, dp(52));
        dl.topMargin = dp(20);
        r.addView(dim, dl);
        dim.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            boolean on = dim.isChecked();
            prefs().edit().putBoolean("dim", on).apply();
            if (!on) Dim.off(MainActivity.this);
            else if (!android.provider.Settings.System.canWrite(MainActivity.this)) {
                Toast.makeText(MainActivity.this, "请允许“修改系统设置”，再返回这里", Toast.LENGTH_LONG).show();
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.parse("package:" + getPackageName())));
            } else if (SendService.running) Dim.on(MainActivity.this);
        } });
        text(r, "投影时会把手机的画面和声音传过去，手机本身会静音，停止后恢复。横过来拿手机可以铺得更满。有版权保护的影视 App 会显示黑屏或没有声音。", 14, 0xFF7F91A1, 28);
        String ver = "";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) { }
        TextView link = text(r, "狂医投屏发送 " + ver + "\n开源项目：github.com/linzhixiong06/kuangyi-cast", 14, 0xFFF2B84B, 20);
        link.setPadding(0, dp(10), 0, dp(10));
        link.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            try { startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/linzhixiong06/kuangyi-cast"))); } catch (ActivityNotFoundException ignored) { }
        } });
        setContentView(sc);
        if (b == null) take(getIntent());
        search();
    }

    private SharedPreferences prefs() { return getSharedPreferences("s", 0); }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(LinearLayout p, String s, int size, int color, int top) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.topMargin = dp(top);
        p.addView(t, l);
        return t;
    }

    private Button button(LinearLayout p, String s, boolean main) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(17);
        b.setTextColor(main ? 0xFF1B1300 : 0xFFFFFFFF);
        GradientDrawable g = new GradientDrawable();
        g.setColor(main ? 0xFFF2B84B : 0xFF2C3A47);
        g.setCornerRadius(dp(10));
        b.setBackground(g);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, dp(52));
        l.topMargin = dp(12);
        p.addView(b, l);
        return b;
    }

    private void search() {
        if (searching) return;
        searching = true;
        hint.setText("正在搜索…");
        search.setEnabled(false);
        new Thread(new Runnable() { public void run() {
            final List<Lan.Device> found = Lan.search(MainActivity.this);
            h.post(new Runnable() { public void run() {
                searching = false;
                search.setEnabled(true);
                list.removeAllViews();
                for (Lan.Device d : found) add(d);
                hint.setText(found.isEmpty() ? "没有找到。请确认投影仪已打开“狂医投屏”，手机连的是同一个 Wi-Fi" : "");
            } });
        } }).start();
    }

    private void add(final Lan.Device d) {
        button(list, "投屏到 " + d.name, true).setOnClickListener(new View.OnClickListener() { public void onClick(View v) { choose(d); } });
        button(list, shared == null ? "给 " + d.name + " 装软件（传 APK）" : "把这个安装包装到 " + d.name, false).setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (sending) { hint.setText("正在传上一个安装包，请稍等"); return; }
            apkTo = d;
            if (shared != null) { sendApk(shared); return; }
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/vnd.android.package-archive", "application/octet-stream"}), 3);
        } });
    }

    private void sendApk(final android.net.Uri u) {
        final Lan.Device d = apkTo;
        sending = true;
        hint.setText("准备传输…");
        new Thread(new Runnable() { public void run() {
            String m;
            try { m = Lan.sendApk(MainActivity.this, d, u, new Lan.Progress() { public void at(final int k) { h.post(new Runnable() { public void run() { if (sending) hint.setText(k < 100 ? "正在传到投影仪 " + k + "%" : "已传完，投影仪正在检查…"); } }); } }); }
            catch (Exception e) { m = "没有传成功：" + e.getMessage(); }
            final String t = m;
            h.post(new Runnable() { public void run() { sending = false; hint.setText(t); } });
        } }).start();
    }

    /** 从文件管理器“分享”安装包进来。 */
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); take(i); search(); }
    private void take(Intent i) {
        if (i == null || !Intent.ACTION_SEND.equals(i.getAction())) return;
        shared = i.getParcelableExtra(Intent.EXTRA_STREAM);
        if (shared != null) Toast.makeText(this, "请选择要装到哪台投影仪", Toast.LENGTH_LONG).show();
    }

    private void choose(Lan.Device d) {
        chosen = d;
        java.util.ArrayList<String> need = new java.util.ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (need.isEmpty()) ask(); else requestPermissions(need.toArray(new String[0]), 1);
    }

    @Override public void onRequestPermissionsResult(int c, String[] p, int[] g) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) hint.setText("没有“录音”权限，只能传画面，不能传声音");
        if (chosen != null) ask();
    }

    private void ask() {
        MediaProjectionManager m = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(Build.VERSION.SDK_INT >= 34 ? m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) : m.createScreenCaptureIntent(), 2);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == 3) { if (res == RESULT_OK && data != null && data.getData() != null && apkTo != null) sendApk(data.getData()); return; }
        if (req != 2 || chosen == null) return;
        if (res != RESULT_OK || data == null) { hint.setText("没有允许录制屏幕，投影未开始"); return; }
        startForegroundService(new Intent(this, SendService.class).setAction("start").putExtra("data", data).putExtra("host", chosen.host).putExtra("port", chosen.port).putExtra("name", chosen.name));
    }

    private final Runnable tick = new Runnable() { public void run() {
        String s = SendService.status;
        state.setText(s.isEmpty() ? "未投影" : s);
        stop.setVisibility(SendService.running ? View.VISIBLE : View.GONE);
        h.postDelayed(this, 500);
    } };
    @Override protected void onResume() { super.onResume(); if (!SendService.running) Dim.off(this); dim.setChecked(Dim.wanted(this)); tick.run(); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(tick); }
    @Override protected void onDestroy() { h.removeCallbacksAndMessages(null); super.onDestroy(); }
}
