package com.xiaoli.xhzx.classcaller.core;

import android.content.Context;
import android.util.Log;

import com.xiaoli.xhzx.classcaller.R;

import java.io.InputStream;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

import okhttp3.OkHttpClient;

/**
 * 给低版本安卓补上 ISRG Root X1。
 *
 * <p>背景：Let's Encrypt 现在整条链挂在 ISRG Root X1 下，而 Android 7.1 之前的系统
 * 证书库里没有它（更早的 DST Root CA X3 也已经过期），于是 Android 5.x/6.x 上
 * 访问 {@code wss://signal.xhzx.qzz.io} 会直接报「证书不受信任」。
 *
 * <p>做法：把 ISRG Root X1 作为**额外的信任锚**打包进 App（res/raw/isrgrootx1.pem），
 * 只在 App 内部生效，不改系统、不影响别的应用。
 */
public final class Tls {

    private static final String TAG = "Tls";
    private static final int[] RAW = {R.raw.isrgrootx1};

    private static OkHttpClient client;
    private static OkHttpClient wsClient;
    private static SSLSocketFactory factory;
    private static X509TrustManager trustManager;

    private Tls() {
    }

    public static synchronized void init(Context ctx) {
        if (client != null) {
            return;
        }
        try {
            TrustManagerFactory sysTmf =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            sysTmf.init((KeyStore) null);
            X509TrustManager sys = pick(sysTmf);
            X509TrustManager merged = new Merged(sys, loadBundledCerts(ctx));

            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, new javax.net.ssl.TrustManager[]{merged}, new java.security.SecureRandom());
            factory = sc.getSocketFactory();
            trustManager = merged;

            client = base(factory, merged).build();
            wsClient = base(factory, merged)
                    .readTimeout(0, java.util.concurrent.TimeUnit.SECONDS)   // WebSocket 要长连
                    // 以前这里是 0（关闭 okhttp 自带的 ping）。关掉之后 okhttp 永远发现不了
                    // 「连接已经死了」：WiFi 断开、手机睡几小时，TCP 变僵尸，onFailure 不会回调，
                    // 只能重启 App 才能恢复。打开后 okhttp 每 20 秒 ping 一次，
                    // 收不到 pong 就主动关连接并回调 onFailure，重连逻辑才有机会跑。
                    .pingInterval(20, java.util.concurrent.TimeUnit.SECONDS)
                    .build();
        } catch (Exception e) {
            Log.w(TAG, "自定义信任链失败，退回系统默认", e);
            client = new OkHttpClient.Builder()
                    .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .build();
            wsClient = new OkHttpClient.Builder()
                    .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(0, java.util.concurrent.TimeUnit.SECONDS)
                    .pingInterval(20, java.util.concurrent.TimeUnit.SECONDS)
                    .build();
        }
    }

    /** 普通 HTTPS/REST 用：有超时，卡住不会把线程占死。 */
    public static OkHttpClient client(Context ctx) {
        init(ctx);
        return client;
    }

    /** WebSocket 信令用：读超时必须关掉，否则空闲几十秒就被掐断。 */
    public static OkHttpClient wsClient(Context ctx) {
        init(ctx);
        return wsClient != null ? wsClient : client;
    }

    private static okhttp3.OkHttpClient.Builder base(javax.net.ssl.SSLSocketFactory sf,
                                                     X509TrustManager tm) {
        return new okhttp3.OkHttpClient.Builder()
                .sslSocketFactory(sf, tm)
                .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .retryOnConnectionFailure(true);
    }

    private static X509TrustManager pick(TrustManagerFactory tmf) {
        for (javax.net.ssl.TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) {
                return (X509TrustManager) tm;
            }
        }
        return null;
    }

    private static java.util.List<X509Certificate> loadBundledCerts(Context ctx) {
        java.util.List<X509Certificate> out = new java.util.ArrayList<X509Certificate>();
        for (int id : RAW) {
            InputStream in = null;
            try {
                in = ctx.getResources().openRawResource(id);
                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                out.add((X509Certificate) cf.generateCertificate(in));
            } catch (Exception e) {
                Log.w(TAG, "内置根证书读取失败", e);
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return out;
    }

    /** 系统信任锚 + 内置根证书，两者任一条链能验通就放行。 */
    private static final class Merged implements X509TrustManager {

        private final X509TrustManager system;
        private final java.util.List<X509Certificate> extra;

        Merged(X509TrustManager system, java.util.List<X509Certificate> extra) {
            this.system = system;
            this.extra = extra;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType)
                throws java.security.cert.CertificateException {
            if (system != null) {
                system.checkClientTrusted(chain, authType);
                return;
            }
            throw new java.security.cert.CertificateException("no client trust anchor");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType)
                throws java.security.cert.CertificateException {
            try {
                if (system != null) {
                    system.checkServerTrusted(chain, authType);
                    return;
                }
            } catch (java.security.cert.CertificateException systemFail) {
                // 系统不认（老系统缺少 ISRG Root X1）→ 用内置根证书再验一次
            }
            verifyWithExtra(chain, authType);
        }

        private void verifyWithExtra(X509Certificate[] chain, String authType)
                throws java.security.cert.CertificateException {
            if (chain == null || chain.length == 0) {
                throw new java.security.cert.CertificateException("empty chain");
            }
            java.security.cert.CertPathValidatorException last = null;
            for (X509Certificate root : extra) {
                try {
                    java.util.List<X509Certificate> list = new java.util.ArrayList<X509Certificate>();
                    for (X509Certificate c : chain) {
                        list.add(c);
                    }
                    if (!list.contains(root)) {
                        list.add(root);
                    }
                    java.security.cert.CertPath cp =
                            java.security.cert.CertificateFactory.getInstance("X.509")
                                    .generateCertPath(list);
                    KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
                    ks.load(null, null);
                    ks.setCertificateEntry("extra-root-" + root.getSubjectDN().getName(), root);
                    TrustManagerFactory tmf =
                            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                    tmf.init(ks);
                    X509TrustManager only = pick(tmf);
                    if (only == null) {
                        continue;
                    }
                    only.checkServerTrusted(list.toArray(new X509Certificate[0]), authType);
                    return;
                } catch (java.security.cert.CertificateException e) {
                    last = new java.security.cert.CertPathValidatorException(e);
                } catch (Exception e) {
                    last = new java.security.cert.CertPathValidatorException(e);
                }
            }
            throw new java.security.cert.CertificateException(
                    last == null ? "证书链校验失败" : ("证书链校验失败：" + last.getMessage()));
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            java.util.List<X509Certificate> all = new java.util.ArrayList<X509Certificate>();
            if (system != null) {
                X509Certificate[] s = system.getAcceptedIssuers();
                if (s != null) {
                    for (X509Certificate c : s) {
                        all.add(c);
                    }
                }
            }
            all.addAll(extra);
            return all.toArray(new X509Certificate[0]);
        }
    }
}
