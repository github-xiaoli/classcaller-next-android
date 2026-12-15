package com.xiaoli.xhzx.classcaller.core;

import android.content.Context;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 配置：一个 known-keys 的 JSON 文件（filesDir/config.json）。
 *
 * <p>键名、默认值、取值范围刻意与原项目 v3 的 {@code core/config.py} 一一对应，
 * 这样浏览器端页面（{@code settings.get / settings.set}）不用改一行代码。
 */
public final class Cfg {

    private static final String TAG = "Cfg";
    private static final String FILE = "config.json";

    /** 与 v3 对齐的默认值（顺序即界面上的顺序）。 */
    private static Map<String, Object> defaults() {
        Map<String, Object> d = new LinkedHashMap<String, Object>();
        // ---------- 叫号 ----------
        d.put("phrase", "请%number%号%name%到%teacher%办公室%note%");
        d.put("play_count", 1);
        d.put("duplicate_minutes", 5);
        d.put("prompt_enabled", true);
        d.put("prompt_sound", "beep");          // beep | none | custom
        d.put("sound_file", "");                // 自定义提示音（App 私有目录里的文件名）
        d.put("volume_enabled", false);
        // 系统音量拉满后再叠加的增益（dB，0~20）；教室喇叭偏小时调大
        d.put("volume_boost_db", 12);
        d.put("idle_clock_sec", 600);   // 多久没叫号就在学号区显示当前时间（秒），默认 10 分钟
        d.put("msg_marquee_sec", 600);   // 文本消息在学号区滚动多久（秒），默认 10 分钟
        d.put("volume", 100);
        d.put("tts_engine", "auto");            // auto | edge | system
        d.put("tts_voice", "");                 // 系统 TTS 的发音人（"名/语言" 形式）
        d.put("tts_rate", 0);
        d.put("teacher", "");
        d.put("org_name", "");            // 组织名称（网页上可改，显示在网页标题和本机屏幕上）
        // ---------- 内网服务 ----------
        d.put("host", "0.0.0.0");
        d.put("port", 8848);
        d.put("autostart", true);
        d.put("pin_required_lan", true);
        // ---------- 监控 ----------
        d.put("monitor_quality", "standard");
        d.put("gesture", "zoom_scroll");
        d.put("remote_touch", "auto");
        // ---------- P2P ----------
        d.put("hostname", "");
        d.put("device_name", "");
        d.put("device_code", "");
        d.put("device_registered", false);
        d.put("signal_url", "wss://signal.xhzx.qzz.io");
        d.put("remote_url", "https://classcaller.xhzx.qzz.io");   // 新版遥控页（Pages: classcaller-next）
        d.put("p2p_enabled", true);
        // 长时间没人操作 → 自动回到叫号器（默认关；分钟数）
        d.put("idle_return", false);
        d.put("idle_return_min", 5);
        // ---------- 监控（摄像头） ----------
        d.put("camera_index", 0);
        d.put("camera_quality", "standard");
        d.put("camera_fps", 10);
        d.put("mic_enabled", true);
        // 麦克风是否「一连接就自动开」。默认关 —— 自动开会让这台设备的音频通路自激（回环/啸叫）。
        // 网页点「听教室声音 / 开始对讲」时用 media.set 临时打开。
        d.put("mic_auto_on", false);
        d.put("talk_enabled", true);
        // ---------- 提权（安卓特有） ----------
        d.put("kiosk_enabled", false);
        // 「专用设备模式」：额外禁掉安装/卸载/应用管理。默认关 ——
        // 开了以后连本 App 自己都更新不了，维护前必须先撤销。
        d.put("kiosk_device", false);
        // ---------- 软件更新 ----------
        // none=不提示 / notify=网页端提示 / auto=自动下载并安装
        d.put("update_policy", "notify");
        d.put("beta_channel", false);   // 内测开关

        // ---------- 录制（监控录像 / 事故录像 / 录播课） ----------
        d.put("rec_on", false);              // 常规录制开关
        d.put("rec_profile", "720p");
        d.put("rec_camera", 0);
        d.put("rec_rotate", -1);        // 旋转提示：-1 自动，0/90/180/270 强制             // 录制用哪个摄像头：0=后置 1=前置        // 清晰度：480p / 720p / 1080p（保持 4:3）
        d.put("rec_keep_hours", 24);         // 连续录像滚动保留小时数 1~2400
        d.put("rec_inc_reset_pwd", true);    // 事故触发：无密码进设置（重置密码）
        d.put("rec_inc_power", true);        // 事故触发：恶意断电（同时发警报）
        d.put("rec_inc_background", true);   // 事故触发：退到后台
        d.put("rec_inc_motion", true);       // 事故触发：画面变化
        d.put("rec_pre_min", 3);             // 事故前 分钟
        d.put("rec_post_min", 3);            // 事故后 分钟
        d.put("rec_lesson_profile", "720p"); // 录课清晰度
        d.put("rec_lesson_fps", 10);         // 录课帧数
        d.put("rec_audio", true);            // 是否把声音录进 MP4              // 是否开启常开环形缓冲（默认关，老师自己开）
        d.put("rec_bps", 1200000);           // 视频码率（bps），1.2Mbps ≈ 0.54GB/小时
        d.put("rec_fps", 10);                // 录制帧率（低帧率省空间）
        d.put("rec_seg_sec", 60);             // 分段长度（秒），越短越抗断电
        d.put("rec_pre_sec", 180);           // 事件前窗口（秒），3 分钟
        d.put("rec_post_sec", 180);          // 事件后继续录（秒），3 分钟
        d.put("rec_cont_days", 0);         // 连续录像保留天数，0=只做 3 分钟环形
        d.put("rec_event_keep_days", 30);    // 事件片段保留天数
        d.put("rec_lesson_keep_days", 0);    // 录播课保留天数，0=不自动删
        d.put("rec_motion_sensitivity", 1);  // 画面突变灵敏度 0保守 1中等 2灵敏
        d.put("rec_sound_on", false);   // 异常声响触发：需求里已去掉，默认关         // 异常声响触发
        d.put("rec_sound_threshold", 70);    // 异常声响阈值（0~100）
        d.put("rec_motion_on", true);        // 画面突变触发
        d.put("rec_power_alarm", true);      // 断电警报（默认开）
        d.put("rec_bg_event", true);         // 切到后台也按事故录像（默认开）
        d.put("boot_show_ui", true);         // 开机/解锁后把叫号界面软性拉回前台
        // 管理密码：进入设置、解除限制 共用同一个（空 = 不设密码）
        d.put("admin_pwd", "");
        d.put("rec_unlocked", false);        // 是否已经被「解除限制」（解除后不自动拉起）
        d.put("rec_unlock_notice", true);    // 网页端是否提示设备被解除限制
        d.put("lan_token", "");
        d.put("write_settings_asked", false);   // 是否已经引导过「修改系统设置」授权          // 局域网登录用的 Cookie，存起来重启后仍有效
        return d;
    }

