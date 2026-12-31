package com.toupingbox.receiver;

import android.app.Activity;
import android.content.Intent;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.toupingbox.receiver.core.Net;
import java.util.*;

/** 待机界面：显示设备名、地址和二维码。 */
public class HomeActivity extends Activity {
    private final Handler h = new Handler();
    private TextView name, addr, note;
    private ImageView qr;
    private Button allow;
    private String shown = "";
    private float u;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // 按屏幕高度取比例，投影仪报告的 dpi 往往不准
        Point s = new Point();
        getWindowManager().getDefaultDisplay().getSize(s);
        u = Math.min(s.x / 960f, s.y / 540f);

        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(0xFF111A22);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(px(64), px(36), px(64), px(36));
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        root.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
        text(left, "在手机上选择这台设备", 20, 0xFFA9B8C6, 0);
        name = text(left, "", 46, 0xFFF2B84B, 4);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        text(left, "iPad 整屏：控制中心 → 屏幕镜像 → 选上面的名称", 19, 0xFFEEF3F7, 18);
        text(left, "安卓整屏：手机装“狂医投屏发送”，打开后点设备名", 19, 0xFFEEF3F7, 8);
        text(left, "视频 App：点投屏按钮，选上面的名称", 19, 0xFFEEF3F7, 8);
        text(left, "传文件、视频链接：扫右边的码，或在浏览器打开：", 19, 0xFFEEF3F7, 10);
        addr = text(left, "", 28, 0xFFFFFFFF, 6);
        note = text(left, "", 17, 0xFFFF9C80, 18);
        Button files = new Button(this);
        files.setText("播放硬盘 / U 盘里的影片");
        files.setTextColor(0xFFFFFFFF);
        files.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(18));
        files.setBackgroundResource(R.drawable.btn);
        files.setPadding(px(20), px(8), px(20), px(8));
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(-2, -2);
        fp.topMargin = px(8);
        left.addView(files, fp);
        files.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { startActivity(new Intent(HomeActivity.this, FilesActivity.class)); } });
        allow = new Button(this);
        allow.setText("允许投屏时自动弹出画面");
        allow.setTextColor(0xFFFFFFFF);
        allow.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(18));
        allow.setBackgroundResource(R.drawable.btn);
        allow.setPadding(px(20), px(8), px(20), px(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = px(10);
        left.addView(allow, lp);
        allow.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))); }
            catch (Exception e) { Toast.makeText(HomeActivity.this, "这台投影仪没有这个设置，投屏前保持本界面打开即可", Toast.LENGTH_LONG).show(); }
        } });
        text(left, "开源项目：github.com/linzhixiong06/kuangyi-cast", 14, 0xFF7F91A1, 18);
        text(left, "狂医投屏 " + version() + "    本机系统：Android " + Build.VERSION.RELEASE + "（API " + Build.VERSION.SDK_INT + "）", 14, 0xFF7F91A1, 4);
        qr = new ImageView(this);
        LinearLayout.LayoutParams q = new LinearLayout.LayoutParams(px(230), px(230));
        q.leftMargin = px(40);
        root.addView(qr, q);
        setContentView(root);
    }

    private String version() { try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return ""; } }
    private int px(float v) { return Math.round(v * u); }

    private TextView text(LinearLayout p, String t, int size, int color, int top) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextColor(color);
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(size));
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.topMargin = px(top);
        p.addView(v, l);
        return v;
    }

    private final Runnable tick = new Runnable() { public void run() {
        String ip = Net.mainIp();
        name.setText(CastService.name(HomeActivity.this));
        String url = ip == null || CastService.port == 0 ? "" : "http://" + ip + ":" + CastService.port;
        if (!url.equals(shown)) {
            shown = url;
            qr.setImageBitmap(url.isEmpty() ? null : code(url));
        }
        addr.setText(url.isEmpty() ? "—" : url);
        boolean need = Build.VERSION.SDK_INT >= 29 && !Settings.canDrawOverlays(HomeActivity.this);
        allow.setVisibility(need ? View.VISIBLE : View.GONE);
        String e = Hub.get().error();
        String ae = CastService.airplay == null ? "" : CastService.airplay.error;
        note.setText(ip == null ? "没有连上网络，请先在投影仪设置里连接 Wi-Fi" : !CastService.startError.isEmpty() ? "启动失败：" + CastService.startError
                : !ae.isEmpty() ? "iPad 镜像没有启动：" + ae : !e.isEmpty() ? "上次播放失败：" + e : need ? "没有这项权限时，投屏前要保持本界面打开" : "");
        h.postDelayed(this, 2000);
    } };

    private Bitmap code(String s) {
        try {
            Map<EncodeHintType, Object> o = new HashMap<>();
            o.put(EncodeHintType.MARGIN, 2);
            BitMatrix m = new QRCodeWriter().encode(s, BarcodeFormat.QR_CODE, 460, 460, o);
            int w = m.getWidth(), t = m.getHeight();
            int[] p = new int[w * t];
            for (int i = 0; i < p.length; i++) p[i] = m.get(i % w, i / w) ? 0xFF000000 : 0xFFFFFFFF;
            return Bitmap.createBitmap(p, w, t, Bitmap.Config.RGB_565);
        } catch (Exception e) { return null; }
    }

    @Override protected void onResume() { super.onResume(); CastService.start(this); tick.run(); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(tick); }
}
