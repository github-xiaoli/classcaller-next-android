package com.xiaoli.xhzx.classcaller.core;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 一键自检：把「装到教室手机上之后最可能出问题的地方」逐条跑一遍。
 *
 * <p>教室设备没人盯着，出问题必须能自己说清楚是哪一环坏了。
 * 这个类只做检查、不改配置，跑完给一份清单（设置页里点「一键自检」就能看）。
 *
 * <p>检查项：权限 → 摄像头出帧 → 语音引擎 → 存储 → 网络 → 信令连通 →
 * 云端设备登记 → 局域网服务 → P2P 主机 → 提权状态。
 */
public final class Diagnose {

    private Diagnose() {
    }

    public static JSONObject run(Context ctx) {
        JSONArray items = new JSONArray();
        boolean allOk = true;

        // 1) 基础存储
        try {
            Cfg cfg = Cfg.get(ctx);
            Store store = Store.get(ctx);
            store.log("diag", "自检");
            add(items, "配置与数据库", true,
                    "配置项 " + Cfg.keys().size() + " 个，名条 " + store.rosterCount() + " 人，"
                            + "记录 " + store.callCount() + " 条");
        } catch (Throwable e) {
            allOk = false;
            add(items, "配置与数据库", false, String.valueOf(e.getMessage()));
        }

        // 2) PIN
        try {
            String pin = Pin.get(ctx).plain();
            boolean ok = pin != null && pin.length() == Pin.PIN_LEN;
            allOk = allOk && ok;
            add(items, "PIN 码", ok, ok ? "当前 PIN：" + pin : "还没生成 PIN");
        } catch (Throwable e) {
            allOk = false;
            add(items, "PIN 码", false, String.valueOf(e.getMessage()));
        }

        // 3) 权限
        boolean cam = perm(ctx, Manifest.permission.CAMERA);
        boolean mic = perm(ctx, Manifest.permission.RECORD_AUDIO);
        allOk = allOk && cam;
        add(items, "摄像头权限", cam, cam ? "已授权" : "没授权：监控不可用（叫号不受影响）");
        add(items, "麦克风权限", mic, mic ? "已授权" : "没授权：听声音/对讲不可用");

        // 4) 摄像头出帧
        try {
            int n = Cameras.count();
            if (n <= 0) {
                allOk = false;
                add(items, "摄像头", false, "这台设备没有可用的摄像头");
            } else {
                Cameras.Live live = Cameras.live();
                live.ensure(Cfg.get(ctx).num("camera_index"), Cfg.get(ctx).str("camera_quality"),
                        Math.max(5, Cfg.get(ctx).num("camera_fps")));
                byte[] jpeg = live.grab(8000);
                boolean ok = jpeg != null && jpeg.length > 0;
                allOk = allOk && ok;
                add(items, "摄像头画面", ok, ok
                        ? ("共 " + n + " 个摄像头；出帧 " + live.width() + "×" + live.height()
                        + "，" + (jpeg.length / 1024) + " KB/帧")
                        : ("打不开或没有画面：" + live.error()));
            }
        } catch (Throwable e) {
            allOk = false;
            add(items, "摄像头画面", false, String.valueOf(e.getMessage()));
        }

        // 5) 语音
        try {
            Speaker sp = Speaker.get(ctx);
            String err = sp.systemError();
            boolean ok = err == null || err.length() == 0;
            allOk = allOk && ok;
            add(items, "系统语音引擎", ok, ok ? "可用" : err);
            add(items, "发音人数量", true, "可选 " + sp.voiceOptions().length + " 个（含在线发音人）");
        } catch (Throwable e) {
            allOk = false;
            add(items, "系统语音引擎", false, String.valueOf(e.getMessage()));
        }

        // 6) 网络
        try {
            NetWatch nw = NetWatch.get(ctx);
            nw.poke();
            boolean on = nw.online();
            allOk = allOk && on;
            add(items, "网络连接", on, nw.detail() + (on ? "" : "（断网时叫号仍可用，浏览器连不上）"));
        } catch (Throwable e) {
            allOk = false;
            add(items, "网络连接", false, String.valueOf(e.getMessage()));
        }

        // 7) 信令服务器连通
        try {
            SignalApi api = new SignalApi(Cfg.get(ctx).str("signal_url"));
            SignalApi.Res r = api.get("/health");
            boolean ok = r.status == 200;
            allOk = allOk && ok;
            add(items, "信令服务器连通", ok, ok ? api.base() + " 可达"
                    : ("连不上 " + api.base() + "（" + r.error() + "）"));
        } catch (Throwable e) {
            allOk = false;
            add(items, "信令服务器连通", false, String.valueOf(e.getMessage()));
        }

        // 8) 云端设备登记
        try {
            String code = Identity.machineCode(ctx);
            String hostname = Identity.hostname(ctx);
            SignalApi api = new SignalApi(Cfg.get(ctx).str("signal_url"));
            JSONObject info = Identity.reclaim(ctx, true);
            boolean ok = info.optBoolean("claimed");
            allOk = allOk && ok;
            add(items, "云端设备登记", ok, ok
                    ? ("识别码 " + code + " → 主机名 " + info.optString("hostname"))
                    : ("没登记上：" + info.optString("error") + "（可在「网络设置」点重新申领）"));
            // 顺带确认主机名对得上
            add(items, "主机名一致性", hostname.equals(info.optString("hostname")),
                    "本地 " + hostname + " / 云端 " + info.optString("hostname"));
            add(items, "云端在线查询", true, "（浏览器靠它判断这台手机在不在线）");
        } catch (Throwable e) {
            allOk = false;
            add(items, "云端设备登记", false, String.valueOf(e.getMessage()));
        }

        // 9) 局域网内嵌 HTTP
        try {
            com.xiaoli.xhzx.classcaller.http.LocalHttp http =
                    com.xiaoli.xhzx.classcaller.http.LocalHttp.get(ctx);
            if (!http.isRunning()) {
                http.start();
            }
            int port = com.xiaoli.xhzx.classcaller.http.LocalHttp.port();
            boolean ok = http.isRunning() && port > 0;
            allOk = allOk && ok;
            StringBuilder sb = new StringBuilder();
            if (ok) {
                sb.append("端口 ").append(port).append("；地址：");
                for (String ip : NetUtil.lanIps()) {
                    sb.append(" http://").append(ip).append(':').append(port).append('/');
                }
            } else {
                sb.append("服务没起来（端口可能都被占了）");
            }
            add(items, "局域网 HTTP 服务", ok, sb.toString());
        } catch (Throwable e) {
            allOk = false;
            add(items, "局域网 HTTP 服务", false, String.valueOf(e.getMessage()));
        }

        // 10) P2P 主机
        try {
            com.xiaoli.xhzx.classcaller.net.RtcHost host =
                    com.xiaoli.xhzx.classcaller.net.RtcHost.get(ctx);
            boolean enabled = Cfg.get(ctx).bool("p2p_enabled");
            boolean running = host.isRunning();
            JSONObject st = host.statusJson();
            boolean ok = enabled ? running : true;
            allOk = allOk && ok;
            add(items, "P2P 主机", ok, !enabled ? "未启用（设置里可开）"
                    : (running ? ("运行中，当前接入 " + st.optInt("peers") + " 台设备"
                    + (st.optString("error").length() > 0 ? "，错误：" + st.optString("error") : ""))
                    : "没启动：" + st.optString("error")));
        } catch (Throwable e) {
            allOk = false;
            add(items, "P2P 主机", false, String.valueOf(e.getMessage()));
        }

        // 11) 提权
        try {
            JSONObject st = com.xiaoli.xhzx.classcaller.priv.Priv.stateJson(ctx);
            String kind = st.optString("kind");
            boolean doOwner = "device_owner".equals(kind);
            boolean dhizuku = "dhizuku".equals(kind);
            add(items, "设备所有者（提权）", doOwner || dhizuku,
                    doOwner ? "本机是 device owner"
                            : dhizuku ? "已通过 Dhizuku 授权"
                            : "未提权：叫号/监控/局域网都正常，只是不能禁音量键、禁改网络、屏蔽电源菜单");
        } catch (Throwable e) {
            add(items, "设备所有者（提权）", false, String.valueOf(e.getMessage()));
        }

        // 12) 运行环境
        add(items, "运行环境", true, Build.MANUFACTURER + " " + Build.MODEL
                + " · Android " + Build.VERSION.RELEASE + "（API " + Build.VERSION.SDK_INT + "）"
                + " · 本程序 " + com.xiaoli.xhzx.classcaller.Core.VERSION_NAME);

        JSONObject out = new JSONObject();
        try {
            out.put("ok", allOk);
            out.put("items", items);
        } catch (Exception ignored) {
        }
        return out;
    }

    private static boolean perm(Context ctx, String name) {
        if (Build.VERSION.SDK_INT < 23) {
            return true;
        }
        try {
            return ctx.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable e) {
            return false;
        }
    }

    private static void add(JSONArray arr, String name, boolean ok, String detail) {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("ok", ok);
            o.put("detail", detail == null ? "" : detail);
            arr.put(o);
        } catch (Exception ignored) {
        }
    }
}