    private static final Map<String, Integer> MAXLEN = new LinkedHashMap<String, Integer>();

    static {
        MAXLEN.put("phrase", 400);
        MAXLEN.put("teacher", 20);
        MAXLEN.put("host", 64);
        MAXLEN.put("tts_voice", 64);
        MAXLEN.put("hostname", 24);
        MAXLEN.put("device_name", 40);
        MAXLEN.put("device_code", 24);
        MAXLEN.put("signal_url", 200);
        MAXLEN.put("remote_url", 200);
        MAXLEN.put("sound_file", 200);
    }

    private final File file;
    private final Map<String, Object> data;
    private final Object lock = new Object();

    private static Cfg instance;

    public static synchronized Cfg get(Context ctx) {
        if (instance == null) {
            instance = new Cfg(ctx.getApplicationContext());
        }
        return instance;
    }

    public static Cfg get() {
        return instance;
    }

    private Cfg(Context ctx) {
        this.file = new File(ctx.getFilesDir(), FILE);
        this.data = defaults();
        load();
    }

    // ------------------------------------------------------------------ IO
    private void load() {
        FileInputStream in = null;
        try {
            if (!file.exists()) {
                save();
                return;
            }
            in = new FileInputStream(file);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            JSONObject obj = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
            Map<String, Object> defs = defaults();
            for (String k : defs.keySet()) {
                if (obj.has(k)) {
                    data.put(k, coerce(k, obj.opt(k)));
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "配置文件读不出来，用默认值", e);
        } finally {
            close(in);
        }
    }

    public void save() {
        synchronized (lock) {
            FileOutputStream out = null;
            try {
                JSONObject obj = new JSONObject();
                for (Map.Entry<String, Object> e : data.entrySet()) {
                    obj.put(e.getKey(), e.getValue());
                }
                File tmp = new File(file.getParentFile(), FILE + ".tmp");
                out = new FileOutputStream(tmp);
                out.write(obj.toString(2).getBytes("UTF-8"));
                out.flush();
                out.close();
                out = null;
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(file);
            } catch (Exception e) {
                Log.w(TAG, "配置保存失败", e);
            } finally {
                close(out);
            }
        }
    }

    private static void close(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 把前端传来的值收敛到默认值的类型上（与 Python 版 _coerce 等价）。 */
    private static Object coerce(String key, Object value) {
        Map<String, Object> defs = defaults();
        Object def = defs.get(key);
        try {
            if (def instanceof Boolean) {
                if (value instanceof String) {
                    String s = ((String) value).trim().toLowerCase();
                    return s.equals("1") || s.equals("true") || s.equals("yes") || s.equals("on");
                }
                return Boolean.valueOf(String.valueOf(value));
            }
            if (def instanceof Integer) {
                int iv = value instanceof Number ? ((Number) value).intValue()
                        : Integer.parseInt(String.valueOf(value).trim());
                int lo = 0;
                int hi = 100;
                if ("port".equals(key)) {
                    lo = 1;
                    hi = 65535;
                } else if ("play_count".equals(key)) {
                    lo = 1;
                    hi = 10;
                } else if ("duplicate_minutes".equals(key)) {
                    lo = 0;
                    hi = 1440;
                } else if ("tts_rate".equals(key)) {
                    lo = -50;
                    hi = 50;
                } else if ("camera_fps".equals(key)) {
                    lo = 1;
                    hi = 30;
                } else if ("rec_camera".equals(key)) {
                    lo = 0;
                    hi = 1;
                } else if ("rec_rotate".equals(key)) {
                    lo = -1;
                    hi = 270;
                } else if ("camera_index".equals(key)) {
                    lo = 0;
                    hi = 9;
                } else if ("msg_marquee_sec".equals(key) || "idle_clock_sec".equals(key)) {
                    // 时间类配置：默认上限 100 会把 600 秒（10 分钟）夹成 100，单独放开
                    lo = 0;
                    hi = 7200;
                } else if ("idle_return_min".equals(key)) {
                    lo = 1;
                    hi = 120;
                } else if ("rec_bps".equals(key)) {
                    // 码率是百万级，通用上限 100 会把它夹成 100
                    lo = 100000;
                    hi = 8000000;
                } else if ("rec_pre_sec".equals(key) || "rec_post_sec".equals(key)) {
                    lo = 0;
                    hi = 600;
                } else if ("rec_seg_sec".equals(key)) {
                    lo = 2;
                    hi = 120;          // 常规录制按整分钟切，需要 60
                } else if ("rec_pre_min".equals(key) || "rec_post_min".equals(key)) {
                    lo = 0;
                    hi = 120;
                } else if ("rec_keep_hours".equals(key)) {
                    lo = 1;
                    hi = 2400;
                } else if ("rec_fps".equals(key)) {
                    lo = 1;
                    hi = 30;
                } else if ("rec_cont_days".equals(key)) {
                    lo = 0;
                    hi = 30;
                } else if ("rec_event_keep_days".equals(key) || "rec_lesson_keep_days".equals(key)) {
                    lo = 0;
                    hi = 3650;
                } else if ("rec_sound_threshold".equals(key)) {
                    lo = 0;
                    hi = 100;
                } else if ("rec_motion_sensitivity".equals(key)) {
                    lo = 0;
                    hi = 2;
                }
                if (iv < lo) {
                    iv = lo;
                }
                if (iv > hi) {
                    iv = hi;
                }
                return Integer.valueOf(iv);
            }
            if (def instanceof String) {
                String s = value == null ? "" : String.valueOf(value);
                Integer max = MAXLEN.get(key);
                int m = max == null ? 200 : max.intValue();
                return s.length() > m ? s.substring(0, m) : s;
            }
        } catch (Exception e) {
            return def;
        }
        return value;
    }

    // ------------------------------------------------------------- access
    /** 统一的管理密码；兼容旧版本留下的 settings_pwd / rec_unlock_pwd。 */
    public static String adminPwd(android.content.Context ctx) {
        try {
            Cfg c = get(ctx);
            String v = c.str("admin_pwd");
            if (v != null && v.trim().length() > 0) {
                return v.trim();
            }
            String old = c.str("rec_unlock_pwd");
            if (old == null || old.trim().length() == 0) {
                old = c.str("settings_pwd");
            }
            return old == null ? "" : old.trim();
        } catch (Throwable e) {
            return "";
        }
    }

    /** 写入管理密码（同时清掉旧键，避免以后又冒出来）。 */
    public static void setAdminPwd(android.content.Context ctx, String pwd) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<String, Object>();
        m.put("admin_pwd", pwd == null ? "" : pwd.trim());
        m.put("rec_unlock_pwd", "");
        m.put("settings_pwd", "");
        get(ctx).update(m);
    }

    public Object get(String key) {
        synchronized (lock) {
            Object v = data.get(key);
            if (v == null) {
                return defaults().get(key);
            }
            return v;
        }
    }

    public String str(String key) {
        Object v = get(key);
        return v == null ? "" : String.valueOf(v);
    }

    public int num(String key) {
        Object v = get(key);
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    public boolean bool(String key) {
        Object v = get(key);
        if (v instanceof Boolean) {
            return ((Boolean) v).booleanValue();
        }
        return "true".equalsIgnoreCase(String.valueOf(v));
    }

    /** 深拷贝一份，供 status/settings.get 直接返回。 */
    public Map<String, Object> asMap() {
        synchronized (lock) {
            return new LinkedHashMap<String, Object>(data);
        }
    }

    public JSONObject asJson() {
        JSONObject o = new JSONObject();
        try {
            for (Map.Entry<String, Object> e : asMap().entrySet()) {
                o.put(e.getKey(), e.getValue());
            }
        } catch (JSONException ignored) {
        }
        return o;
    }

    /** 只写入已知键，返回最新配置。 */
    public Map<String, Object> update(Map<?, ?> patch) {
        if (patch == null) {
            return asMap();
        }
        Map<String, Object> defs = defaults();
        synchronized (lock) {
            for (Map.Entry<?, ?> e : patch.entrySet()) {
                String k = String.valueOf(e.getKey());
                if (defs.containsKey(k)) {
                    data.put(k, coerce(k, e.getValue()));
                }
            }
        }
        save();
        return asMap();
    }

    public static List<String> keys() {
        return new ArrayList<String>(Arrays.asList(defaults().keySet().toArray(new String[0])));
    }
}
