package com.xiaoli.xhzx.classcaller.core;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

import java.security.MessageDigest;
import java.util.Locale;

/**
 * 设备身份：识别码 + 主机名。
 *
 * <p>原项目用「机器 GUID + 网卡 + 计算机名 + 系统盘序列号」拼出 12 位识别码；
 * 安卓这边用「ANDROID_ID + 指纹 + 型号序列号」拼，换机会变、同机重装一般不变。
 * 识别码只用来向信令服务器申领主机名，不上传别的任何东西。
 */
public final class Identity {

    private static final String HOSTNAME_RE = "[a-z0-9][a-z0-9-]{2,22}[a-z0-9]";

    private Identity() {
    }

    public static String machineCode(Context ctx) {
        String cached = Cfg.get(ctx).str("device_code");
        if (cached != null && cached.length() >= 6) {
            return cached;
        }
        String androidId = "";
        try {
            androidId = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Exception ignored) {
        }
        if (androidId == null) {
            androidId = "";
        }
        StringBuilder raw = new StringBuilder();
        raw.append(androidId).append('|')
                .append(Build.FINGERPRINT).append('|')
                .append(Build.MANUFACTURER).append('|')
                .append(Build.MODEL).append('|')
                .append(Build.BOARD).append('|')
                .append(Build.VERSION.SDK_INT);
        String code = sha256Hex(raw.toString()).substring(0, 12).toUpperCase(Locale.US);
        Cfg.get(ctx).update(one("device_code", code));
        return code;
    }

    public static String shortCode(Context ctx) {
        String code = machineCode(ctx).toLowerCase(Locale.US);
        return code.length() >= 6 ? code.substring(0, 6) : code;
    }

    public static String defaultHostname(Context ctx) {
        return "cc-" + shortCode(ctx);
    }

    /** 主机名归一化：小写、空格/下划线转连字符、去非法字符、最多 24 位。 */
    public static String normalizeHostname(String name) {
        String s = name == null ? "" : name.trim().toLowerCase(Locale.US);
        s = s.replace(' ', '-').replace('_', '-');
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-') {
                sb.append(c);
            }
        }
        String[] parts = sb.toString().split("-");
        StringBuilder out = new StringBuilder();
        for (String p : parts) {
            if (p.length() == 0) {
                continue;
            }
            if (out.length() > 0) {
                out.append('-');
            }
            out.append(p);
        }
        String r = out.toString();
        return r.length() > 24 ? r.substring(0, 24) : r;
    }

    public static boolean validHostname(String name) {
        if (name == null) {
            return false;
        }
        return name.matches(HOSTNAME_RE);
    }

    /** 申请中的主机名（没申领过就用默认的 cc-xxxxxx）。 */
    public static String hostname(Context ctx) {
        String h = Cfg.get(ctx).str("hostname");
        if (h == null || h.length() == 0) {
            h = defaultHostname(ctx);
        }
        return h;
    }

    public static String deviceName(Context ctx) {
        String n = Cfg.get(ctx).str("device_name");
        if (n == null || n.length() == 0) {
            n = Build.MODEL + " 教室手机";
        }
        return n;
    }

    static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : dig) {
                sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }

    // ---------------------------------------------------- 申领主机名（云端）
    private static final long TTL = 300 * 1000L;
    private static String cachedJson;
    private static long cachedTs;

    /**
     * 确保本机有识别码、并把主机名向信令服务器申领一次（对应桌面版的 ensure_identity）。
     *
     * <p>信令服务器要求「设备识别码已登记」，否则主机连不上；
     * 主机名被别人占了会自动退回默认的 {@code cc-xxxxxx}，保证还能用。
     */
    public static synchronized org.json.JSONObject reclaim(Context ctx) {
        return reclaim(ctx, false);
    }

    public static synchronized org.json.JSONObject reclaim(Context ctx, boolean force) {
        if (!force && cachedJson != null && System.currentTimeMillis() - cachedTs < TTL) {
            return Json.parse(cachedJson);
        }
        Cfg cfg = Cfg.get(ctx);
        String code = machineCode(ctx);
        String hostname = normalizeHostname(cfg.str("hostname"));
        if (hostname.length() == 0) {
            hostname = defaultHostname(ctx);
        }
        String name = deviceName(ctx);
        java.util.Map<String, Object> patch = new java.util.HashMap<String, Object>();
        patch.put("device_code", code);
        patch.put("hostname", hostname);
        patch.put("device_name", name);
        cfg.update(patch);

        SignalApi api = new SignalApi(cfg.str("signal_url"));
        String err = api.claim(code, hostname, name);
        boolean claimed = err == null;
        if (!claimed) {
            String fallback = defaultHostname(ctx);
            if (!fallback.equals(hostname)) {
                String err2 = api.claim(code, fallback, name);
                if (err2 == null) {
                    hostname = fallback;
                    claimed = true;
                    err = null;
                    cfg.update(one("hostname", hostname));
                } else {
                    err = err2;
                }
            }
        }
        if (claimed) {
            cfg.update(one("device_registered", true));
        }
        org.json.JSONObject device = new org.json.JSONObject();
        org.json.JSONObject out = new org.json.JSONObject();
        try {
            device.put("code", code);
            device.put("hostname", hostname);
            device.put("name", name);
            device.put("is_self", true);
            out.put("code", code);
            out.put("hostname", hostname);
            out.put("name", name);
            out.put("claimed", claimed);
            out.put("registered", claimed);
            out.put("error", err == null ? "" : err);
            out.put("device", device);
            out.put("local", true);
        } catch (Exception ignored) {
        }
        cachedJson = out.toString();
        cachedTs = System.currentTimeMillis();
        return out;
    }

    public static void invalidateCache() {
        cachedJson = null;
        cachedTs = 0;
    }

    private static java.util.Map<String, Object> one(String k, Object v) {
        java.util.Map<String, Object> m = new java.util.HashMap<String, Object>();
        m.put(k, v);
        return m;
    }
}
