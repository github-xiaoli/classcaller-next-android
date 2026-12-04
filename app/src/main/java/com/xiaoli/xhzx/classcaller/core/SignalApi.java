package com.xiaoli.xhzx.classcaller.core;

import com.xiaoli.xhzx.classcaller.App;

import org.json.JSONObject;

/**
 * 信令服务器（Cloudflare Worker）上的设备名册接口。**完全复用原项目的服务**，
 * 只是把 Python 的 urllib 换成 OkHttp。
 *
 * <pre>
 * POST /api/device/claim      {code,hostname,name}  主机申领主机名（主机名被占 → 409 hostname_taken）
 * GET  /api/device/get?hostname=                    被占用情况
 * POST /api/device/release    {code,hostname}       释放主机名
 * GET  /api/online?hostname=                        主机是否在线
 * GET  /ice                                         STUN 列表
 * POST /api/admin/login       {password}            → {token,exp}
 * GET  /api/device/devices    (头 x-cc-admin)       设备表
 * </pre>
 */
public final class SignalApi {

    private final String base;

    public SignalApi(String signalUrl) {
        String b = signalUrl == null ? "" : signalUrl.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        if (b.startsWith("wss://")) {
            b = "https://" + b.substring(6);
        } else if (b.startsWith("ws://")) {
            b = "http://" + b.substring(5);
        }
        if (b.length() == 0) {
            b = "https://signal.xhzx.qzz.io";
        }
        // /ws 是信令入口，REST 走同一个域名
        if (b.endsWith("/ws")) {
            b = b.substring(0, b.length() - 3);
        }
        this.base = b;
    }

    public String base() {
        return base;
    }

    /** 把 wss:// 的信令地址换成 wss 的 /ws 地址（带查询参数）。 */
    public static String wsUrl(String base, String query) {
        String b = base == null ? "" : base.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        if (b.length() == 0) {
            b = "wss://signal.xhzx.qzz.io";
        }
        if (b.startsWith("https://")) {
            b = "wss://" + b.substring(8);
        } else if (b.startsWith("http://")) {
            b = "ws://" + b.substring(7);
        }
        if (!b.endsWith("/ws")) {
            b = b + "/ws";
        }
        return b + "?" + query;
    }

    // ------------------------------------------------------------------ 调用
    public Res get(String path) {
        return call("GET", path, null, null);
    }

    public Res post(String path, JSONObject body) {
        return call("POST", path, body, null);
    }

    public Res postAdmin(String path, JSONObject body, String token) {
        return call("POST", path, body, token);
    }

    public Res getAdmin(String path, String token) {
        return call("GET", path, null, token);
    }

    /**
     * 网络抖动很常见（国内到 Cloudflare 的 TLS 握手偶发卡住），
     * 所以失败自动重试 2 次。
     */
    private Res call(String method, String path, JSONObject body, String token) {
        android.content.Context ctx = App.get();
        if (ctx == null) {
            return new Res(0, new JSONObject());
        }
        okhttp3.OkHttpClient client = Tls.client(ctx);
        Res last = new Res(0, jsonErr("未知错误"));
        for (int attempt = 0; attempt < 3; attempt++) {
            okhttp3.Request.Builder rb = new okhttp3.Request.Builder().url(base + path);
            if (token != null && token.length() > 0) {
                rb.addHeader("X-CC-Admin", token);
            }
            rb.addHeader("User-Agent", "ClassCallerAndroid/" + com.xiaoli.xhzx.classcaller.Core.VERSION_NAME);
            try {
                if ("POST".equals(method)) {
                    okhttp3.MediaType mt = okhttp3.MediaType.parse("application/json; charset=utf-8");
                    String payload = body == null ? "{}" : body.toString();
                    rb.post(okhttp3.RequestBody.create(mt, payload));
                } else {
                    rb.get();
                }
                okhttp3.Response resp = client.newCall(rb.build()).execute();
                String text = resp.body() == null ? "" : resp.body().string();
                JSONObject obj;
                try {
                    obj = new JSONObject(text);
                } catch (Exception e) {
                    obj = jsonErr("HTTP " + resp.code());
                }
                Res r = new Res(resp.code(), obj);
                resp.close();
                if (resp.code() > 0) {
                    return r;
                }
                last = r;
            } catch (Exception e) {
                last = new Res(0, jsonErr(String.valueOf(e.getMessage())));
                if (attempt < 2) {
                    try {
                        Thread.sleep(1200L * (attempt + 1));
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }
        return last;
    }

    private static JSONObject jsonErr(String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("error", msg);
        } catch (Exception ignored) {
        }
        return o;
    }

    // ------------------------------------------------------------- 业务封装
    /** 申领主机名。返回 null 表示成功，否则返回中文错误原因。 */
    public String claim(String code, String hostname, String name) {
        JSONObject body = new JSONObject();
        try {
            body.put("code", code);
            body.put("hostname", hostname);
            body.put("name", name);
        } catch (Exception ignored) {
        }
        Res r = post("/api/device/claim", body);
        if (r.status == 200 && r.body.optBoolean("ok")) {
            return null;
        }
        String err = r.body.optString("error");
        if ("hostname_taken".equals(err)) {
            return "这个主机名已经被别的设备占用了";
        }
        return err == null || err.length() == 0 ? ("申领主机名失败（HTTP " + r.status + "）") : err;
    }

    public boolean release(String code, String hostname) {
        JSONObject body = new JSONObject();
        try {
            body.put("code", code);
            body.put("hostname", hostname);
        } catch (Exception ignored) {
        }
        Res r = post("/api/device/release", body);
        return r.status == 200 && r.body.optBoolean("ok");
    }

    public boolean online(String hostname) {
        Res r = get("/api/online?hostname=" + urlEncode(hostname));
        return r.status == 200 && r.body.optBoolean("online");
    }

    public JSONObject iceServers() {
        Res r = get("/ice");
        JSONObject o = new JSONObject();
        try {
            o.put("iceServers", r.body.optJSONArray("iceServers"));
        } catch (Exception ignored) {
        }
        return o;
    }

    static String urlEncode(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** 一次 HTTP 调用的结果。 */
    public static final class Res {
        public final int status;
        public final JSONObject body;

        Res(int status, JSONObject body) {
            this.status = status;
            this.body = body == null ? new JSONObject() : body;
        }

        public boolean ok() {
            return status == 200 && body.optBoolean("ok");
        }

        public String error() {
            String e = body.optString("error");
            return e == null || e.length() == 0 ? ("HTTP " + status) : e;
        }
    }
}
