package com.toupingbox.receiver;

import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import java.io.File;

/** 打开系统安装界面。是否安装由坐在投影仪前的人用遥控器决定。 */
final class Installer {
    /** 返回给发送方看的结果；安装包有问题时抛出异常。 */
    static String open(Context c, File f) throws Exception {
        PackageManager pm = c.getPackageManager();
        PackageInfo p = pm.getPackageArchiveInfo(f.getPath(), 0);
        if (p == null) throw new Exception("这个安装包打不开：文件损坏，或者需要更新的安卓系统（投影仪是安卓 " + Build.VERSION.RELEASE + "）");
        p.applicationInfo.sourceDir = p.applicationInfo.publicSourceDir = f.getPath();
        String name = pm.getApplicationLabel(p.applicationInfo) + " " + p.versionName;
        try {
            PackageInfo old = pm.getPackageInfo(p.packageName, 0);
            if (old.versionCode > p.versionCode) throw new Exception("投影仪上已经有更新的版本（" + old.versionName + "），不能装旧版 " + name);
        } catch (PackageManager.NameNotFoundException ignored) { }
        Uri u;
        if (Build.VERSION.SDK_INT >= 24) u = FileProvider.getUriForFile(c, "com.toupingbox.receiver.files", f);
        else { f.setReadable(true, false); f.getParentFile().setExecutable(true, false); u = Uri.fromFile(f); }
        Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(u, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (Build.VERSION.SDK_INT >= 26 && !pm.canRequestPackageInstalls()) {
            try {
                c.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return "已传到投影仪。第一次使用：请用遥控器打开“允许来自此来源的应用”，然后再传一次";
            } catch (ActivityNotFoundException ignored) { }   // 有的投影仪没有这个设置页，直接试着安装
        }
        c.startActivity(i);
        return name + " 已传到投影仪，请用遥控器点“安装”";
    }
}
