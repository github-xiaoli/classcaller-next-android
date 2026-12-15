package com.xiaoli.xhzx.classcaller;

import android.content.Context;
import android.util.Log;

import com.xiaoli.xhzx.classcaller.core.Api;
import com.xiaoli.xhzx.classcaller.core.Cfg;
import com.xiaoli.xhzx.classcaller.core.Pin;
import com.xiaoli.xhzx.classcaller.core.Speaker;
import com.xiaoli.xhzx.classcaller.core.Store;
import com.xiaoli.xhzx.classcaller.core.Tls;

/**
 * 全局装配点：所有单例在这里初始化一次，界面和网络层都从这里拿。
 *
 * <p>初始化分两步：
 * <ul>
 *   <li>{@link #ensure(Context)}：只碰内存和本地文件（配置、数据库、PIN、语音），
 *       在 {@code Application.onCreate} 里调用，很快；</li>
 *   <li>{@link #start(Context)}：拉起网络服务（P2P 信令 + 局域网 HTTP），
 *       由界面在拿到权限之后调用。</li>
 * </ul>
 */
public final class Core {

    /** ensure() 里的「一次性启动任务」是否已经跑过（每个进程一次）。 */
    private static boolean onceAfterEnsure = false;

    private static final String TAG = "Core";

    public static final String VERSION_NAME = "0.2.59";
    public static final String VERSION_CODE = "61";

    private static Context app;
    private static Api api;

    private Core() {
    }

