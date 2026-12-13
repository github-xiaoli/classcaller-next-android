package com.xiaoli.xhzx.classcaller.http;

import android.content.Context;
import android.util.Log;

import com.xiaoli.xhzx.classcaller.Core;
import com.xiaoli.xhzx.classcaller.core.Api;
import com.xiaoli.xhzx.classcaller.core.ApiError;
import com.xiaoli.xhzx.classcaller.core.Cfg;
import com.xiaoli.xhzx.classcaller.core.Identity;
import com.xiaoli.xhzx.classcaller.core.Json;
import com.xiaoli.xhzx.classcaller.core.NetUtil;
import com.xiaoli.xhzx.classcaller.core.Pin;
import com.xiaoli.xhzx.classcaller.core.Store;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 局域网内嵌 HTTP 服务：让同一 WiFi 下的浏览器直接打开 {@code http://手机IP:8848/}。
 *
 * <p>它的存在是为了完整迁移原项目的「网络设置」——教室没有外网、或者不想走信令的时候，
 * 老师用浏览器开手机 IP 就能叫号。页面就是打包进 APK 的那套前端（assets/web），
 * 命令走 {@code POST /api/rpc}，与 P2P 数据通道完全同一套 {@code {cmd,payload}}。
 *
 * <p>PIN 门禁：本机（127.0.0.1）免 PIN；局域网访问默认要 PIN（可在设置里关）。
 */
public final class LocalHttp {

    private static final String TAG = "LocalHttp";
    private static final String COOKIE = "cc_tok";

    private static LocalHttp instance;
    private final Context ctx;

    private volatile ServerSocket server;
    private volatile boolean running;
    private volatile int port;
    private final Set<String> tokens = Collections.synchronizedSet(new HashSet<String>());
    private ExecutorService pool;
    private Thread acceptor;

    public static synchronized LocalHttp get(Context ctx) {
        if (instance == null) {
            instance = new LocalHttp(ctx.getApplicationContext());
        }
        return instance;
    }

    public static LocalHttp get() {
        return instance;
    }

    /** 当前实际监听端口（没起来就是 0）。 */
    public static int port() {
        return instance == null ? 0 : instance.port;
    }

    private LocalHttp(Context ctx) {
        this.ctx = ctx;
    }

    public boolean isRunning() {
        return running;
    }

    // ================================================================== 启停
    public synchronized void start() {
        if (running) {
            return;
        }
        int want = Cfg.get(ctx).num("port");
        if (want <= 0) {
            want = 8848;
        }
        ServerSocket ss = null;
        int bound = 0;
        for (int i = 0; i < 12; i++) {
            int p = want + i;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(p));
                bound = p;
                break;
            } catch (Exception e) {
                try {
                    if (ss != null) {
                        ss.close();
                    }
                } catch (Exception ignored) {
                }
                ss = null;
            }
        }
        if (ss == null) {
            Store.get(ctx).log("http.fail", "端口 " + want + " 起不来（都被占用了）");
            return;
        }
        server = ss;
        port = bound;
        running = true;
        pool = Executors.newFixedThreadPool(8);
        acceptor = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "http-accept");
        acceptor.setDaemon(true);
        acceptor.start();
        Store.get(ctx).log("http.start", "局域网服务已启动：http://" + NetUtil.primaryIp() + ":" + port + "/");
    }

    public synchronized void stop() {
        running = false;
        ServerSocket s = server;
        server = null;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
        acceptor = null;
        port = 0;
    }

    private void acceptLoop() {
        while (running) {
            Socket sock = null;
            try {
                ServerSocket s = server;
                if (s == null) {
                    break;
                }
                sock = s.accept();
                final Socket client = sock;
                sock = null;
                ExecutorService p = pool;
                if (p != null) {
                    p.execute(new Runnable() {
                        @Override
                        public void run() {
                            handle(client);
                        }
                    });
                } else {
                    try {
                        client.close();
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception e) {
                if (running) {
                    Log.w(TAG, "accept 出错", e);
                }
            } finally {
                if (sock != null) {
                    try {
                        sock.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    // ============================================================== 单次请求
    private void handle(Socket sock) {
        try {
            sock.setSoTimeout(15000);
            InputStream rawIn = new BufferedInputStream(sock.getInputStream());
            String requestLine = readLine(rawIn);
            if (requestLine == null || requestLine.length() == 0) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                return;
            }
            String method = parts[0];
            String target = parts[1];

            Map<String, String> headers = new HashMap<String, String>();
            String line;
            int contentLength = 0;
            while ((line = readLine(rawIn)) != null && line.length() > 0) {
                int idx = line.indexOf(':');
                if (idx > 0) {
                    String k = line.substring(0, idx).trim().toLowerCase();
                    String v = line.substring(idx + 1).trim();
                    headers.put(k, v);
                    if ("content-length".equals(k)) {
                        try {
                            contentLength = Integer.parseInt(v);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            byte[] body = new byte[0];
            if (contentLength > 0) {
                body = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = rawIn.read(body, read, contentLength - read);
                    if (n <= 0) {
                        break;
                    }
                    read += n;
                }
            }

            String path = target;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = target.substring(q + 1);
            }
            String remote = sock.getInetAddress() == null ? "" : sock.getInetAddress().getHostAddress();
            boolean local = isLocal(remote);

            if ("/api/rpc".equals(path)) {
                handleRpc(sock, body, headers, local);
                return;
            }
            if ("/api/auth/session".equals(path)) {
                JSONObject o = new JSONObject();
                o.put("local", local);
                o.put("logged_in", local || !Cfg.get(ctx).bool("pin_required_lan") || authed(headers));
                o.put("pin_required", Cfg.get(ctx).bool("pin_required_lan"));
                o.put("blocked", Pin.get(ctx).blocked());
                o.put("version", Core.VERSION_NAME);
                sendJson(sock, 200, o, null);
                return;
            }
            if ("/api/auth/login".equals(path) && "POST".equals(method)) {
                JSONObject in = Json.parse(new String(body, "UTF-8"));
                Object[] r = Pin.get(ctx).verify(Pin.keepDigits(in.optString("pin")));
                if (!((Boolean) r[0]).booleanValue()) {
                    JSONObject o = err("bad_pin", String.valueOf(r[1]));
                    sendJson(sock, 401, o, null);
                    return;
                }
                String tok = randomToken();
                tokens.add(tok);
                try {
                    // 存一份到配置里：App 重启后同一个 Cookie 依然有效，
                    // 老师不用每次开机都在浏览器里重输 PIN（退出登录会清掉）
                    Cfg.get(ctx).update(java.util.Collections.<String, Object>singletonMap("lan_token", tok));
                } catch (Throwable ignored) {
                }
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("data", new JSONObject().put("ok", true));
                sendJson(sock, 200, o,
                        "Set-Cookie: " + COOKIE + "=" + tok + "; Path=/; HttpOnly; SameSite=Lax");
                return;
            }
            if ("/api/auth/logout".equals(path)) {
                String tok = cookie(headers);
                if (tok != null) {
                    tokens.remove(tok);
                }
                try {
                    Cfg.get(ctx).update(java.util.Collections.<String, Object>singletonMap("lan_token", ""));
                } catch (Throwable ignored) {
                }
                JSONObject o = new JSONObject();
                o.put("ok", true);
                sendJson(sock, 200, o, "Set-Cookie: " + COOKIE + "=; Path=/; Max-Age=0");
                return;
            }
            // ---- 登录页：前端 SPA 发现没登录会跳到 /login，这里必须给一个能用的页面，
            //      否则 /login 又渲染 SPA、SPA 又跳 /login，浏览器会无限重定向 ----
            if ("/login".equals(path) || "/login/".equals(path)) {
                sendText(sock, 200, "text/html; charset=utf-8", LOGIN_PAGE, null);
                return;
            }
            if ("/api/health".equals(path)) {
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("you", remote);
                o.put("port", port);
                o.put("version", Core.VERSION_NAME);
                o.put("hostname", Identity.hostname(ctx));
                sendJson(sock, 200, o, null);
                return;
            }
            if ("/api/identity.txt".equals(path)) {
                StringBuilder sb = new StringBuilder();
                sb.append("班级叫号器（安卓版）设备信息\n");
                sb.append("设备识别码：").append(Identity.machineCode(ctx)).append('\n');
                sb.append("主机名：").append(Identity.hostname(ctx)).append('\n');
                sb.append("设备名：").append(Identity.deviceName(ctx)).append('\n');
                sb.append("PIN：").append(Pin.get(ctx).plain()).append('\n');
                sb.append("局域网：");
                for (String ip : NetUtil.lanIps()) {
                    sb.append(" http://").append(ip).append(':').append(port).append('/');
                }
                sb.append('\n');
                sendText(sock, 200, "text/plain; charset=utf-8", sb.toString(),
                        "Content-Disposition: attachment; filename=\"classcaller-device.txt\"");
                return;
            }
            // ---- 提示音上传：网页用 multipart 往这里 POST（不是 RPC，因为文件是二进制的）----
            if ("/api/sound/upload".equals(path) && "POST".equals(method)) {
                if (Cfg.get(ctx).bool("pin_required_lan") && !local && !authed(headers)) {
                    sendJson(sock, 401, err("need_login", "需要先输入 PIN 码"), null);
                    return;
                }
                try {
                    String ct = headers.get("content-type");
                    String fname;
                    byte[] data;
                    int sep = ct == null ? -1 : ct.indexOf("boundary=");
                    if (sep < 0) {
                        sendJson(sock, 400, err("bad_request", "不是 multipart 上传"), null);
                        return;
                    }
                    String boundary = ct.substring(sep + 9).trim();
                    if (boundary.startsWith("\"") && boundary.endsWith("\"")) {
                        boundary = boundary.substring(1, boundary.length() - 1);
                    }
                    Object[] part = multipartFile(body, boundary);
                    if (part == null) {
                        sendJson(sock, 400, err("bad_request", "没找到文件内容"), null);
                        return;
                    }
                    fname = (String) part[0];
                    data = (byte[]) part[1];
                    JSONObject in = new JSONObject();
                    in.put("name", fname);
                    in.put("data", android.util.Base64.encodeToString(data,
                            android.util.Base64.NO_WRAP));
                    JSONObject r = Core.api(ctx).dispatch("sound.upload", in, local);
                    sendJson(sock, 200, r, null);
                } catch (Throwable e) {
                    sendJson(sock, 500, err("upload_failed", String.valueOf(e.getMessage())), null);
                }
                return;
            }
            // ---- 更新包上传：网页把 APK 传上来，随后可点「安装」 ----
            if ("/api/update/upload".equals(path) && "POST".equals(method)) {
                if (Cfg.get(ctx).bool("pin_required_lan") && !local && !authed(headers)) {
                    sendJson(sock, 401, err("need_login", "需要先输入 PIN 码"), null);
                    return;
                }
                try {
                    String ct = headers.get("content-type");
                    int sep = ct == null ? -1 : ct.indexOf("boundary=");
                    if (sep < 0) {
                        sendJson(sock, 400, err("bad_request", "不是 multipart 上传"), null);
                        return;
                    }
                    String boundary = ct.substring(sep + 9).trim();
                    if (boundary.startsWith("\"") && boundary.endsWith("\"")) {
                        boundary = boundary.substring(1, boundary.length() - 1);
                    }
                    Object[] part = multipartFile(body, boundary);
                    if (part == null) {
                        sendJson(sock, 400, err("bad_request", "没找到文件内容"), null);
                        return;
                    }
                    byte[] data = (byte[]) part[1];
                    if (data == null || data.length < 4096) {
                        sendJson(sock, 400, err("bad_request", "文件太小，不像 APK"), null);
                        return;
                    }
                    java.io.File f = new java.io.File(ctx.getFilesDir(), "update.apk");
                    java.io.File tmp = new java.io.File(f.getAbsolutePath() + ".part");
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp);
                    fos.write(data);
                    fos.flush();
                    fos.close();
                    if (f.exists()) {
                        f.delete();
                    }
                    tmp.renameTo(f);
                    Store.get(ctx).log("update", "网页上传更新包：" + (data.length / 1024) + " KB");
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("size", data.length);
                    sendJson(sock, 200, o, null);
                } catch (Throwable e) {
                    sendJson(sock, 500, err("upload_failed", String.valueOf(e.getMessage())), null);
                }
                return;
            }
            if (path.startsWith("/rec/")) {
                if (!authed(headers) && !isLocal(remote)) {
                    sendJson(sock, 401, err("unauthorized", "请先登录"), null);
                    return;
                }
                serveRec(sock, path, headers);
                return;
            }
            if ("/plain".equals(path)) {
                sendText(sock, 200, "text/html; charset=utf-8",
                        "<meta charset=utf-8><h3>服务正常</h3><p>端口 " + port
                                + "，客户端 IP " + remote + "</p>", null);
                return;
            }
            // 静态页面
            serveAsset(sock, path);
        } catch (Exception e) {
            Log.w(TAG, "请求处理失败", e);
        } finally {
            try {
                sock.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void handleRpc(Socket sock, byte[] body, Map<String, String> headers, boolean local)
            throws IOException {
        try {
            boolean needPin = Cfg.get(ctx).bool("pin_required_lan") && !local;
            if (needPin && !authed(headers)) {
                sendJson(sock, 401, err("need_login", "需要先输入 PIN 码"), null);
                return;
            }
            JSONObject in = Json.parse(new String(body, "UTF-8"));
            String cmd = in.optString("cmd");
            JSONObject payload = in.optJSONObject("payload");
            JSONObject data = Core.api(ctx).dispatch(cmd, payload, local);
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("data", data);
            sendJson(sock, 200, out, null);
        } catch (ApiError e) {
            sendJson(sock, e.status, err(e.code, e.getMessage()), null);
        } catch (Exception e) {
            sendJson(sock, 500, err("internal", e.getClass().getSimpleName() + ": " + e.getMessage()), null);
        }
    }

    private boolean authed(Map<String, String> headers) {
        String tok = cookie(headers);
        if (tok == null || tok.length() == 0) {
            return false;
        }
        if (tokens.contains(tok)) {
            return true;
        }
        String saved = Cfg.get(ctx).str("lan_token");
        if (saved.length() > 0 && saved.equals(tok)) {
            tokens.add(tok);        // 命中就放回内存表，后面不用再读配置
            return true;
        }
        return false;
    }

    private static String cookie(Map<String, String> headers) {
        String c = headers.get("cookie");
        if (c == null) {
            return null;
        }
        for (String part : c.split(";")) {
            String p = part.trim();
            if (p.startsWith(COOKIE + "=")) {
                return p.substring(COOKIE.length() + 1);
            }
        }
        return null;
    }

    private static String randomToken() {
        return java.util.UUID.randomUUID().toString().replace("-", "");
    }

    private static boolean isLocal(String ip) {
        return ip != null && (ip.startsWith("127.") || "::1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip));
    }

    // ============================================================== 静态资源
    /**
     * 录像文件服务：{@code /rec/event/<文件名>} 与 {@code /rec/lesson/<文件名>}。
     *
     * <p>支持 Range 请求，浏览器里可以边下边播、拖动进度条。
     */
    private void serveRec(Socket sock, String path, Map<String, String> headers) throws IOException {
        String rest = path.substring("/rec/".length());
        String kind;
        String name;
        int slash = rest.indexOf('/');
        if (slash <= 0) {
            sendJson(sock, 404, err("not_found", "路径不完整"), null);
            return;
        }
        kind = rest.substring(0, slash);
        name = java.net.URLDecoder.decode(rest.substring(slash + 1), "UTF-8");
        // 防目录穿越
        if (name.contains("..") || name.contains("/") || name.contains("\\")) {
            sendJson(sock, 400, err("bad_name", "文件名不合法"), null);
            return;
        }
        com.xiaoli.xhzx.classcaller.core.Rec rec =
                com.xiaoli.xhzx.classcaller.core.Rec.get();
        if (rec == null) {
            sendJson(sock, 503, err("no_rec", "录制引擎未就绪"), null);
            return;
        }
        java.io.File dir;
        if ("lesson".equals(kind)) {
            dir = rec.lessonDir();
        } else if ("ring".equals(kind)) {
            dir = rec.ringDir();
        } else {
            dir = rec.eventDir();
        }
        java.io.File f = new java.io.File(dir, name);
        if (!f.exists() || !f.isFile()) {
            sendJson(sock, 404, err("not_found", "文件不存在"), null);
            return;
        }
        long total = f.length();
        long start = 0;
        long end = total - 1;
        String range = headers.get("range");
        boolean partial = false;
        if (range != null && range.startsWith("bytes=")) {
            try {
                String spec = range.substring(6).trim();
                int dash = spec.indexOf('-');
                if (dash >= 0) {
                    String a = spec.substring(0, dash).trim();
                    String b = spec.substring(dash + 1).trim();
                    if (a.length() > 0) {
                        start = Long.parseLong(a);
                    }
                    if (b.length() > 0) {
                        if (a.length() == 0) {
                            // "bytes=-1024" 表示"最后 1024 字节"，不是"前 1024 字节"
                            long tail = Long.parseLong(b);
                            start = Math.max(0, total - tail);
                            end = total - 1;
                        } else {
                            end = Long.parseLong(b);
                        }
                    }
                    if (end >= total) {
                        end = total - 1;
                    }
                    partial = true;
                }
            } catch (Exception ignored) {
                start = 0;
                end = total - 1;
                partial = false;
            }
        }
        long len = end - start + 1;
        StringBuilder hd = new StringBuilder();
        hd.append("Content-Type: video/mp4\r\n");
        hd.append("Accept-Ranges: bytes\r\n");
        hd.append("Content-Length: ").append(len).append("\r\n");
        if (partial) {
            hd.append("Content-Range: bytes ").append(start).append("-").append(end)
                    .append("/").append(total).append("\r\n");
        }
        java.io.OutputStream out = sock.getOutputStream();
        String head = "HTTP/1.1 " + (partial ? "206 Partial Content" : "200 OK") + "\r\n"
                + hd.toString() + "Connection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
        try {
            raf.seek(start);
            byte[] buf = new byte[64 * 1024];
            long left = len;
            while (left > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (n <= 0) {
                    break;
                }
                out.write(buf, 0, n);
                left -= n;
            }
        } finally {
            try {
                raf.close();
            } catch (Throwable ignored) {
            }
        }
        out.flush();
    }

    private void serveAsset(Socket sock, String path) throws IOException {
        String p = path;
        if (p == null || p.length() == 0 || "/".equals(p)) {
            p = "/index.html";
        }
        // 干净 URL：/roster → roster.html；/settings/personal → settings.html
        if (!p.startsWith("/static/") && !p.contains(".")) {
            String last = p.substring(p.lastIndexOf('/') + 1);
            if (last.length() == 0) {
                last = "index";
            }
            if ("personal".equals(last) || "network".equals(last)
                    || "control".equals(last) || "update".equals(last)) {
                p = "/settings.html";
            } else if ("login".equals(last)) {
                p = "/index.html";
            } else {
                p = "/" + last + ".html";
            }
        }
        if (p.contains("..")) {
            p = "/index.html";
        }
        String assetPath = "web" + p;
        byte[] data = readAsset(assetPath);
        if (data == null) {
            if (p.endsWith(".html")) {
                sendText(sock, 404, "text/html; charset=utf-8",
                        "<meta charset=utf-8><h3>页面没有打包进 APK</h3><p>" + assetPath
                                + "</p><p>请用 <code>python tools/fetch_web.py</code> 生成 assets/web 后重新打包。</p>",
                        null);
            } else {
                sendText(sock, 404, "text/plain; charset=utf-8", "404", null);
            }
            return;
        }
        String mime = mimeOf(p);
        sendBytes(sock, 200, mime, data, null);
    }

    private byte[] readAsset(String path) {
        InputStream in = null;
        try {
            in = ctx.getAssets().open(path);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (FileNotFoundException e) {
            return null;
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String mimeOf(String path) {
        String p = path.toLowerCase();
        if (p.endsWith(".html")) {
            return "text/html; charset=utf-8";
        }
        if (p.endsWith(".js")) {
            return "application/javascript; charset=utf-8";
        }
        if (p.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        if (p.endsWith(".json")) {
            return "application/json; charset=utf-8";
        }
        if (p.endsWith(".png")) {
            return "image/png";
        }
        if (p.endsWith(".svg")) {
            return "image/svg+xml";
        }
        if (p.endsWith(".ico")) {
            return "image/x-icon";
        }
        if (p.endsWith(".woff2")) {
            return "font/woff2";
        }
        return "application/octet-stream";
    }

    // ============================================================== 输出工具

    /** 局域网登录页（自带样式，不依赖 assets，任何老浏览器都能打开）。 */
    private static final String LOGIN_PAGE = ""
            + "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
            + "<meta name=viewport content=\"width=device-width,initial-scale=1\">"
            + "<title>班级叫号器 · 登录</title><style>"
            + "*{box-sizing:border-box}body{margin:0;min-height:100vh;display:flex;"
            + "align-items:center;justify-content:center;background:#f4f6fb;"
            + "font-family:system-ui,-apple-system,'Microsoft YaHei',sans-serif;color:#1b2233}"
            + ".card{width:min(92vw,380px);background:#fff;border-radius:18px;padding:26px 22px;"
            + "box-shadow:0 18px 40px rgba(20,30,60,.12)}"
            + "h1{margin:0 0 6px;font-size:20px}p{margin:0 0 18px;color:#6b7488;font-size:13px}"
            + "input{width:100%;padding:13px 14px;font-size:20px;letter-spacing:.28em;"
            + "border:1px solid #d8deea;border-radius:12px;text-align:center;outline:none}"
            + "input:focus{border-color:#2a5bd7;box-shadow:0 0 0 3px rgba(42,91,215,.14)}"
            + "button{margin-top:14px;width:100%;padding:13px;border:0;border-radius:12px;"
            + "background:#2a5bd7;color:#fff;font-size:16px;font-weight:600;cursor:pointer}"
            + "button:disabled{opacity:.6}#msg{margin-top:12px;min-height:18px;color:#d33;font-size:13px;"
            + "text-align:center}</style></head><body><form class=card id=f>"
            + "<h1>班级叫号器</h1><p>请输入教室设备上显示的 PIN 码</p>"
            + "<input id=pin name=pin type=password inputmode=numeric autocomplete=off "
            + "placeholder=\"PIN\" maxlength=12 autofocus>"
            + "<button id=go>进入</button><div id=msg></div></form><script>"
            + "(function(){var q=new URLSearchParams(location.search);"
            + "var next=q.get('next')||'/';if(next.indexOf('/login')===0)next='/';"
            + "document.getElementById('f').onsubmit=function(e){e.preventDefault();"
            + "var b=document.getElementById('go'),m=document.getElementById('msg');"
            + "b.disabled=true;m.textContent='';"
            + "fetch('/api/auth/login',{method:'POST',headers:{'Content-Type':'application/json'},"
            + "credentials:'same-origin',body:JSON.stringify({pin:document.getElementById('pin').value})})"
            + ".then(function(r){return r.json().then(function(j){return{r:r,j:j}});})"
            + ".then(function(x){if(x.r.ok&&x.j.ok){location.href=next;}"
            + "else{m.textContent=(x.j&&x.j.error)||'PIN 不正确';b.disabled=false;"
            + "document.getElementById('pin').select();}})"
            + ".catch(function(e){m.textContent='连不上设备：'+e;b.disabled=false;});};})();"
            + "</script></body></html>";


    /**
     * 从 multipart/form-data 里抠出第一个文件：返回 {文件名, 字节}。
     *
     * <p>只做最小可用解析（表单只有一两个字段），不引第三方库。
     */
    private static Object[] multipartFile(byte[] body, String boundary) {
        if (body == null || body.length == 0 || boundary == null || boundary.length() == 0) {
            return null;
        }
        String marker = "--" + boundary;
        int pos = indexOf(body, marker.getBytes(), 0);
        while (pos >= 0) {
            int headStart = pos + marker.length();
            int headEnd = indexOf(body, "\r\n\r\n".getBytes(), headStart);
            if (headEnd < 0) {
                break;
            }
            String head = new String(body, headStart, headEnd - headStart,
                    java.nio.charset.Charset.forName("UTF-8"));
            String name = "";
            int fi = head.indexOf("filename=\"");
            if (fi >= 0) {
                int s2 = fi + 10;
                int e2 = head.indexOf('"', s2);
                if (e2 > s2) {
                    name = head.substring(s2, e2);
                }
            }
            int dataStart = headEnd + 4;
            int dataEnd = indexOf(body, ("\r\n" + marker).getBytes(), dataStart);
            if (dataEnd < 0) {
                dataEnd = body.length;
            }
            if (name.length() > 0 && dataEnd > dataStart) {
                byte[] data = new byte[dataEnd - dataStart];
                System.arraycopy(body, dataStart, data, 0, data.length);
                return new Object[]{name, data};
            }
            pos = indexOf(body, marker.getBytes(), dataEnd);
        }
        return null;
    }

    private static int indexOf(byte[] hay, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private void sendJson(Socket sock, int status, JSONObject obj, String extraHeader) throws IOException {
        sendText(sock, status, "application/json; charset=utf-8", obj.toString(), extraHeader);
    }

    private JSONObject err(String code, String message) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("code", code);
            o.put("error", message);
        } catch (Exception ignored) {
        }
        return o;
    }

    private void sendText(Socket sock, int status, String mime, String text, String extraHeader)
            throws IOException {
        sendBytes(sock, status, mime, text == null ? new byte[0] : text.getBytes("UTF-8"), extraHeader);
    }

    private void sendBytes(Socket sock, int status, String mime, byte[] data, String extraHeader)
            throws IOException {
        OutputStream out = sock.getOutputStream();
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(' ').append(statusText(status)).append("\r\n");
        sb.append("Content-Type: ").append(mime).append("\r\n");
        sb.append("Content-Length: ").append(data.length).append("\r\n");
        sb.append("Cache-Control: no-store\r\n");
        sb.append("X-Content-Type-Options: nosniff\r\n");
        sb.append("Connection: close\r\n");
        if (extraHeader != null) {
            sb.append(extraHeader).append("\r\n");
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes("UTF-8"));
        out.write(data);
        out.flush();
    }

    private static String statusText(int code) {
        switch (code) {
            case 200:
                return "OK";
            case 400:
                return "Bad Request";
            case 401:
                return "Unauthorized";
            case 403:
                return "Forbidden";
            case 404:
                return "Not Found";
            case 409:
                return "Conflict";
            case 500:
                return "Internal Server Error";
            case 503:
                return "Service Unavailable";
            default:
                return "OK";
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        boolean any = false;
        while ((c = in.read()) >= 0) {
            any = true;
            if (c == '\n') {
                break;
            }
            if (c != '\r') {
                bos.write(c);
            }
        }
        if (!any && bos.size() == 0) {
            return null;
        }
        return new String(bos.toByteArray(), "UTF-8");
    }
}
