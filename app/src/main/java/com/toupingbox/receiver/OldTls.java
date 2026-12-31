package com.toupingbox.receiver;

import android.content.Context;
import java.io.IOException;
import java.io.InputStream;
import java.net.*;
import java.security.KeyStore;
import java.security.cert.*;
import javax.net.ssl.*;

/** 旧系统补丁：在系统证书之外额外信任 ISRG Root X1，并启用 TLS 1.2。证书校验始终保留。 */
final class OldTls {
    static void install(Context c) {
        try (InputStream in = c.getResources().openRawResource(R.raw.isrg_root_x1)) {
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            ks.setCertificateEntry("isrg", CertificateFactory.getInstance("X.509").generateCertificate(in));
            final X509TrustManager sys = tm(null), extra = tm(ks);
            X509TrustManager both = new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] ch, String t) throws CertificateException { sys.checkClientTrusted(ch, t); }
                public void checkServerTrusted(X509Certificate[] ch, String t) throws CertificateException {
                    try { sys.checkServerTrusted(ch, t); } catch (CertificateException e) { extra.checkServerTrusted(ch, t); }
                }
                public X509Certificate[] getAcceptedIssuers() { return sys.getAcceptedIssuers(); }
            };
            SSLContext x = SSLContext.getInstance("TLS");
            x.init(null, new TrustManager[]{both}, null);
            HttpsURLConnection.setDefaultSSLSocketFactory(new Factory(x.getSocketFactory()));
        } catch (Exception ignored) { }
    }

    private static X509TrustManager tm(KeyStore ks) throws Exception {
        TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        f.init(ks);
        for (TrustManager t : f.getTrustManagers()) if (t instanceof X509TrustManager) return (X509TrustManager) t;
        throw new IllegalStateException();
    }

    private static final class Factory extends SSLSocketFactory {
        private final SSLSocketFactory f;
        Factory(SSLSocketFactory f) { this.f = f; }
        private Socket on(Socket s) {
            if (s instanceof SSLSocket) try { ((SSLSocket) s).setEnabledProtocols(new String[]{"TLSv1", "TLSv1.1", "TLSv1.2"}); } catch (Exception ignored) { }
            return s;
        }
        public String[] getDefaultCipherSuites() { return f.getDefaultCipherSuites(); }
        public String[] getSupportedCipherSuites() { return f.getSupportedCipherSuites(); }
        public Socket createSocket() throws IOException { return on(f.createSocket()); }
        public Socket createSocket(Socket s, String h, int p, boolean c) throws IOException { return on(f.createSocket(s, h, p, c)); }
        public Socket createSocket(String h, int p) throws IOException { return on(f.createSocket(h, p)); }
        public Socket createSocket(String h, int p, InetAddress l, int lp) throws IOException { return on(f.createSocket(h, p, l, lp)); }
        public Socket createSocket(InetAddress h, int p) throws IOException { return on(f.createSocket(h, p)); }
        public Socket createSocket(InetAddress h, int p, InetAddress l, int lp) throws IOException { return on(f.createSocket(h, p, l, lp)); }
    }
}
