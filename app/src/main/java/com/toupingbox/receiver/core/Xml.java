package com.toupingbox.receiver.core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Xml {
    private static final Pattern NUM = Pattern.compile("&#(x?)([0-9a-fA-F]{1,6});");

    public static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    public static String unesc(String s) {
        s = s.trim();
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) return s.substring(9, s.length() - 3);
        Matcher m = NUM.matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String r = "";
            try {
                r = new String(Character.toChars(Integer.parseInt(m.group(2), m.group(1).isEmpty() ? 10 : 16)));
            } catch (Exception ignored) { }
            m.appendReplacement(b, Matcher.quoteReplacement(r));
        }
        m.appendTail(b);
        return b.toString().replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&apos;", "'").replace("&amp;", "&");
    }

    /** 取第一个同名标签的内容（忽略命名空间前缀），没有则返回 null。 */
    public static String tag(String xml, String name) {
        if (xml == null) return null;
        Matcher m = Pattern.compile("<(?:[\\w.-]+:)?" + name + "(?:\\s[^>]*)?>(.*?)</(?:[\\w.-]+:)?" + name + "\\s*>",
                Pattern.DOTALL).matcher(xml);
        return m.find() ? unesc(m.group(1)) : null;
    }

    public static String time(long ms) {
        long s = Math.max(0, ms) / 1000;
        return String.format(java.util.Locale.US, "%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
    }

    /** 支持 H:MM:SS、H:MM:SS.mmm、MM:SS 和纯秒数。 */
    public static long parseTime(String t) {
        double v = 0;
        for (String p : t.trim().split(":")) v = v * 60 + Double.parseDouble(p);
        return (long) (v * 1000);
    }
}
