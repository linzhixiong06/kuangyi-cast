package com.toupingbox.receiver;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.widget.Toast;

/** 文件管理器里“用狂医投屏打开”本地影片、音乐。 */
public class OpenActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Uri u = getIntent().getData();
        if (u == null) { finish(); return; }
        // file:// 开头的（U 盘、硬盘）需要读取存储空间的权限
        if ("file".equals(u.getScheme()) && Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 1);
        else open(u);
    }

    @Override public void onRequestPermissionsResult(int c, String[] p, int[] g) {
        if (g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) open(getIntent().getData());
        else { Toast.makeText(this, "没有读取文件的权限，打不开这个视频", Toast.LENGTH_LONG).show(); finish(); }
    }

    private void open(final Uri u) {
        String type = getIntent().getType();
        final Hub h = Hub.get();
        h.setUri(u.toString(), name(u), type == null ? "" : type, "");
        h.play();
        // 等播放界面起来再退出，否则临时读取权限会先失效
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() { public void run() { finish(); } }, 1500);
    }

    private String name(Uri u) {
        if ("content".equals(u.getScheme())) try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) { }
        String s = u.getLastPathSegment();
        return s == null ? "" : s;
    }
}
