package com.toupingbox.receiver;

import android.app.Application;
import android.content.Context;
import android.os.Build;

public class App extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Hub.init(this);
        // Android 7.0 及更早缺少常见的新根证书，4.4 还默认不开 TLS 1.2，很多 https 视频会打不开
        if (Build.VERSION.SDK_INT <= 24) OldTls.install(this);
        CastService.start(this);
    }

    /** 用遥控器时，安卓 8 以上会给有焦点的控件盖一层浅色；播放画面上不能有。 */
    static void noFocusTint(android.view.View v) {
        if (Build.VERSION.SDK_INT < 26) return;
        v.setDefaultFocusHighlightEnabled(false);
        if (v instanceof android.view.ViewGroup) for (int i = 0; i < ((android.view.ViewGroup) v).getChildCount(); i++) noFocusTint(((android.view.ViewGroup) v).getChildAt(i));
    }

    static android.content.SharedPreferences prefs(Context c) { return c.getSharedPreferences("cast", MODE_PRIVATE); }
}
