package com.toupingbox.receiver.core;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** 极简 HTTP 服务器，每个连接处理一个请求。 */
public final class HttpServer {
    public static final class Request {
        public String method, path, query = "";
        public final Map<String, String> headers = new HashMap<>();
        public InputStream body;
        public long length;
        public InetAddress peer;

        public String header(String k) { return headers.get(k.toLowerCase(Locale.US)); }

        public String text() throws IOException {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = body.read(b)) > 0) {
                o.write(b, 0, n);
                if (o.size() > 1 << 20) throw new IOException("too large");
            }
            return o.toString("UTF-8");
        }
    }

    public static final class Response {
        final int code;
        final String type;
        final byte[] body;
        final Map<String, String> headers = new LinkedHashMap<>();
        Runnable after;

        public Response(int code, String type, byte[] body) { this.code = code; this.type = type; this.body = body; }

        public static Response text(int code, String type, String s) {
            try { return new Response(code, type, s.getBytes("UTF-8")); } catch (IOException e) { throw new RuntimeException(e); }
        }

        public Response with(String k, String v) { headers.put(k, v); return this; }
    }

    public interface Handler { Response handle(Request r) throws Exception; }

    private final ServerSocket server;
    private final Handler handler;
    private final ExecutorService pool = Executors.newCachedThreadPool();

    public HttpServer(int port, Handler h) throws IOException {
        handler = h;
        ServerSocket s = null;
        for (int i = 0; i < 10 && s == null; i++) {
            ServerSocket t = new ServerSocket();
            try {
                t.setReuseAddress(true);
                t.bind(new InetSocketAddress(port + i));
                s = t;
            } catch (IOException e) { t.close(); }
        }
        if (s == null) throw new IOException("端口都被占用");
        server = s;
    }

    public int port() { return server.getLocalPort(); }

    public void start() {
        pool.execute(new Runnable() { public void run() {
            while (!server.isClosed()) {
                try {
                    final Socket c = server.accept();
                    pool.execute(new Runnable() { public void run() { serve(c); } });
                } catch (IOException e) { Ssdp.sleep(100); }
            }
        } });
    }

    public void stop() {
        try { server.close(); } catch (IOException ignored) { }
        pool.shutdown();
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') {
            if (c != '\r') b.append((char) c);
            if (b.length() > 16384) throw new IOException("line too long");
        }
        return c < 0 && b.length() == 0 ? null : b.toString();
    }

    private void serve(Socket c) {
        try {
            c.setSoTimeout(30000);
            c.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(c.getInputStream(), 65536);
            OutputStream out = c.getOutputStream();
            String l = line(in);
            if (l == null) return;
            String[] p = l.split(" ");
            if (p.length < 2) return;
            Request r = new Request();
            r.peer = c.getInetAddress();
            r.method = p[0];
            String path = p[1];
            if (path.startsWith("http://")) { int i = path.indexOf('/', 7); path = i < 0 ? "/" : path.substring(i); }
            int q = path.indexOf('?');
            if (q >= 0) { r.query = path.substring(q + 1); path = path.substring(0, q); }
            r.path = path;
            while ((l = line(in)) != null && !l.isEmpty()) {
                int i = l.indexOf(':');
                if (i > 0) r.headers.put(l.substring(0, i).trim().toLowerCase(Locale.US), l.substring(i + 1).trim());
                if (r.headers.size() > 100) return;
            }
            if ("100-continue".equalsIgnoreCase(r.header("expect"))) out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes("UTF-8"));
            if ("chunked".equalsIgnoreCase(r.header("transfer-encoding"))) {
                r.length = -1;
                r.body = new Chunked(in);
            } else {
                String len = r.header("content-length");
                r.length = len == null ? 0 : Long.parseLong(len);
                r.body = new Limited(in, r.length);
            }
            Response s;
            try { s = handler.handle(r); }
            catch (Exception e) { s = Response.text(500, "text/plain; charset=utf-8", String.valueOf(e.getMessage())); }
            StringBuilder h = new StringBuilder("HTTP/1.1 " + s.code + " " + (s.code < 300 ? "OK" : s.code == 404 ? "Not Found" : "Error") + "\r\n");
            h.append("Server: " + Ssdp.SERVER + "\r\nConnection: close\r\nContent-Length: ").append(s.body.length).append("\r\n");
            if (s.type != null) h.append("Content-Type: ").append(s.type).append("\r\n");
            for (Map.Entry<String, String> e : s.headers.entrySet()) h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            out.write(h.append("\r\n").toString().getBytes("UTF-8"));
            if (!"HEAD".equals(r.method)) out.write(s.body);
            out.flush();
            if (s.after != null) s.after.run();
        } catch (Exception ignored) {
        } finally {
            try { c.close(); } catch (IOException ignored) { }
        }
    }

    private static final class Limited extends InputStream {
        final InputStream in; long left;
        Limited(InputStream in, long n) { this.in = in; left = n; }
        public int read() throws IOException { if (left <= 0) return -1; int c = in.read(); if (c >= 0) left--; return c; }
        public int read(byte[] b, int o, int n) throws IOException {
            if (left <= 0) return -1;
            int r = in.read(b, o, (int) Math.min(n, left));
            if (r > 0) left -= r;
            return r;
        }
    }

    private static final class Chunked extends InputStream {
        final InputStream in; long left; boolean end, first = true;
        Chunked(InputStream in) { this.in = in; }
        private boolean next() throws IOException {
            if (end) return false;
            if (left > 0) return true;
            if (!first) line(in);
            first = false;
            String l = line(in);
            left = l == null ? 0 : Long.parseLong(l.split(";")[0].trim(), 16);
            if (left == 0) end = true;
            return !end;
        }
        public int read() throws IOException { if (!next()) return -1; left--; return in.read(); }
        public int read(byte[] b, int o, int n) throws IOException {
            if (!next()) return -1;
            int r = in.read(b, o, (int) Math.min(n, left));
            if (r > 0) left -= r;
            return r;
        }
    }
}
