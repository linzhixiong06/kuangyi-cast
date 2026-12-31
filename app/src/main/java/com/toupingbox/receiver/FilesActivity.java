package com.toupingbox.receiver;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;

/** 浏览 U 盘、硬盘和机身里的影片，遥控器上下键选、确定键播放。 */
public class FilesActivity extends Activity {
    private static final String TYPES = "(?i).*\\.(mp4|m4v|mov|mkv|webm|ts|m2ts|mts|flv|avi|mpg|mpeg|vob|3gp|wmv|rmvb|mp3|m4a|flac|wav|aac|ogg|ac3|dts)";
    private final List<File> roots = new ArrayList<>(), rows = new ArrayList<>();
    private File dir;          // null = 选盘
    private TextView title;
    private ListView list;
    private float u;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        android.graphics.Point s = new android.graphics.Point();
        getWindowManager().getDefaultDisplay().getSize(s);
        u = Math.min(s.x / 960f, s.y / 540f);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF111A22);
        root.setPadding(px(64), px(32), px(64), px(20));
        title = row("", 26, 0xFFF2B84B);
        root.addView(title);
        list = new ListView(this);
        list.setDivider(null);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> a, View v, int i, long id) { pick(rows.get(i)); }
        });
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 1);
        else start();
    }

    @Override public void onRequestPermissionsResult(int c, String[] p, int[] g) {
        if (g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) start();
        else { Toast.makeText(this, "没有读取文件的权限，看不到硬盘里的影片", Toast.LENGTH_LONG).show(); finish(); }
    }

    private void start() {
        roots.clear();
        // 从“每个盘里本 App 的目录”倒推出盘的根目录，机身存储排第一
        for (File f : getExternalFilesDirs(null)) {
            if (f == null) continue;
            int i = f.getPath().indexOf("/Android/data/");
            if (i > 0) add(new File(f.getPath().substring(0, i)));
        }
        // 有的投影仪把 U 盘挂在别处
        for (String base : new String[]{"/storage", "/mnt/media_rw", "/mnt/usb", "/mnt/usbhost"}) {
            File[] l = new File(base).listFiles();
            if (l != null) for (File f : l) if (!f.getName().matches("emulated|self|enc_emulated|sdcard0")) add(f);
        }
        show(roots.size() == 1 ? roots.get(0) : null, null);
    }

    private void add(File f) {
        if (!f.isDirectory() || f.listFiles() == null) return;
        for (File r : roots) if (r.getName().equals(f.getName())) return;
        roots.add(f);
    }

    private void show(File d, File focus) {
        dir = d;
        rows.clear();
        if (d == null) rows.addAll(roots);
        else {
            File[] l = d.listFiles();
            if (l != null) for (File f : l) if (!f.getName().matches("\\..*|Android|LOST\\.DIR|System Volume Information|\\$RECYCLE\\.BIN") && (f.isDirectory() || f.getName().matches(TYPES))) rows.add(f);
            Collections.sort(rows, new Comparator<File>() { public int compare(File a, File b) {
                return a.isDirectory() != b.isDirectory() ? (a.isDirectory() ? -1 : 1) : natural(a.getName(), b.getName());
            } });
        }
        title.setText(d == null ? (rows.isEmpty() ? "没有找到硬盘或 U 盘" : "选择硬盘或 U 盘") : label(d) + (rows.isEmpty() ? "：这里没有影片" : ""));
        list.setAdapter(new BaseAdapter() {
            public int getCount() { return rows.size(); }
            public Object getItem(int i) { return rows.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View v, ViewGroup p) {
                File f = rows.get(i);
                TextView t = v instanceof TextView ? (TextView) v : row("", 21, 0xFFEEF3F7);
                t.setText((f.isDirectory() ? "📁  " : "▶  ") + label(f) + (f.isDirectory() ? "" : "    " + size(f.length())));
                return t;
            }
        });
        list.requestFocus();
        int at = focus == null ? 0 : rows.indexOf(focus);
        if (at > 0) list.setSelection(at);
    }

    private void pick(File f) {
        if (f.isDirectory()) { show(f, null); return; }
        Hub h = Hub.get();
        h.setUri(Uri.fromFile(f).toString(), f.getName(), "", "");
        h.play();
    }

    @Override public void onBackPressed() {
        if (dir == null || roots.size() == 1 && dir.equals(roots.get(0))) { super.onBackPressed(); return; }
        show(roots.contains(dir) ? null : dir.getParentFile(), dir);
    }

    private String label(File f) {
        int i = roots.indexOf(f);
        return i < 0 ? f.getName() : f.getPath().startsWith("/storage/emulated") ? "机身存储" : "外接硬盘 / U 盘（" + f.getName() + "）";
    }

    private static String size(long n) { return n >= 1L << 30 ? String.format(Locale.US, "%.1f GB", n / 1073741824.0) : Math.max(1, n >> 20) + " MB"; }

    /** 第 2 集排在第 10 集前面。 */
    static int natural(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            if (Character.isDigit(a.charAt(i)) && Character.isDigit(b.charAt(j))) {
                int x = i, y = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
                while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
                int c = new java.math.BigInteger(a.substring(x, i)).compareTo(new java.math.BigInteger(b.substring(y, j)));
                if (c != 0) return c;
            } else {
                int c = Character.toLowerCase(a.charAt(i++)) - Character.toLowerCase(b.charAt(j++));
                if (c != 0) return c;
            }
        }
        return (a.length() - i) - (b.length() - j);
    }

    private int px(float v) { return Math.round(v * u); }
    private TextView row(String t, int size, int color) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextColor(color);
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(size));
        v.setPadding(px(12), px(9), px(12), px(9));
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        return v;
    }
}
