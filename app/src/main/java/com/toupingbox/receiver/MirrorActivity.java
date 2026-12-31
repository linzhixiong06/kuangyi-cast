package com.toupingbox.receiver;

import android.app.Activity;
import android.graphics.*;
import android.os.*;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;

/** 镜像全屏窗口。确认键切换画面比例，上键显示运行状态，返回键断开。 */
public class MirrorActivity extends Activity implements SurfaceHolder.Callback {
    private static final String[] MODES = {"铺满（裁掉多出的边）", "完整（保留黑边）", "拉伸（画面会变宽）"};
    private final Handler h = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private SurfaceView view;
    private TextView tip, stat;
    private Surface surface;
    private int mode;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        mode = App.prefs(this).getInt("fit", 0);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        view = new SurfaceView(this);
        view.getHolder().addCallback(this);
        root.addView(view, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        tip = label(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 22);
        stat = label(Gravity.TOP | Gravity.LEFT, 15);
        App.noFocusTint(root);
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int bo, int ol, int ot, int or, int ob) { if (r - l != or - ol || bo - t != ob - ot) h.post(new Runnable() { public void run() { relayout(); } }); }
        });
        Mirror.screen = this;
        attach();
        if (Mirror.active()) tip("确认键：换画面比例    上键：看运行状态    返回键：断开");
        else waitOrClose();
    }

    private TextView label(int g, int size) {
        Point s = new Point();
        getWindowManager().getDefaultDisplay().getSize(s);
        float u = Math.min(s.x / 960f, s.y / 540f);
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * u);
        t.setBackgroundColor(0xB0000000);
        int p = Math.round(12 * u);
        t.setPadding(p * 2, p, p * 2, p);
        t.setVisibility(View.GONE);
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(-2, -2, g);
        l.setMargins(p * 2, p * 2, p * 2, p * 2);
        root.addView(t, l);
        return t;
    }

    private final Runnable close = new Runnable() { public void run() { if (!Mirror.active()) finish(); } };
    private final Runnable hide = new Runnable() { public void run() { tip.setVisibility(View.GONE); } };
    private final Runnable stats = new Runnable() { public void run() { stat.setText(Mirror.info()); h.postDelayed(this, 1000); } };

    void attach() {
        h.removeCallbacks(close);
        MirrorDecoder d = Mirror.decoder();
        if (d != null && surface != null) d.setSurface(surface);
        relayout();
    }

    /** 断开后留几秒，方便马上重连。 */
    void waitOrClose() {
        tip("已断开，可以马上重新连接");
        h.removeCallbacks(close);
        h.postDelayed(close, 4000);
    }

    void tip(String t) {
        tip.setText(t);
        tip.setVisibility(View.VISIBLE);
        h.removeCallbacks(hide);
        h.postDelayed(hide, 6000);
    }

    void relayout() {
        int rw = root.getWidth(), rh = root.getHeight(), w = Mirror.w, he = Mirror.h;
        if (rw == 0 || w == 0 || he == 0) return;
        float a = rw / (float) w, b = rh / (float) he;
        int vw = rw, vh = rh;
        // 竖屏画面铺满会裁掉太多，始终完整显示
        if (mode == 1 || (w < he && mode == 0)) { float k = Math.min(a, b); vw = Math.round(w * k); vh = Math.round(he * k); }
        else if (mode == 0) { float k = Math.max(a, b); vw = Math.round(w * k); vh = Math.round(he * k); }
        FrameLayout.LayoutParams l = (FrameLayout.LayoutParams) view.getLayoutParams();
        if (l.width == vw && l.height == vh) return;
        l = new FrameLayout.LayoutParams(vw, vh, Gravity.CENTER);
        // FrameLayout 会把超出父容器的子控件限制住，用负边距放开
        l.leftMargin = l.rightMargin = Math.min(0, (rw - vw) / 2);
        l.topMargin = l.bottomMargin = Math.min(0, (rh - vh) / 2);
        view.setLayoutParams(l);
    }

    @Override public void surfaceCreated(SurfaceHolder s) { surface = s.getSurface(); attach(); }
    @Override public void surfaceChanged(SurfaceHolder s, int f, int w, int he) { }
    @Override public void surfaceDestroyed(SurfaceHolder s) {
        surface = null;
        MirrorDecoder d = Mirror.decoder();
        if (d != null) d.setSurface(null);
    }

    @Override public boolean onKeyDown(int k, KeyEvent e) {
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                mode = (mode + 1) % 3;
                App.prefs(this).edit().putInt("fit", mode).apply();
                relayout();
                tip("画面：" + MODES[mode]);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_MENU:
                boolean on = stat.getVisibility() != View.VISIBLE;
                stat.setVisibility(on ? View.VISIBLE : View.GONE);
                h.removeCallbacks(stats);
                if (on) stats.run();
                return true;
        }
        return super.onKeyDown(k, e);
    }

    @Override protected void onStop() { super.onStop(); if (!isChangingConfigurations()) { Mirror.userStop(); finish(); } }

    @Override protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        if (Mirror.screen == this) Mirror.screen = null;
        super.onDestroy();
    }
}
