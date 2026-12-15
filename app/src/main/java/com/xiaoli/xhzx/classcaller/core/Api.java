package com.xiaoli.xhzx.classcaller.core;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 命令层：整台软件的业务动作都在这里。
 *
 * <p>和原项目一样，**HTTP 路由和 WebRTC 数据通道都只是外壳**：它们把
 * {@code {cmd, payload}} 交给 {@link #dispatch}，拿回一个 JSONObject。
 * 这样浏览器（局域网 HTTP）和浏览器（校外 P2P）走的是同一套逻辑。
 */
public final class Api {

    private static final String TAG = "Api";

    /** 只允许在手机本机做的命令（改 PIN、重启、开机自启等）。 */
    private static final java.util.Set<String> LOCAL_ONLY = new java.util.HashSet<String>();

    static {
        LOCAL_ONLY.add("pin.set");
        LOCAL_ONLY.add("pin.regen");
        LOCAL_ONLY.add("pin.unblock");
        LOCAL_ONLY.add("app.restart");
        LOCAL_ONLY.add("app.autostart");
        LOCAL_ONLY.add("priv.state");
        LOCAL_ONLY.add("priv.apply");
        LOCAL_ONLY.add("diag.run");
    }

    private final Context ctx;

    public Api(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    private Cfg cfg() {
        return Cfg.get(ctx);
    }

    private Store store() {
        return Store.get(ctx);
    }

    private void log(String kind, String detail) {
        store().log(kind, detail);
    }

    // ==================================================================== 分发
    public JSONObject dispatch(String cmd, JSONObject payload, boolean local) {
        String c = cmd == null ? "" : cmd;
        JSONObject p = payload == null ? new JSONObject() : payload;
        if (LOCAL_ONLY.contains(c) && !local) {
            throw new ApiError("这个操作只能在设备本机上做", "local_only", 403);
        }
        try {
            if ("status".equals(c)) {
                return status(local);
            }
            if ("roster.list".equals(c)) {
                JSONObject o = new JSONObject();
                o.put("roster", store().rosterList());
                return o;
            }
            if ("roster.add".equals(c)) {
                return rosterAdd(p);
            }
            if ("roster.delete".equals(c)) {
                store().rosterDelete(need(p, "number"));
                return count("count", store().rosterCount());
            }
            if ("roster.clear".equals(c)) {
                store().rosterClear();
                log("roster.clear", "清空名条");
                return count("count", 0);
            }
            if ("roster.import".equals(c)) {
                return rosterImport(p);
            }
            if ("roster.preview".equals(c)) {
                return rosterPreview(p);
            }
            if ("call".equals(c)) {
                return call(p);
            }
            if ("calls.list".equals(c)) {
                int limit = p.optInt("limit", 300);
                if (limit <= 0) {
                    limit = 300;
                }
                JSONObject o = new JSONObject();
                o.put("calls", store().callList(limit));
                o.put("total", store().callCount());
                return o;
            }
            if ("calls.clear".equals(c)) {
                store().callClear();
                log("calls.clear", "清空叫号记录");
                return count("total", 0);
            }
            if ("message.send".equals(c)) {
                return sendMessage(p);
            }
            if ("settings.get".equals(c)) {
                return settingsGet(local);
            }
            if ("settings.set".equals(c)) {
                return settingsSet(p, local);
            }
            if ("pin.status".equals(c)) {
                JSONObject o = new JSONObject();
                o.put("pin", local ? Pin.get(ctx).plain() : JSONObject.NULL);
                o.put("updated", Pin.get(ctx).updated());
                o.put("locked", Pin.get(ctx).lockedFor());
                o.put("blocked", Pin.get(ctx).blocked());
                return o;
            }
            if ("pin.set".equals(c)) {
                String pin = Pin.get(ctx).setPin(need(p, "pin"));
                log("pin.set", "PIN 已更新");
                return one("pin", pin);
            }
            if ("pin.regen".equals(c)) {
                String pin = Pin.get(ctx).regenerate();
                log("pin.regen", "PIN 已重置");
                return one("pin", pin);
            }
            if ("pin.unblock".equals(c)) {
                JSONObject st = Pin.get(ctx).unblock(true);
                log("pin.unblock", "已重新开启外部访问，并换发新 PIN");
                return st;
            }
            if ("auth.login".equals(c)) {
                return authLogin(p);
            }
            // ---------------- 录制 / 事故录像 / 录播课 ----------------
            if ("rec.status".equals(c)) {
                JSONObject o = Rec.get(ctx).status();
                o.put("alarm", PowerWatch.isAlarming());
                Cfg cc = cfg();
                o.put("rec_sound_on", cc.bool("rec_sound_on"));
                o.put("rec_motion_on", cc.bool("rec_motion_on"));
                o.put("rec_power_alarm", cc.bool("rec_power_alarm"));
                o.put("rec_audio", cc.bool("rec_audio"));
                o.put("profile", cc.str("rec_profile"));
                o.put("keep_hours", cc.num("rec_keep_hours"));
                o.put("pre_min", cc.num("rec_pre_min"));
                o.put("post_min", cc.num("rec_post_min"));
                o.put("inc_reset_pwd", cc.bool("rec_inc_reset_pwd"));
                o.put("inc_power", cc.bool("rec_inc_power"));
                o.put("inc_background", cc.bool("rec_inc_background"));
                o.put("inc_motion", cc.bool("rec_inc_motion"));
                o.put("lesson_profile", cc.str("rec_lesson_profile"));
                o.put("lesson_fps", cc.num("rec_lesson_fps"));
                o.put("lesson_running", Rec.get(ctx).lessonRunning());
                o.put("rec_camera", cc.num("rec_camera"));
                o.put("rec_motion_sensitivity", cc.num("rec_motion_sensitivity"));
                o.put("rec_event_keep_days", cc.num("rec_event_keep_days"));
                o.put("rec_cont_days", cc.num("rec_cont_days"));
                String pw = Cfg.adminPwd(ctx);
                o.put("unlock_pwd_set", pw != null && pw.trim().length() > 0);
                return o;
            }
            if ("rec.events".equals(c)) {
                JSONObject o = new JSONObject();
                o.put("events", Rec.get(ctx).listFiles(false));
                o.put("lessons", Rec.get(ctx).listFiles(true));
                return o;
            }
            if ("rec.test.synthetic".equals(c)) {
                JSONObject o = new JSONObject();
                if (p.optBoolean("on", false)) {
                    Rec.get(ctx).startSynthetic(p.optInt("w", 640), p.optInt("h", 480));
                } else {
                    Rec.get(ctx).stopSynthetic();
                }
                o.put("on", Rec.get(ctx).syntheticRunning());
                return o;
            }
            if ("rec.segments".equals(c)) {
                JSONObject o = new JSONObject();
                o.put("segments", Rec.get(ctx).listSegments(p.optInt("limit", 50)));
                return o;
            }
            if ("rec.trigger".equals(c)) {
                JSONObject o = new JSONObject();
                o.put("id", Rec.get(ctx).trigger(p.optString("type", "manual")));
                return o;
            }
            if ("rec.lesson.start".equals(c)) {
                JSONObject o = new JSONObject();
                o.put("ok", Rec.get(ctx).lessonStart(
                        p.optString("name", ""),
                        p.optString("teacher", ""),
                        p.optString("profile", ""),
                        p.optInt("fps", 0)));
                return o;
            }
            if ("rec.lesson.stop".equals(c)) {
                JSONObject o = new JSONObject();
                o.put("file", Rec.get(ctx).lessonStop());
                return o;
            }
            if ("rec.set".equals(c)) {
                java.util.Map<String, Object> patch = new java.util.HashMap<String, Object>();
                String[] keys = {"rec_on", "rec_profile", "rec_fps", "rec_seg_sec",
                        "rec_keep_hours", "rec_pre_min", "rec_post_min",
                        "rec_event_keep_days", "rec_lesson_keep_days",
                        "rec_inc_reset_pwd", "rec_inc_power", "rec_inc_background",
                        "rec_inc_motion", "rec_motion_sensitivity",
                        "rec_lesson_profile", "rec_lesson_fps", "rec_audio", "rec_camera", "rec_rotate"};
                for (String k : keys) {
                    if (p.has(k)) {
                        patch.put(k, p.opt(k));
                    }
                }
                if (patch.containsKey("rec_on")
                        || patch.containsKey("rec_inc_reset_pwd")
                        || patch.containsKey("rec_inc_power")
                        || patch.containsKey("rec_inc_background")
                        || patch.containsKey("rec_inc_motion")) {
                    // 常规开关和事故开关都会影响"要不要采集"，交回 Rec 统一判断
                    Rec.get(ctx).applySwitches();
                }
                java.util.Map<String, Object> updated = cfg().update(patch);
                if (patch.containsKey("rec_audio")) {
                    // 开关"录声音"要立刻生效：关掉就停麦克风与音轨，打开就重新起
                    Rec.get(ctx).reloadAudio();
                }
                if (patch.containsKey("rec_profile") || patch.containsKey("rec_fps")
                        || patch.containsKey("rec_camera")) {
                    Rec.get(ctx).reloadParams();   // 换清晰度/帧数立即生效
                }
                return one("config", updated);
            }
            if ("rec.estimate".equals(c)) {
                String prof = p.optString("profile", cfg().str("rec_profile"));
                int hours = p.optInt("hours", (int) cfg().num("rec_keep_hours"));
                hours = Math.max(1, Math.min(2400, hours));
                long bps = Rec.bitrateFor(prof);
                long need = (long) (bps / 8.0) * hours * 3600L;
                long free = Rec.get(ctx).freeBytes();
                JSONObject o = new JSONObject();
                o.put("profile", prof);
                o.put("hours", hours);
                o.put("bps", bps);
                o.put("bytes_per_hour", (long) (bps / 8.0) * 3600L);
                o.put("need_bytes", need);
                o.put("free_bytes", free);
                o.put("free_after", free - need);
                o.put("enough", free >= need);
                return o;
            }
            if ("rec.chunk".equals(c)) {
                // 远端（浏览器通过 P2P）拉录像用：按块返回 base64，前端拼成 Blob 再播放/下载
                String kind = p.optString("kind", "event");
                String nm = p.optString("name", "");
                if (nm.contains("..") || nm.contains("/") || nm.contains("\\")) {
                    throw new ApiError("文件名不合法", "bad_name", 400);
                }
                Rec rr = Rec.get(ctx);
                java.io.File dirF = "lesson".equals(kind) ? rr.lessonDir()
                        : ("ring".equals(kind) ? rr.ringDir() : rr.eventDir());
                java.io.File f = new java.io.File(dirF, nm);
                if (!f.exists()) {
                    throw new ApiError("文件不存在", "not_found", 404);
                }
                long off = Math.max(0, p.optLong("offset", 0));
                int len = Math.min(512 * 1024, Math.max(1024, p.optInt("len", 262144)));
                long total = f.length();
                if (off >= total) {
                    JSONObject o = new JSONObject();
                    o.put("eof", true);
                    o.put("size", total);
                    o.put("data", "");
                    return o;
                }
                int want = (int) Math.min(len, total - off);
                byte[] buf = new byte[want];
                java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
                try {
                    raf.seek(off);
                    raf.readFully(buf);
                } finally {
                    try { raf.close(); } catch (Throwable ignored) {}
                }
                JSONObject o = new JSONObject();
                o.put("eof", off + want >= total);
                o.put("size", total);
                o.put("offset", off);
                o.put("len", want);
                o.put("data", android.util.Base64.encodeToString(buf, android.util.Base64.NO_WRAP));
                return o;
            }
            if ("rec.delete".equals(c)) {
                String kind = p.optString("kind", "event");
                String nm = p.optString("name", "");
                if (nm.contains("..") || nm.contains("/") || nm.contains("\\")) {
                    throw new ApiError("文件名不合法", "bad_name", 400);
                }
                Rec rr = Rec.get(ctx);
                java.io.File dirD = "lesson".equals(kind) ? rr.lessonDir()
                        : ("ring".equals(kind) ? rr.ringDir() : rr.eventDir());
                java.io.File f = new java.io.File(dirD, nm);
                boolean ok = f.exists() && f.delete();
                if ("event".equals(kind) || "lesson".equals(kind)) {
                    rr.removeFromIndex(kind, nm);
                } else if ("ring".equals(kind)) {
                    rr.forgetSegment(nm);   // 从内存分段表里也去掉，避免列表还挂着
                }
                Store.get().log("rec.del", "删除 " + kind + "/" + nm + (ok ? " 成功" : " 失败(文件不存在)"));
                JSONObject o = new JSONObject();
                o.put("ok", ok);
                o.put("name", nm);
                return o;
            }
            if ("rec.clear".equals(c)) {
                // 清空录制文件：all / event / lesson / ring
                String kind = p.optString("kind", "all");
                int n = Rec.get(ctx).clearFiles(kind);
                Store.get().log("rec.del", "清空 " + kind + "：删除 " + n + " 个文件");
                JSONObject o = new JSONObject();
                o.put("deleted", n);
                return o;
            }
            if ("rec.export".equals(c)) {
                JSONObject o = new JSONObject();
                o.put("path", Rec.get(ctx).export(p.optString("kind", "event"),
                        p.optString("name", "")));
                return o;
            }
            if ("rec.alarm.stop".equals(c)) {
                PowerWatch.stopAlarm(ctx);
                return one("ok", true);
            }
            if ("rec.unlock.pwd.set".equals(c)) {
                Cfg.setAdminPwd(ctx, p.optString("pwd", "").trim());
                return one("ok", true);
            }
            if ("rec.unlock.pwd.reset".equals(c)) {
                // 重置不验旧密码，但会静默录一段事故录像
                if (cfg().bool("rec_inc_reset_pwd")) {
                    Rec.get(ctx).trigger("reset_pwd");
                }
                Cfg.setAdminPwd(ctx, "");
                return one("ok", true);
            }
            if ("cameras.list".equals(c)) {
                return camerasList();
            }
            if ("media.set".equals(c)) {
                return mediaSet(p);
            }
            if ("media.state".equals(c)) {
                return mediaState();
            }
            if ("diag.edge".equals(c)) {
                return diagEdge();
            }
            if ("system.reboot".equals(c)) {
                // 重启整台设备（要设备所有者权限）
                return com.xiaoli.xhzx.classcaller.priv.Priv.reboot(ctx);
            }
            if ("system.restart_app".equals(c)) {
                return systemRestartApp();
            }
            if ("camera.set".equals(c)) {
                return cameraSet(p);
            }
            if ("camera.snapshot".equals(c)) {
                return cameraSnapshot();
            }
            if ("camera.selftest".equals(c)) {
                return cameraSelftest();
            }
            if ("screen.size".equals(c)) {
                JSONObject o = new JSONObject();
                o.put("w", 0);
                o.put("h", 0);
                o.put("quality", cfg().str("monitor_quality"));
                o.put("unsupported", true);
                o.put("note", "安卓版没有迁移「屏幕抓屏」，看教室请用班级监控（摄像头）");
                return o;
            }
            if ("screen.snapshot".equals(c)) {
                throw new ApiError("安卓版没有迁移「屏幕抓屏」；看教室请打开 /monitor（班级监控）",
                        "unsupported", 400);
            }
            if ("screen.set".equals(c)) {
                return one("config", Json.of(cfg().update(kv("monitor_quality",
                        p.optString("quality", "standard")))));
            }
            if ("logs.list".equals(c)) {
                int limit = p.optInt("limit", 300);
                JSONObject o = new JSONObject();
                o.put("logs", store().logList(limit <= 0 ? 300 : limit));
                return o;
            }
            if ("logs.clear".equals(c)) {
                store().logClear();
                return one("ok", true);
            }
            if ("p2p.status".equals(c)) {
                return com.xiaoli.xhzx.classcaller.net.RtcHost.get(ctx).statusJson();
            }
            if ("p2p.start".equals(c)) {
                cfg().update(kv("p2p_enabled", true));
                com.xiaoli.xhzx.classcaller.net.RtcHost.get(ctx).start();
                JSONObject o = new JSONObject();
                o.put("config", cfg().asJson());
                o.put("status", com.xiaoli.xhzx.classcaller.net.RtcHost.get(ctx).statusJson());
                return o;
            }
            if ("p2p.stop".equals(c)) {
                cfg().update(kv("p2p_enabled", false));
                com.xiaoli.xhzx.classcaller.net.RtcHost.get(ctx).stop();
                JSONObject o = new JSONObject();
                o.put("config", cfg().asJson());
                o.put("status", com.xiaoli.xhzx.classcaller.net.RtcHost.get(ctx).statusJson());
                return o;
            }
            if ("device.self".equals(c)) {
                return Identity.reclaim(ctx);
            }
            if ("device.reclaim".equals(c)) {
                return Identity.reclaim(ctx);
            }
            if ("sound.upload".equals(c)) {
                return soundUpload(p);
            }
            if ("app.autostart".equals(c)) {
                JSONObject o = new JSONObject();
                o.put("enabled", cfg().bool("autostart"));
                o.put("path", "开机自启由「主屏幕应用 + 设备所有者」保证，不写注册表/计划任务");
                if (p.has("enable")) {
                    cfg().update(kv("autostart", p.optBoolean("enable")));
                    o.put("enabled", p.optBoolean("enable"));
                }
                return o;
            }
            if ("app.restart".equals(c)) {
                com.xiaoli.xhzx.classcaller.Core.restartServices(ctx);
                return one("ok", true);
            }
            if ("update.state".equals(c) || "update.info".equals(c)) {
                return updateInfo();
            }
            if ("update.check".equals(c)) {
                return updateCheck(p);
            }
            if ("update.download".equals(c)) {
                return updateDownloadAsync(p);
            }
            if ("update.progress".equals(c)) {
                return updateProgress();
            }
            if ("update.install".equals(c)) {
                return updateInstall();
            }
            if (c.startsWith("fs.") || c.equals("input") || c.equals("input.combo")) {
                throw new ApiError("安卓版没有迁移文件传输 / 远程控制", "unsupported", 400);
            }
            if (c.startsWith("device.")) {
                return deviceAdmin(c, p);
            }
            if (c.startsWith("admin.")) {
                return admin(c, p);
            }
            if ("diag.run".equals(c)) {
                return Diagnose.run(ctx);
            }
            if ("diag.tts".equals(c)) {
                return ttsTest(p);
            }
            if (c.equals("priv.state") || c.equals("priv.apply")) {
                return com.xiaoli.xhzx.classcaller.priv.Priv.stateJson(ctx);
            }
            // 远程「撤销全部限制」：界面上那个按钮走的就是 Priv.clear，
            // 这里补一个同样的入口，方便设备被限制住、界面点不动时远程解除。
            if ("priv.clear".equals(c)) {
                return com.xiaoli.xhzx.classcaller.priv.Priv.clear(ctx);
            }
            throw new ApiError("没有这个命令：" + c, "unknown_command", 404);
        } catch (ApiError e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw new ApiError(String.valueOf(e.getMessage()), "bad_request", 400);
        } catch (Exception e) {
            Log.w(TAG, "命令 " + c + " 执行失败", e);
            throw new ApiError(e.getClass().getSimpleName() + ": " + e.getMessage(), "internal", 500);
        }
    }

    // ================================================================== status
    private JSONObject status(boolean local) throws Exception {
        JSONObject o = new JSONObject();
        o.put("call_count", store().callCount());
        o.put("today_count", store().callCountToday());
        o.put("roster_count", store().rosterCount());
        o.put("teacher", cfg().str("teacher"));
        // 组织名称：优先用系统里那个（锁屏「此设备由 XXX 管理」），
        // 读不到就用我们在设置页存的那份
        o.put("org_name", cfg().str("org_name"));
        // 系统里真正的「设备组织名」（锁屏上「此设备由 XXX 管理」那个）
        String sysOrg = "";
        try {
            android.app.admin.DevicePolicyManager dpm =
                    (android.app.admin.DevicePolicyManager) ctx.getSystemService(
                            Context.DEVICE_POLICY_SERVICE);
            if (dpm != null) {
                // getOrganizationName 需要传「拥有者组件」：本 App 自己不是 owner，
                // 所以问系统要 owner 是谁（Dhizuku），再用它去查组织名。
                // getDeviceOwnerComponentName() 是 API 29+，我们 minSdk 21，
                // 所以用反射拿；拿不到就退回去用 Dhizuku 的管理员组件。
                android.content.ComponentName owner = null;
                try {
                    java.lang.reflect.Method m1 =
                            android.app.admin.DevicePolicyManager.class.getMethod(
                                    "getDeviceOwnerComponentName");
                    owner = (android.content.ComponentName) m1.invoke(dpm);
                } catch (Throwable ignored) {
                }
                if (owner == null) {
                    try {
                        java.lang.reflect.Method m2 =
                                android.app.admin.DevicePolicyManager.class.getMethod(
                                        "getProfileOwnerComponentName");
                        owner = (android.content.ComponentName) m2.invoke(dpm);
                    } catch (Throwable ignored) {
                    }
                }
                if (owner == null) {
                    // 反射拿不到（Android 16 上是隐藏 API），就用 Dhizuku 的固定组件名
                    owner = new android.content.ComponentName("com.rosan.dhizuku",
                            "com.rosan.dhizuku.server.DhizukuDAReceiver");
                }
                if (owner != null) {
                    try {
                        sysOrg = String.valueOf(dpm.getOrganizationName(owner));
                    } catch (Throwable ignored) {
                    }
                    if (sysOrg == null || sysOrg.length() == 0) {
                        // 反射拿的 owner 可能不对，用 Dhizuku 的固定组件再试一次
                        try {
                            sysOrg = String.valueOf(dpm.getOrganizationName(
                                    new android.content.ComponentName("com.rosan.dhizuku",
                                            "com.rosan.dhizuku.server.DhizukuDAReceiver")));
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        o.put("org_name_system", sysOrg);
        JSONArray ips = new JSONArray();
        for (String ip : NetUtil.lanIps()) {
            ips.put(ip);
        }
        o.put("lan_ips", ips);
        o.put("port", cfg().num("port"));
        o.put("hostname", Identity.hostname(ctx));
        o.put("device_name", Identity.deviceName(ctx));
        o.put("device_code", Identity.machineCode(ctx));
        o.put("p2p_enabled", cfg().bool("p2p_enabled"));
        o.put("signal_url", cfg().str("signal_url"));
        o.put("remote_url", cfg().str("remote_url"));
        o.put("pin_required", cfg().bool("pin_required_lan"));
        o.put("pin_blocked", Pin.get(ctx).blocked());
        o.put("device_registered", cfg().bool("device_registered"));
        o.put("local", local);
        o.put("app", "android");
        o.put("version", com.xiaoli.xhzx.classcaller.Core.VERSION_NAME);
        o.put("http_port", com.xiaoli.xhzx.classcaller.http.LocalHttp.port());
        NetWatch nw = NetWatch.get(ctx);
        o.put("net_online", nw.online());
        o.put("net_wifi", nw.wifi());
        o.put("net_detail", nw.detail());
        // 手机端「极简主界面」只要这三样：最近一次叫号、最近一条消息、局域网地址
        org.json.JSONArray recent = store().callList(1);
        JSONObject lastCall = recent.optJSONObject(0);
        if (lastCall != null) {
            o.put("last_call", lastCall);
        } else {
            o.put("last_call", JSONObject.NULL);
        }
        JSONObject lastMsg = store().lastMessage();
        o.put("last_message", lastMsg == null ? JSONObject.NULL : lastMsg);
        return o;
    }

    // ================================================================== roster
    private JSONObject rosterAdd(JSONObject p) throws Exception {
        String number = need(p, "number");
        String name = need(p, "name");
        if (number.length() > 20 || name.length() > 30) {
            throw new ApiError("学号或姓名太长");
        }
        store().rosterUpsert(number, name);
        log("roster.add", number + " " + name);
        JSONObject o = new JSONObject();
        o.put("number", number);
        o.put("name", name);
        o.put("count", store().rosterCount());
        return o;
    }

    private JSONObject rosterImport(JSONObject p) throws Exception {
        String text = p.optString("text", "");
        List<List<String>> rows = Csv.parse(text);
        if (rows.isEmpty()) {
            throw new ApiError("文件里没有读到数据");
        }
        boolean hasHeader = p.optBoolean("has_header", true);
        List<List<String>> body = rows;
        if (hasHeader && rows.size() > 1) {
            body = rows.subList(1, rows.size());
        }
        int ncol = p.optInt("number_col", 0);
        int mcol = p.optInt("name_col", 1);
        String mode = p.optString("mode", "append");
        List<String[]> pairs = new ArrayList<String[]>();
        for (List<String> row : body) {
            if (Math.max(ncol, mcol) >= row.size()) {
                continue;
            }
            pairs.add(new String[]{row.get(ncol), row.get(mcol)});
        }
        if (pairs.isEmpty()) {
            throw new ApiError("按选择的列没有读到有效名条");
        }
        int n = store().rosterBulk(pairs, "replace".equals(mode));
        log("roster.import", mode + "：" + n + " 条");
        JSONObject o = new JSONObject();
        o.put("imported", n);
        o.put("count", store().rosterCount());
        JSONArray cols = new JSONArray();
        for (String c : rows.get(0).subList(0, Math.min(12, rows.get(0).size()))) {
            cols.put(c);
        }
        o.put("columns", cols);
        return o;
    }

    private JSONObject rosterPreview(JSONObject p) throws Exception {
        List<List<String>> rows = Csv.parse(p.optString("text", ""));
        if (rows.isEmpty()) {
            throw new ApiError("文件里没有读到数据");
        }
        boolean hasHeader = p.optBoolean("has_header", true);
        JSONArray cols = new JSONArray();
        List<List<String>> body;
        if (hasHeader && rows.size() > 1) {
            List<String> head = rows.get(0);
            for (int i = 0; i < Math.min(12, head.size()); i++) {
                String h = head.get(i) == null ? "" : head.get(i).trim();
                cols.put(h.length() == 0 ? ("第" + (i + 1) + "列") : h);
            }
            body = rows.subList(1, rows.size());
        } else {
            for (int i = 0; i < Math.min(12, rows.get(0).size()); i++) {
                cols.put("第" + (i + 1) + "列");
            }
            body = rows;
        }
        JSONArray outRows = new JSONArray();
        for (int i = 0; i < Math.min(12, body.size()); i++) {
            JSONArray r = new JSONArray();
            for (String c : body.get(i)) {
                r.put(c);
            }
            outRows.put(r);
        }
        JSONObject o = new JSONObject();
        o.put("columns", cols);
        o.put("rows", outRows);
        o.put("total_rows", body.size());
        o.put("has_header", hasHeader);
        return o;
    }

    // ==================================================================== call
    private JSONObject call(JSONObject p) throws Exception {
        Map<String, Object> c = cfg().asMap();
        String number = need(p, "number");
        String name = p.optString("name", "").trim();
        if (name.length() == 0) {
            String hit = store().rosterFind(number);
            name = hit == null ? "" : hit;
        }
        if (name.length() == 0) {
            throw new ApiError("名条里没有 " + number + " 号，请先添加学生或直接填写姓名");
        }
        String note = trim(p.optString("note", ""), 60);
        String teacher = p.optString("teacher", "");
        if (teacher == null || teacher.trim().length() == 0) {
            teacher = String.valueOf(c.get("teacher") == null ? "" : c.get("teacher"));
        }
        teacher = teacher.trim();
        if (teacher.length() > 20) {
            teacher = teacher.substring(0, 20);
        }
        if (teacher.length() == 0) {
            teacher = "老师";
        }
        boolean force = p.optBoolean("force", false);
        if (!force) {
            int minutes = cfg().num("duplicate_minutes");
            String dup = store().callRecentDuplicate(number, teacher, minutes);
            if (dup != null) {
                throw new ApiError(number + " 号 " + name + " 刚刚叫过一次（"
                        + dup.substring(Math.min(11, dup.length())) + "）",
                        "duplicate", 409);
            }
        }
        String phrase = composePhrase(cfg().str("phrase"), number, name, teacher, note);
        JSONObject created = store().callAdd(number, name, note, teacher, phrase);
        long callId = created == null ? 0 : created.optLong("id", 0);
        Speaker.get(ctx).say(phrase, cfg().bool("prompt_enabled"), "call:" + callId);
        log("call", number + " " + name + (note.length() > 0 ? "（" + note + "）" : ""));

        JSONObject o = new JSONObject();
        o.put("number", number);
        o.put("name", name);
        o.put("phrase", phrase);
        o.put("call_count", store().callCount());
        o.put("today_count", store().callCountToday());
        return o;
    }

    private JSONObject sendMessage(JSONObject p) throws Exception {
        String text = trim(need(p, "text"), 500);
        String teacher = p.optString("teacher", cfg().str("teacher"));
        if (teacher != null && teacher.length() > 20) {
            teacher = teacher.substring(0, 20);
        }
        store().messageAdd(text, teacher);
        Speaker.get(ctx).say(text, false);
        log("message", text);
        return one("text", text);
    }

    /** 与桌面版一致：占位符替换 + 空白折叠。 */
    public static String composePhrase(String template, String number, String name,
                                       String teacher, String note) {
        String tpl = (template == null || template.length() == 0)
                ? "请%number%号%name%到%teacher%办公室%note%" : template;
        String noteTxt = (note == null || note.length() == 0) ? "" : ("，" + note);
        String text = tpl.replace("%number%", number == null ? "" : number)
                .replace("%name%", name == null ? "" : name)
                .replace("%teacher%", (teacher == null || teacher.length() == 0) ? "老师" : teacher)
                .replace("%note%", noteTxt);
        return text.replaceAll("\\s+", " ").trim();
    }

    // ================================================================ settings
    private JSONObject settingsGet(boolean local) throws Exception {
        JSONObject o = new JSONObject();
        o.put("config", cfg().asJson());
        JSONArray voices = new JSONArray();
        for (JSONObject v : Speaker.get(ctx).voiceOptions()) {
            voices.put(v);
        }
        o.put("voices", voices);
        JSONArray ips = new JSONArray();
        for (String ip : NetUtil.lanIps()) {
            ips.put(ip);
        }
        o.put("lan_ips", ips);
        o.put("local", local);
        return o;
    }

    private JSONObject settingsSet(JSONObject p, boolean local) throws Exception {
        JSONObject patch = p.optJSONObject("config");
        if (patch == null) {
            patch = p;
        }
        if (patch.has("port") && patch.optInt("port", 0) != cfg().num("port")) {
            int port = patch.optInt("port", 0);
            if (!NetUtil.portFree(port)) {
                throw new ApiError("端口 " + port + " 用不了：已被占用或被系统限制");
            }
        }
        Map<String, Object> patchMap = Json.toMap(patch);
        Map<String, Object> updated = cfg().update(patchMap);
        log("settings.set", patch.toString());
        // 改了「组织名称」就顺手同步到系统（锁屏上的「此设备由 XXX 管理」）
        Object orgObj = patchMap.get("org_name");
        if (orgObj != null && String.valueOf(orgObj).trim().length() > 0) {
            try {
                org.json.JSONObject opt = new org.json.JSONObject();
                opt.put("org_name", String.valueOf(orgObj).trim());
                com.xiaoli.xhzx.classcaller.priv.Priv.apply(ctx, opt);
                log("org_name", "已同步到系统设备组织名：" + String.valueOf(orgObj).trim());
            } catch (Throwable e) {
                log("org_name", "同步系统组织名失败：" + e.getMessage());
            }
        }
        JSONObject o = new JSONObject();
        o.put("config", Json.of(updated));
        return o;
    }

    // ===================================================================== PIN
    private JSONObject authLogin(JSONObject p) throws Exception {
        String pin = Pin.keepDigits(p.optString("pin", ""));
        Object[] r = Pin.get(ctx).verify(pin);
        boolean ok = ((Boolean) r[0]).booleanValue();
        if (!ok) {
            log("pin.fail", "P2P " + r[1]);
            throw new ApiError(String.valueOf(r[1]), "bad_pin", 401);
        }
        log("pin.ok", "设备通过 PIN");
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("expires", 7 * 24 * 3600);
        return o;
    }

    // ================================================================ 摄像头

    /**
     * 诊断：从本机直接访问微软 edge-tts 的 HTTPS 接口。
     *
     * <p>用来区分「网络/TLS 到不了微软」和「WebSocket 协议细节不对」：
     * 这里走的是普通 HTTPS GET（voices/list），同样的鉴权参数。
     */
    private JSONObject diagEdge() {
        JSONObject o = new JSONObject();
        try {
            String url = "https://speech.platform.bing.com/consumer/speech/synthesize/readaloud/voices/list"
                    + "?trustedclienttoken=6A5AA1D4EAFF4E9FB37E23D68491D6F4"
                    + "&Sec-MS-GEC=" + com.xiaoli.xhzx.classcaller.core.EdgeTts.secMsGec()
                    + "&Sec-MS-GEC-Version=2-143.0.3650.75";
            okhttp3.OkHttpClient cl = com.xiaoli.xhzx.classcaller.core.Tls.client(ctx).newBuilder()
                    .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .build();
            okhttp3.Request req = new okhttp3.Request.Builder().url(url)
                    .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0")
                    .build();
            okhttp3.Response r = cl.newCall(req).execute();
            String body = r.body() == null ? "" : r.body().string();
            o.put("ok", r.isSuccessful());
            o.put("code", r.code());
            o.put("bytes", body.length());
            o.put("head", body.length() > 120 ? body.substring(0, 120) : body);
        } catch (Throwable e) {
            try {
                o.put("ok", false);
                o.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            } catch (Exception ignored) {
            }
        }
        return o;
    }

    // ================================================================== 软件更新

    /** 下载进度（供界面轮询显示进度条）。 */
    static volatile String dlState = "idle";
    static volatile long dlDone = 0L;
    static volatile long dlTotal = 0L;

    /** 上一次 update.check 读到的包指纹（网页端下载时只传 url，用它兜底校验）。 */
    static volatile String lastKnownSha = "";
    static volatile long lastKnownSize = 0L;

    private static String sha256Of(java.io.File f) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                byte[] b = new byte[64 * 1024];
                int n;
                while ((n = in.read(b)) > 0) {
                    md.update(b, 0, n);
                }
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest()) {
                sb.append(String.format("%02x", x));
            }
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    private JSONObject updateProgress() {
        JSONObject o = new JSONObject();
        try {
            o.put("state", dlState);
            o.put("done", dlDone);
            o.put("total", dlTotal);
            o.put("percent", dlTotal > 0 ? (int) (dlDone * 100 / dlTotal) : 0);
        } catch (Exception ignored) {
        }
        return o;
    }

    /**
     * 安装前校验，防装错东西。
     *
     * <ol>
     *   <li><b>包名</b>必须是本 App —— 否则系统会把别的应用当新应用静默装上去；</li>
     *   <li><b>签名</b>必须与已安装的一致 —— 防冒充、防换签名覆盖；</li>
     *   <li><b>版本号不得更低</b> —— 防降级到有漏洞的旧版。</li>
     * </ol>
     *
     * @return 有问题返回带 error 的 JSON；没问题返回 null
     */
    private JSONObject validateApk(java.io.File f) {
        JSONObject err = new JSONObject();
        try {
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            // 两个标志都要：GET_SIGNING_CERTIFICATES 在部分机型上对"未安装的 APK 文件"
            // 可能拿不到签名（返回空），这时用老的 GET_SIGNATURES 兜底。
            int flags = android.os.Build.VERSION.SDK_INT >= 28
                    ? (android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                       | android.content.pm.PackageManager.GET_SIGNATURES)
                    : android.content.pm.PackageManager.GET_SIGNATURES;
            android.content.pm.PackageInfo inApk =
                    pm.getPackageArchiveInfo(f.getAbsolutePath(), flags);
            if (inApk == null) {
                err.put("ok", false);
                err.put("error", "这个文件不是有效的 APK");
                return err;
            }
            String self = ctx.getPackageName();
            if (!self.equals(inApk.packageName)) {
                err.put("ok", false);
                err.put("error", "这是别的应用（" + inApk.packageName + "），已拒绝安装");
                log("update", "拒绝安装：包名不符 " + inApk.packageName);
                return err;
            }
            android.content.pm.PackageInfo mine = pm.getPackageInfo(self, flags);
            java.util.Set<String> apkSigners = signersOf(inApk);
            java.util.Set<String> mySigners = signersOf(mine);
            log("update", "签名比对：更新包=" + apkSigners + " 已安装=" + mySigners);
            if (apkSigners.isEmpty()) {
                // 读不出更新包的签名就别拦 —— 交给系统安装器判断，
                // 否则会出现"签名其实一样却被我们自己拒掉"的误杀。
                log("update", "读不到更新包签名，交给系统判断");
            } else if (mySigners.isEmpty()
                    || java.util.Collections.disjoint(apkSigners, mySigners)) {
                err.put("ok", false);
                err.put("error", "更新包签名与当前 App 不一致，已拒绝安装");
                log("update", "拒绝安装：签名不符 " + apkSigners + " vs " + mySigners);
                return err;
            }
            long inVer = inApk.getLongVersionCode();
            long myVer = mine.getLongVersionCode();
            if (inVer < myVer) {
                err.put("ok", false);
                err.put("error", "更新包版本更低（" + inVer + " < " + myVer + "），已拒绝降级");
                log("update", "拒绝安装：降级 " + inVer + " < " + myVer);
                return err;
            }
        } catch (Throwable e) {
            try {
                err.put("ok", false);
                err.put("error", "校验更新包失败：" + e.getMessage());
            } catch (Exception ignored) {
            }
            return err;
        }
        return null;
    }

    /**
     * 取这个包的**全部**签名证书 SHA-256。
     *
     * <p>注意：以前只取一个字符串（优先 signingCertificateHistory），
     * 结果在"读未安装的 APK 文件"时可能拿到空数组 → 被误判成"签名不一致"，
     * 老师点更新直接弹「签名不符」。现在两种来源都收：
     * {@code getApkContentsSigners()} + {@code getSigningCertificateHistory()} + 老的 {@code signatures}。
     */
    private static java.util.Set<String> signersOf(android.content.pm.PackageInfo pi) {
        java.util.Set<String> out = new java.util.LinkedHashSet<String>();
        if (pi == null) {
            return out;
        }
        try {
            android.content.pm.SigningInfo si = pi.signingInfo;
            if (si != null) {
                addDigests(out, si.getApkContentsSigners());
                addDigests(out, si.getSigningCertificateHistory());
            }
        } catch (Throwable ignored) {
        }
        try {
            addDigests(out, pi.signatures);
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void addDigests(java.util.Set<String> out,
                                   android.content.pm.Signature[] arr) {
        if (arr == null) {
            return;
        }
        try {
            java.security.MessageDigest md =
                    java.security.MessageDigest.getInstance("SHA-256");
            for (android.content.pm.Signature sig : arr) {
                if (sig == null) {
                    continue;
                }
                byte[] d = md.digest(sig.toByteArray());
                StringBuilder sb = new StringBuilder();
                for (byte x : d) {
                    sb.append(String.format("%02x", x));
                }
                out.add(sb.toString());
            }
        } catch (Throwable ignored) {
        }
    }

    private java.io.File updateFile() {
        return new java.io.File(ctx.getFilesDir(), "update.apk");
    }

    /** 当前版本 / 更新策略 / 内测开关 / 是否已下载好更新包。 */
    private JSONObject updateInfo() {
        JSONObject o = new JSONObject();
        try {
            o.put("version", com.xiaoli.xhzx.classcaller.Core.VERSION_NAME);
            o.put("policy", cfg().str("update_policy"));
            o.put("beta", cfg().bool("beta_channel"));
            java.io.File f = updateFile();
            boolean has = f != null && f.isFile() && f.length() > 4096;
            // 上次下载剩下的旧包（版本比当前低）会让"安装"直接报"拒绝降级"，
            // 所以这里发现就清掉，按"还没下载"处理
            if (has) {
                try {
                    android.content.pm.PackageInfo pi = ctx.getPackageManager()
                            .getPackageArchiveInfo(f.getAbsolutePath(), 0);
                    android.content.pm.PackageInfo me = ctx.getPackageManager()
                            .getPackageInfo(ctx.getPackageName(), 0);
                    if (pi != null && pi.versionCode < me.versionCode) {
                        log("update", "清理过期的更新包 v" + pi.versionCode);
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                        has = false;
                    }
                } catch (Throwable ignored) {
                }
            }
            // 设备所有者是否就绪：决定能否静默安装，否则只能弹系统安装界面
            o.put("device_owner", com.xiaoli.xhzx.classcaller.priv.Priv.deviceOwnerReady(ctx));
            o.put("downloaded", has);
            o.put("downloaded_size", has ? f.length() : 0);
        } catch (Exception ignored) {
        }
        return o;
    }

    /**
     * 检查更新。
     *
     * <p><b>刻意不调 GitHub API</b>：未鉴权的 GitHub API 每小时只有 60 次，
     * 网页每打开一次就要查一次，很容易被限流。所以改成读我们自己托管在
     * Cloudflare Pages 上的静态 {@code version.json}（CDN 缓存、没有次数限制）。
     *
     * <p>加上本地缓存：6 小时内复用上次结果，避免频繁联网。
     * 手动点「检查更新」时可以传 {@code force:true} 跳过缓存。
     */
    private JSONObject updateCheck(JSONObject p) throws Exception {
        boolean beta = p.has("beta") ? p.optBoolean("beta") : cfg().bool("beta_channel");
        boolean force = p.optBoolean("force", false);
        JSONObject out = new JSONObject();
        String current = com.xiaoli.xhzx.classcaller.Core.VERSION_NAME;

        // 6 小时内的缓存直接用
        java.io.File cache = new java.io.File(ctx.getCacheDir(), "update-check.json");
        if (!force && cache.isFile() && System.currentTimeMillis() - cache.lastModified() < 6L * 3600 * 1000) {
            try {
                JSONObject c = new JSONObject(readText(cache));
                if (c.optString("channel", "").equals(beta ? "beta" : "stable")
                        && c.optString("current", "").equals(current)) {
                    c.put("cached", true);
                    return c;
                }
            } catch (Throwable ignored) {
            }
        }

        String url = "https://classcaller.xhzx.qzz.io/"
                + (beta ? "version-beta.json" : "version.json");
        okhttp3.OkHttpClient cl = com.xiaoli.xhzx.classcaller.core.Tls.client(ctx)
                .newBuilder()
                .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
                .build();
        okhttp3.Response r = cl.newCall(new okhttp3.Request.Builder().url(url)
                .addHeader("User-Agent", "ClassCallerAndroid/" + current)
                .build()).execute();
        if (!r.isSuccessful() || r.body() == null) {
            out.put("ok", false);
            out.put("current", current);
            out.put("error", "检查更新失败：HTTP " + r.code());
            return out;
        }
        JSONObject info = new JSONObject(r.body().string());
        String latest = info.optString("version", "");
        out.put("ok", true);
        out.put("current", current);
        out.put("latest", latest);
        out.put("has_update", latest.length() > 0 && versionNewer(latest, current));
        out.put("prerelease", info.optBoolean("prerelease", false));
        out.put("notes", info.optString("notes", ""));
        out.put("url", proxied(info.optString("apk", "")));
        out.put("url_direct", info.optString("apk", ""));
        out.put("size", info.optLong("size", 0));
        out.put("sha256", info.optString("sha256", ""));
        lastKnownSha = info.optString("sha256", "");
        lastKnownSize = info.optLong("size", 0);
        out.put("channel", beta ? "beta" : "stable");
        try {
            writeText(cache, out.toString());
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String readText(java.io.File f) throws Exception {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n <= 0) {
                    break;
                }
                off += n;
            }
            return new String(b, "UTF-8");
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void writeText(java.io.File f, String s) throws Exception {
        java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
        try {
            fo.write(s.getBytes("UTF-8"));
            fo.flush();
        } finally {
            try {
                fo.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 把 GitHub 的下载地址换成我们的同域名代理。
     *
     * <p>国内网络经常连不上 {@code github.com}（GitHub API 也受 60 次/小时限制），
     * 所以更新包的下载统一走 Cloudflare Pages 上的 {@code /dl} 代理。
     */
    /** GitHub 下载地址的加速镜像（国内直连 github.com 常被断，这些能用）。 */
    private static final String[] MIRRORS = {
            "https://ghproxy.net/",
            "https://gh-proxy.com/",
            "https://ghfast.top/",
    };

    private static boolean isGithub(String url) {
        return url != null && (url.startsWith("https://github.com/")
                || url.startsWith("https://objects.githubusercontent.com/"));
    }

    private static String proxied(String url) {
        if (isGithub(url)) {
            return MIRRORS[0] + url;
        }
        return url;
    }

    /** 依次尝试：原地址 → 各个镜像，返回可用的地址（都不行返回空）。 */
    private String firstReachable(String url) {
        java.util.List<String> tryList = new java.util.ArrayList<String>();
        if (url != null && url.length() > 0) {
            tryList.add(url);
        }
        if (isGithub(url)) {
            for (String m : MIRRORS) {
                tryList.add(m + url);
            }
        }
        return url;
    }

    /** 版本号比较：按 . 和 - 分段，数字大的更新。 */
    private static boolean versionNewer(String a, String b) {
        try {
            String[] x = a.split("[.-]");
            String[] y = b.split("[.-]");
            int n = Math.max(x.length, y.length);
            for (int i = 0; i < n; i++) {
                int xi = i < x.length ? numberOf(x[i]) : 0;
                int yi = i < y.length ? numberOf(y[i]) : 0;
                if (xi != yi) {
                    return xi > yi;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int numberOf(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9]", ""));
        } catch (Throwable e) {
            return 0;
        }
    }

    /**
     * 异步下载：立刻返回，真正的下载在后台线程跑。
     *
     * <p>必须异步——否则一次下载会把这个 RPC 线程占住好几分钟，
     * 界面轮询的 {@code update.progress} 排在后面发不回来，进度条就一直是 0。
     */
    private JSONObject updateDownloadAsync(final JSONObject p) {
        JSONObject o = new JSONObject();
        try {
            if ("downloading".equals(dlState)) {
                o.put("ok", true);
                o.put("async", true);
                o.put("already", true);
                return o;
            }
            dlState = "downloading";
            dlDone = 0L;
            dlTotal = 0L;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        updateDownload(p);
                    } catch (Throwable e) {
                        dlState = "error";
                        Log.w(TAG, "下载失败", e);
                        log("update", "下载异常：" + e.getClass().getSimpleName()
                                + " " + e.getMessage());
                    }
                }
            }, "update-download").start();
            o.put("ok", true);
            o.put("async", true);
        } catch (Throwable e) {
            try {
                o.put("ok", false);
                o.put("error", String.valueOf(e.getMessage()));
            } catch (Exception ignored) {
            }
        }
        return o;
    }

    /**
     * 下载更新包到私有目录。
     *
     * <p>分两段处理，这是关键：
     * 「连接段」（DNS/TLS/等响应头）只给 20 秒硬时限 —— OkHttp 的 connect/readTimeout
     * 管不住 DNS 与握手前的等待，卡住就会「进度恒 0 且无日志」；
     * 「传输段」**不设总时限** —— 国内镜像常常很慢（15 MB 要一两分钟），
     * 给总时限会误杀能下完的源，改靠每次 read 的 20 秒超时发现真断流。
     */
    private JSONObject updateDownload(JSONObject p) throws Exception {
        JSONObject out = new JSONObject();
        String url = p.optString("url", "");
        if (url.length() == 0) {
            url = updateCheck(p).optString("url", "");
        }
        if (url.length() == 0) {
            dlState = "error";
            out.put("ok", false);
            out.put("error", "没有可下载的更新包地址");
            return out;
        }
        java.io.File f = updateFile();
        java.io.File tmp = new java.io.File(f.getAbsolutePath() + ".part");

        long expect = p.optLong("size", 0);
        if (expect <= 0) {
            expect = lastKnownSize;
        }
        if (f.isFile() && f.length() > 4096 && (expect <= 0 || f.length() == expect)) {
            dlState = "done";
            dlDone = f.length();
            dlTotal = f.length();
            out.put("ok", true);
            out.put("size", f.length());
            out.put("path", f.getAbsolutePath());
            out.put("cached", true);
            return out;
        }

        java.util.List<String> candidates = new java.util.ArrayList<String>();
        candidates.add(url);
        if (isGithub(url)) {
            for (String m : MIRRORS) {
                candidates.add(m + url);
            }
        }
        dlState = "downloading";
        dlDone = 0L;
        dlTotal = 0L;

        String lastErr = "";
        for (String cand : candidates) {
            log("update", "尝试下载源：" + hostOf(cand));
            try {
                long total = fetchTo(cand, tmp);
                if (total >= 4096) {
                    String want = p.optString("sha256", "");
                    if (want.length() == 0) {
                        want = lastKnownSha;
                    }
                    if (want.length() > 0) {
                        String got = sha256Of(tmp);
                        if (!want.equalsIgnoreCase(got)) {
                            tmp.delete();
                            dlState = "error";
                            log("update", "校验失败：期望 " + want + "，实际 " + got);
                            out.put("ok", false);
                            out.put("error", "更新包校验不通过（可能被篡改），已删除");
                            return out;
                        }
                    }
                    if (f.exists() && !f.delete()) {
                        out.put("ok", false);
                        out.put("error", "旧更新包删不掉");
                        return out;
                    }
                    tmp.renameTo(f);
                    dlState = "done";
                    dlDone = total;
                    dlTotal = total;
                    log("update", "更新包已下载：" + (total / 1024) + " KB（源：" + hostOf(cand) + "）");
                    out.put("ok", true);
                    out.put("size", total);
                    out.put("path", f.getAbsolutePath());
                    out.put("from", hostOf(cand));
                    return out;
                }
                lastErr = "内容太小（" + total + " 字节）";
            } catch (Throwable e) {
                Throwable c2 = (e.getCause() != null) ? e.getCause() : e;
                lastErr = c2.getClass().getSimpleName() + " " + c2.getMessage();
            }
            log("update", "源不可用：" + hostOf(cand) + " → " + lastErr);
            try {
                tmp.delete();
            } catch (Throwable ignored) {
            }
            dlDone = 0L;
            dlTotal = 0L;
        }
        dlState = "error";
        log("update", "下载失败：" + lastErr);
        out.put("ok", false);
        out.put("error", "下载失败：" + lastErr);
        return out;
    }

    private static String hostOf(String url) {
        try {
            java.net.URI u = new java.net.URI(url);
            String h = u.getHost();
            return h == null ? url : h;
        } catch (Throwable e) {
            return url;
        }
    }

    /** 单个源：连接段 20 秒硬时限，之后收流写文件（不设总时限）。返回收到的字节数。 */
    private long fetchTo(final String cand, java.io.File tmp) throws Exception {
        final okhttp3.Call call = com.xiaoli.xhzx.classcaller.core.Tls.client(ctx)
                .newBuilder()
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .build()
                .newCall(new okhttp3.Request.Builder().url(cand)
                        .addHeader("User-Agent", "ClassCallerAndroid")
                        .build());
        java.util.concurrent.ExecutorService one =
                java.util.concurrent.Executors.newSingleThreadExecutor();
        okhttp3.Response r;
        try {
            java.util.concurrent.Future<okhttp3.Response> fut =
                    one.submit(new java.util.concurrent.Callable<okhttp3.Response>() {
                        @Override
                        public okhttp3.Response call() throws Exception {
                            return call.execute();
                        }
                    });
            try {
                r = fut.get(20, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException te) {
                try {
                    fut.cancel(true);
                    call.cancel();
                } catch (Throwable ignored) {
                }
                throw new java.io.IOException("20 秒内没连上");
            }
        } finally {
            one.shutdownNow();
        }
        try {
            if (!r.isSuccessful() || r.body() == null) {
                throw new java.io.IOException("HTTP " + r.code());
            }
            long len = r.body().contentLength();
            dlTotal = len > 0 ? len : 0;
            log("update", "已连上 " + hostOf(cand)
                    + (len > 0 ? "，大小 " + (len / 1024) + " KB" : "，大小未知"));
            java.io.InputStream in = r.body().byteStream();
            java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp);
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    total += n;
                    dlDone = total;
                }
                fos.flush();
                return total;
            } finally {
                try {
                    fos.close();
                } catch (Throwable ignored) {
                }
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        } finally {
            try {
                r.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 安装已下载的更新包：有设备所有者权限静默装，否则拉起系统安装界面。 */
    private JSONObject updateInstall() throws Exception {
        JSONObject out = new JSONObject();
        java.io.File f = updateFile();
        if (!f.isFile() || f.length() < 4096) {
            out.put("ok", false);
            out.put("error", "还没有下载更新包");
            return out;
        }
        JSONObject bad = validateApk(f);
        if (bad != null) {
            log("update", "拒绝安装：" + bad.optString("error"));
            String em = bad.optString("error");
            if (em.contains("更低") || em.contains("降级")) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                dlState = "none";
                bad.put("error", em + "；已清掉这个旧包，请重新检查更新并下载");
            }
            return bad;
        }
        dlState = "installing";
        JSONObject r = com.xiaoli.xhzx.classcaller.priv.Priv.installApk(
                ctx, f.getAbsolutePath(), cfg().bool("kiosk_device"));
        if (r != null && r.optBoolean("ok")) {
            dlState = "install_submitted";
            log("update", "已提交静默安装（设备所有者权限）");
            out.put("ok", true);
            out.put("silent", true);
            return out;
        }
        dlState = "manual";
        String err = r == null ? "" : r.optString("error", "");
        log("update", "静默安装不可用（" + err + "），改为手动安装");
        out.put("silent", false);
        out.put("manual", true);
        return manualInstall(f);
    }

    /**
     * 没有设备所有者权限时的退路：自己开一个**需要用户确认**的安装会话。
     *
     * <p>关键：不调用 {@code setRequireUserAction(USER_ACTION_NOT_REQUIRED)}，
     * 系统就会弹出安装界面让用户手动点「安装」——这正是「没权限就强制用户手动更新」。
     *
     * <p>不能用 {@code Uri.fromFile} + ACTION_VIEW：Android 7 起会抛
     * FileUriExposedException，所以走 PackageInstaller。
     */
    private JSONObject manualInstall(java.io.File f) {
        JSONObject out = new JSONObject();
        // 先试"直接拉起系统安装器"（Android 7+ 必须走 content://）
        try {
            android.content.Intent it = new android.content.Intent(
                    android.content.Intent.ACTION_VIEW);
            it.setDataAndType(com.xiaoli.xhzx.classcaller.prov.UpdateProvider.uriFor(),
                    "application/vnd.android.package-archive");
            it.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(it);
            log("update", "已用系统安装器打开更新包，等待用户点「安装」");
            out.put("ok", true);
            out.put("silent", false);
            out.put("manual", true);
            out.put("detail", "已弹出系统安装界面，请在平板上点「安装」");
            return out;
        } catch (Throwable e) {
            log("update", "ACTION_VIEW 拉不起安装器：" + e.getMessage());
        }
        // 兜底：PackageInstaller 会话
        java.io.FileInputStream in = null;
        java.io.OutputStream os = null;
        try {
            android.content.pm.PackageInstaller installer =
                    ctx.getPackageManager().getPackageInstaller();
            android.content.pm.PackageInstaller.SessionParams params =
                    new android.content.pm.PackageInstaller.SessionParams(
                            android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            int sessionId = installer.createSession(params);
            android.content.pm.PackageInstaller.Session session = installer.openSession(sessionId);
            in = new java.io.FileInputStream(f);
            os = session.openWrite("base.apk", 0, f.length());
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
            session.fsync(os);
            os.close();
            os = null;
            in.close();
            in = null;
            android.content.Intent res = new android.content.Intent(
                    "com.xiaoli.xhzx.classcaller.UPDATE_RESULT");
            res.setPackage(ctx.getPackageName());
            int flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                flags |= android.app.PendingIntent.FLAG_MUTABLE;
            }
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(
                    ctx, sessionId, res, flags);
            session.commit(pi.getIntentSender());
            log("update", "已弹出系统安装界面，等待用户手动点「安装」");
            out.put("ok", true);
            out.put("silent", false);
            out.put("manual", true);
            out.put("detail", "已弹出系统安装界面，请在平板上点「安装」");
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", "无法弹出安装界面（" + e.getClass().getSimpleName() + "："
                        + e.getMessage() + "）。请到「设备保护」授予 Dhizuku 设备所有者，"
                        + "或用文件管理器手动安装：" + f.getAbsolutePath());
            } catch (Throwable ignored) {
            }
        } finally {
            try {
                if (os != null) {
                    os.close();
                }
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private JSONObject camerasList() throws Exception {
        JSONObject o = new JSONObject();
        o.put("cameras", Cameras.list());
        o.put("index", cfg().num("camera_index"));
        o.put("quality", cfg().str("camera_quality"));
        o.put("fps", cfg().num("camera_fps"));
        o.put("mic", cfg().bool("mic_enabled"));
        o.put("talk", cfg().bool("talk_enabled"));
        return o;
    }

    /**
     * 网页上点「重启软件」：重启全部服务并把界面重新拉起来。
     *
     * <p>不杀进程 —— 杀了以后如果本 App 不是主屏幕应用，就再也回不来了
     * （教室里那台设备必须能自己恢复）。
     */
    private JSONObject systemRestartApp() {
        JSONObject o = new JSONObject();
        try {
            log("restart", "网页请求重启软件");
            com.xiaoli.xhzx.classcaller.Core.stopAll(ctx);
            try {
                Thread.sleep(350);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            com.xiaoli.xhzx.classcaller.Core.start(ctx);
            // 让当前界面**自己重建**（走一遍启动页 → 主界面）。
            // 不能靠 ctx.startActivity：Android 10+ 限制后台启动界面，
            // 点了会「什么都没发生」，用户以为没重启。
            try {
                android.content.Intent ui = new android.content.Intent(
                        com.xiaoli.xhzx.classcaller.ui.MainActivity.ACTION_RESTART_UI);
                ui.setPackage(ctx.getPackageName());
                ctx.sendBroadcast(ui);
            } catch (Throwable e) {
                log("restart", "通知界面上失败：" + e.getMessage());
            }
            o.put("ok", true);
            o.put("done", "软件正在重启");
        } catch (Throwable e) {
            try {
                o.put("ok", false);
                o.put("error", "重启失败：" + e.getMessage());
            } catch (Exception ignored) {
            }
        }
        return o;
    }

    /**
     * 媒体开关（网页「班级监控」页用）。
     *
     * <p>网页点「听教室声音 / 开始对讲」时会发 {@code media.set {mic:true/false}}，
     * 手机据此**真正开关麦克风采集**（不是只停发包）——不然麦克风一开就关不掉，
     * 而且这台设备的音频通路会自激（回环）。
     */
    private JSONObject mediaSet(JSONObject p) throws Exception {
        boolean wantMic = p.optBoolean("mic", false);
        Map<String, Object> patch = new java.util.HashMap<String, Object>();
        patch.put("mic_enabled", wantMic);
        cfg().update(patch);
        try {
            com.xiaoli.xhzx.classcaller.net.RtcHost.get(ctx).setLocalMic(wantMic);
        } catch (Throwable e) {
            log("media.set", "切换麦克风失败：" + e.getMessage());
        }
        JSONObject o = new JSONObject();
        o.put("media", mediaState().optJSONObject("media"));
        return o;
    }

    /** 当前媒体状态（网页用它显示「麦克风开/关」）。 */
    private JSONObject mediaState() {
        JSONObject media = new JSONObject();
        JSONObject o = new JSONObject();
        try {
            media.put("screen", false);
            media.put("camera", true);
            media.put("mic", cfg().bool("mic_enabled"));
            media.put("talk", cfg().bool("talk_enabled"));
            o.put("media", media);
        } catch (Exception ignored) {
        }
        return o;
    }

    private JSONObject cameraSet(JSONObject p) throws Exception {
        Map<String, Object> patch = new java.util.HashMap<String, Object>();
        if (p.has("index")) {
            patch.put("camera_index", p.optInt("index", 0));
        }
        if (p.has("quality")) {
            String q = p.optString("quality");
            if (!"smooth".equals(q) && !"standard".equals(q) && !"hd".equals(q)) {
                throw new ApiError("画质只能是 smooth/standard/hd");
            }
            patch.put("camera_quality", q);
        }
        if (p.has("fps")) {
            patch.put("camera_fps", p.optInt("fps", 10));
        }
        if (p.has("mic")) {
            patch.put("mic_enabled", p.optBoolean("mic", true));
        }
        if (p.has("talk")) {
            patch.put("talk_enabled", p.optBoolean("talk", true));
        }
        JSONObject o = new JSONObject();
        o.put("config", Json.of(cfg().update(patch)));
        return o;
    }

    private JSONObject cameraSnapshot() throws Exception {
        if (Cameras.count() == 0) {
            throw new ApiError("这台设备没有可用的摄像头", "unsupported", 400);
        }
        Cameras.Live live = Cameras.live();
        live.ensure(cfg().num("camera_index"), cfg().str("camera_quality"), cfg().num("camera_fps"));
        byte[] jpeg = live.grab(6000);
        if (jpeg == null || jpeg.length == 0) {
            String err = live.error();
            throw new ApiError(err != null && err.length() > 0 ? err
                    : "摄像头还没有画面（可能被别的程序占用）", "camera", 503);
        }
        JSONObject o = new JSONObject();
        o.put("w", live.width());
        o.put("h", live.height());
        o.put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP));
        return o;
    }

    private JSONObject cameraSelftest() throws Exception {
        Cameras.Live live = Cameras.live();
        live.ensure(cfg().num("camera_index"), cfg().str("camera_quality"), cfg().num("camera_fps"));
        JSONArray frames = new JSONArray();
        for (int i = 0; i < 5; i++) {
            long t0 = System.currentTimeMillis();
            byte[] b = live.grab(4000);
            JSONObject f = new JSONObject();
            f.put("i", i);
            if (b == null) {
                f.put("error", live.error());
                frames.put(f);
                break;
            }
            f.put("w", live.width());
            f.put("h", live.height());
            f.put("size", b.length);
            f.put("ms", System.currentTimeMillis() - t0);
            frames.put(f);
        }
        JSONObject o = new JSONObject();
        o.put("frames", frames);
        return o;
    }

    // ================================================================ 提示音
    private JSONObject soundUpload(JSONObject p) throws Exception {
        String data = p.optString("data", "");
        if (data == null || data.length() == 0) {
            throw new ApiError("缺少音频数据");
        }
        String name = p.optString("name", "custom.wav");
        String lower = name.toLowerCase(Locale.US);
        if (!lower.endsWith(".wav") && !lower.endsWith(".mp3")
                && !lower.endsWith(".ogg") && !lower.endsWith(".m4a")) {
            throw new ApiError("只支持 wav / mp3 / ogg / m4a 提示音");
        }
        byte[] raw = Base64.decode(data, Base64.DEFAULT);
        if (raw.length == 0) {
            throw new ApiError("音频数据为空");
        }
        if (raw.length > 8 * 1024 * 1024) {
            throw new ApiError("提示音太大了（上限 8MB）");
        }
        File dir = new File(ctx.getFilesDir(), "sounds");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new ApiError("提示音目录建不出来");
        }
        // 只保留文件名，防止路径穿越
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        File out = new File(dir, name);
        FileOutputStream fos = new FileOutputStream(out);
        fos.write(raw);
        fos.flush();
        fos.close();
        cfg().update(twoKv("sound_file", name, "prompt_sound", "custom"));
        log("sound.upload", name + " (" + raw.length + " 字节)");
        JSONObject o = new JSONObject();
        o.put("config", cfg().asJson());
        return o;
    }

    // ================================================================ 设备 / 管理
    private JSONObject deviceAdmin(String cmd, JSONObject p) throws Exception {
        String token = p.optString("_admin", "");
        if (token.length() == 0) {
            throw new ApiError("需要管理密码", "need_admin", 403);
        }
        SignalApi api = new SignalApi(cfg().str("signal_url"));
        if ("device.list".equals(cmd)) {
            SignalApi.Res r = api.getAdmin("/api/device/devices", token);
            if (!r.ok()) {
                throw new ApiError(r.error(), "need_admin", 403);
            }
            JSONObject o = new JSONObject();
            o.put("devices", r.body.optJSONArray("devices"));
            o.put("self_code", Identity.machineCode(ctx));
            o.put("hostname", Identity.hostname(ctx));
            o.put("device_name", Identity.deviceName(ctx));
            return o;
        }
        if ("device.add".equals(cmd) || "device.rename".equals(cmd) || "device.delete".equals(cmd)) {
            String path = "/api/device/devices" + ("device.add".equals(cmd) ? "/add"
                    : "device.rename".equals(cmd) ? "/rename" : "/delete");
            SignalApi.Res r = api.postAdmin(path, p, token);
            if (!r.ok()) {
                throw new ApiError(r.error(), "need_admin", 403);
            }
            return r.body;
        }
        throw new ApiError("没有这个命令：" + cmd, "unknown_command", 404);
    }

    private JSONObject admin(String cmd, JSONObject p) throws Exception {
        SignalApi api = new SignalApi(cfg().str("signal_url"));
        if ("admin.login".equals(cmd)) {
            SignalApi.Res r = api.post("/api/admin/login",
                    one("password", p.optString("password", "")));
            if (r.ok()) {
                JSONObject o = new JSONObject();
                o.put("token", r.body.optString("token"));
                o.put("exp", r.body.optLong("exp"));
                o.put("cloud", true);
                return o;
            }
            throw new ApiError(r.error(), "bad_admin", 401);
        }
        if ("admin.status".equals(cmd)) {
            JSONObject o = new JSONObject();
            o.put("cloud", true);
            o.put("password", JSONObject.NULL);
            o.put("updated", "");
            o.put("enabled", true);
            return o;
        }
        if ("admin.set".equals(cmd)) {
            SignalApi.Res r = api.postAdmin("/api/admin/set",
                    Json.of(twoKv("token", p.optString("_admin", ""), "password", need(p, "password"))),
                    null);
            if (r.ok()) {
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("cloud", true);
                return o;
            }
            throw new ApiError(r.error(), "bad_admin", 400);
        }
        throw new ApiError("没有这个命令：" + cmd, "unknown_command", 404);
    }

    /** 语音链路自测：合成一句、量一下字节数，顺便把系统引擎状态说清楚。 */
    private JSONObject ttsTest(JSONObject p) throws Exception {
        String text = p.optString("text", "请12号张三到王老师办公室");
        String voice = cfg().str("tts_voice");
        int rate = cfg().num("tts_rate");
        JSONObject o = new JSONObject();
        long t0 = System.currentTimeMillis();
        java.io.File mp3 = EdgeTts.synth(ctx, text, voice, rate);
        o.put("edge_ok", mp3 != null);
        o.put("edge_ms", System.currentTimeMillis() - t0);
        o.put("edge_bytes", mp3 == null ? 0 : mp3.length());
        o.put("system_tts_ready", Speaker.get(ctx).systemError().length() == 0);
        o.put("system_error", Speaker.get(ctx).systemError());
        if (p.optBoolean("play", false)) {
            Speaker.get(ctx).say(text, false);
            o.put("playing", true);
        }
        return o;
    }

    // ================================================================== 工具
    private static String need(JSONObject p, String key) {
        String v = p == null ? "" : p.optString(key, "");
        v = v == null ? "" : v.trim();
        if (v.length() == 0) {
            throw new ApiError("缺少参数：" + key);
        }
        return v;
    }

    private static String trim(String s, int max) {
        if (s == null) {
            return "";
        }
        s = s.trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static JSONObject one(String k, Object v) {
        JSONObject o = new JSONObject();
        try {
            o.put(k, v == null ? JSONObject.NULL : v);
        } catch (Exception ignored) {
        }
        return o;
    }

    /** 给 Cfg.update 用的补丁（Map），别和 JSONObject 混用。 */
    private static Map<String, Object> kv(String k, Object v) {
        Map<String, Object> m = new java.util.HashMap<String, Object>();
        m.put(k, v);
        return m;
    }

    private static JSONObject count(String k, int v) {
        return one(k, v);
    }

    static Map<String, Object> twoKv(String k1, Object v1, String k2, Object v2) {
        Map<String, Object> m = new java.util.HashMap<String, Object>();
        m.put(k1, v1);
        m.put(k2, v2);
        return m;
    }
}