    public static synchronized void ensure(Context ctx) {
        if (app == null) {
            app = ctx.getApplicationContext();
        }
        // 一个一个来：任何一环在老设备上初始化失败，都不能让 App 起不来
        try {
            Cfg.get(app);
        } catch (Throwable e) {
            Log.w(TAG, "配置初始化失败", e);
        }
        try {
            Store.get(app);
        } catch (Throwable e) {
            Log.w(TAG, "数据库初始化失败", e);
        }
        try {
            Pin.get(app);
        } catch (Throwable e) {
            Log.w(TAG, "PIN 初始化失败", e);
        }
        try {
            Speaker.get(app);       // 系统 TTS 在个别老 ROM 上会抛异常
        } catch (Throwable e) {
            Log.w(TAG, "语音初始化失败", e);
        }
        try {
            Tls.init(app);
        } catch (Throwable e) {
            Log.w(TAG, "TLS 初始化失败", e);
        }
        // 进程启动时（不管是从桌面点开、还是开机自启）跑一次：
        // ① 探一下 Dhizuku 用户服务能不能绑上（只读，不改策略）；
        // ② 把配置里的组织名同步到系统。
        // 注意：以前这两件事只写在 start() 里，而 start() 只有开机广播/「重启软件」才调，
        // 手动打开 App 根本不会执行 —— 这是个真 bug。
        if (!onceAfterEnsure) {
            onceAfterEnsure = true;
            installCrashLogger();
            startAliveHeartbeat();
            try {
                com.xiaoli.xhzx.classcaller.BootReceiver.scheduleWakeWatchdog(app);
            } catch (Throwable ignored) {
            }
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.util.Log.i("CCPriv", "开始探测 Dhizuku 用户服务");
                        org.json.JSONObject o = com.xiaoli.xhzx.classcaller.priv.Priv.apply(app,
                                new org.json.JSONObject().put("ping", true));
                        String r = "用户服务探测：" + (o == null ? "null" : o.toString());
                        android.util.Log.i("CCPriv", r);
                        try {
                            com.xiaoli.xhzx.classcaller.core.Store.get(app).log("priv.ping", r);
                        } catch (Throwable ignored) {
                        }
                    } catch (Throwable e) {
                        android.util.Log.w("CCPriv", "用户服务探测异常", e);
                        try {
                            com.xiaoli.xhzx.classcaller.core.Store.get(app).log("priv.ping",
                                    "用户服务探测异常：" + e);
                        } catch (Throwable ignored) {
                        }
                    }
                    syncOrgName();
                }
            }, "priv-probe").start();
        }
    }

    /** 把未捕获异常（Java 崩溃）写进运行日志，方便事后查「听声音就崩」这类问题。 */
    private static void installCrashLogger() {
        try {
            final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                @Override
                public void uncaughtException(Thread t, Throwable e) {
                    try {
                        java.io.StringWriter sw = new java.io.StringWriter();
                        e.printStackTrace(new java.io.PrintWriter(sw));
                        String s = sw.toString();
                        if (s.length() > 1200) {
                            s = s.substring(0, 1200);
                        }
                        Store.get(app).log("crash",
                                "未捕获异常（线程 " + t.getName() + "）：" + e + "\n" + s);
                    } catch (Throwable ignored) {
                    }
                    if (prev != null) {
                        prev.uncaughtException(t, e);
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /**
     * 存活心跳：每 10 秒写一次 filesDir/app_alive 的修改时间。
     *
     * <p>配合 {@link com.xiaoli.xhzx.classcaller.BootReceiver} 的定时唤醒（AlarmManager，每分钟一次）：
     * 心跳超过 2 分钟没更新 = 进程已经死了（崩溃/被系统杀），就把界面重新拉起来。
     * 以前 App 崩了就是「起不来」——没有任何人会再拉起它。
     */
    private static void startAliveHeartbeat() {
        try {
            Thread th = new Thread(new Runnable() {
                @Override
                public void run() {
                    for (;;) {
                        try {
                            java.io.File f = new java.io.File(app.getFilesDir(), "app_alive");
                            java.io.FileOutputStream o = new java.io.FileOutputStream(f, false);
                            o.write(String.valueOf(System.currentTimeMillis()).getBytes("UTF-8"));
                            o.close();
                        } catch (Throwable ignored) {
                        }
                        try {
                            Thread.sleep(10000L);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
            }, "cc-alive");
            th.setDaemon(true);
            th.start();
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void start(Context ctx) {
        ensure(ctx);
        try {
            com.xiaoli.xhzx.classcaller.core.NetWatch.get(app).start();
        } catch (Throwable e) {
            Log.w(TAG, "网络检测启动失败", e);
        }
        try {
            com.xiaoli.xhzx.classcaller.core.WifiGuard.start(app);
        } catch (Throwable e) {
            Log.w(TAG, "Wi-Fi 看护启动失败", e);
        }
        try {
            if (Cfg.get(app).bool("p2p_enabled")) {
                com.xiaoli.xhzx.classcaller.net.RtcHost.get(app).start();
            }
        } catch (Throwable e) {
            Log.w(TAG, "P2P 启动失败", e);
        }
        try {
            com.xiaoli.xhzx.classcaller.http.LocalHttp.get(app).start();
        } catch (Throwable e) {
            Log.w(TAG, "局域网服务启动失败", e);
        }
        syncOrgName();
        autoUpdateIfNeeded();
    }

    /**
     * 启动时把「组织名称」重新同步到系统。
     *
     * <p>为什么要每次启动都做：系统里的组织名（锁屏上「此设备由 XXX 管理」）
     * 会因为重装、Dhizuku 重新激活、撤销限制等操作被清掉，
     * 光在设置页保存一次不够 —— 用户重装后会发现名字又没了。
     * 所以启动时按配置里存的 `org_name` 再写一遍（没配置就跳过）。
     */
    private static void syncOrgName() {
        try {
            final String org = Cfg.get(app).str("org_name");
            final boolean hasOrg = org != null && org.trim().length() > 0;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    // ① 维护性保险：没开「专用设备模式」就解除安装/卸载限制。
                    //    这几条一旦误开，连 App 自己都更新不了，只能手动来救。
                    try {
                        if (!Cfg.get(app).bool("kiosk_device")) {
                            org.json.JSONObject c = new org.json.JSONObject();
                            c.put("clearInstallLock", true);
                            com.xiaoli.xhzx.classcaller.priv.Priv.apply(app, c);
                        }
                    } catch (Throwable ignored) {
                    }
                    if (!hasOrg) {
                        return;
                    }
                    try {
                        org.json.JSONObject opt = new org.json.JSONObject();
                        opt.put("org_name", org.trim());
                        org.json.JSONObject r =
                                com.xiaoli.xhzx.classcaller.priv.Priv.apply(app, opt);
                        boolean ok = r != null && r.optBoolean("ok");
                        com.xiaoli.xhzx.classcaller.core.Store.get(app).log("priv.org",
                                "启动同步组织名称「" + org.trim() + "」："
                                        + (ok ? "成功" : "跳过/失败（可能没有设备所有者权限）"));
                    } catch (Throwable e) {
                        Log.w(TAG, "同步组织名称失败", e);
                    }
                }
            }, "org-sync").start();
        } catch (Throwable e) {
            Log.w(TAG, "同步组织名称失败", e);
        }
    }


    /**
     * 更新策略 = auto 时，后台检查并静默安装新版本。
     *
     * <p>只在启动时跑一次（等于天然节流），避免每次都联网。
     * 没有设备所有者权限时不下载、也不弹任何东西 —— 因为装不上，
     * 这种情况交给网页/设置页的手动按钮处理。
     */
    private static void autoUpdateIfNeeded() {
        try {
            if (!"auto".equals(Cfg.get(app).str("update_policy"))) {
                return;
            }
        } catch (Throwable e) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    com.xiaoli.xhzx.classcaller.core.Store.get(app).log("update", "自动更新策略：开始检查");
                    org.json.JSONObject chk = api(app).dispatch("update.check",
                            new org.json.JSONObject(), true);
                    if (chk == null || !chk.optBoolean("has_update", false)) {
                        com.xiaoli.xhzx.classcaller.core.Store.get(app).log("update", "自动更新：已是最新");
                        return;
                    }
                    String latest = chk.optString("latest");
                    com.xiaoli.xhzx.classcaller.core.Store.get(app).log("update",
                            "自动更新：发现 " + latest + "，开始下载");
                    org.json.JSONObject dp = new org.json.JSONObject();
                    dp.put("url", chk.optString("url"));
                    org.json.JSONObject dl = api(app).dispatch("update.download", dp, true);
                    if (dl == null || !dl.optBoolean("ok")) {
                        com.xiaoli.xhzx.classcaller.core.Store.get(app).log("update",
                                "自动更新：下载失败 " + (dl == null ? "" : dl.optString("error")));
                        return;
                    }
                    org.json.JSONObject ins = api(app).dispatch("update.install",
                            new org.json.JSONObject(), true);
                    boolean silent = ins != null && ins.optBoolean("silent");
                    com.xiaoli.xhzx.classcaller.core.Store.get(app).log("update",
                            silent ? ("自动更新：已静默安装 " + latest)
                                   : ("自动更新：没有设备所有者权限，改为手动安装（" + latest + "）"));
                } catch (Throwable e) {
                    Log.w(TAG, "自动更新失败", e);
                }
            }
        }, "auto-update").start();
    }

    /** 「重启软件」用：把网络相关的服务全停掉（不杀进程）。 */
    public static synchronized void stopAll(Context ctx) {
        ensure(ctx);
        try {
            com.xiaoli.xhzx.classcaller.net.RtcHost.get(app).stop();
        } catch (Throwable ignored) {
        }
        try {
            com.xiaoli.xhzx.classcaller.http.LocalHttp.get(app).stop();
        } catch (Throwable ignored) {
        }
    }

    /** 「重启软件」：只重启网络服务，不杀进程（教室设备别随便掉线）。 */
    public static synchronized void restartServices(Context ctx) {
        ensure(ctx);
        try {
            com.xiaoli.xhzx.classcaller.net.RtcHost.get(app).stop();
        } catch (Throwable ignored) {
        }
        try {
            com.xiaoli.xhzx.classcaller.http.LocalHttp.get(app).stop();
        } catch (Throwable ignored) {
        }
        try {
            Thread.sleep(400);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        start(ctx);
    }

    public static synchronized Api api(Context ctx) {
        ensure(ctx);
        if (api == null) {
            api = new Api(app);
        }
        return api;
    }

    public static Api api() {
        return app == null ? null : api(app);
    }

    public static Context ctx() {
        return app;
    }

    /** 开机自启开关（设置里关掉就不再自动起服务）。 */
    public static boolean startAllowed(Context ctx) {
        try {
            return Cfg.get(ctx).bool("autostart");
        } catch (Throwable e) {
            return true;
        }
    }
}
