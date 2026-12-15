package com.xiaoli.xhzx.classcaller.priv;


import com.xiaoli.xhzx.classcaller.core.Store;
import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import com.xiaoli.xhzx.classcaller.core.Cfg;

import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 提权门面（跑在本 App 进程里）：判断「现在能用哪种方式拿到设备所有者能力」，
 * 然后把活交给 {@link Protect}（本机是 DO）或 {@link CcUserService}（走 Dhizuku）。
 *
 * <h3>三种状态</h3>
 * <ul>
 *   <li>{@code device_owner}：本 App 已被设为设备所有者（{@code adb shell dpm set-device-owner …}），
 *       能力最全、最稳；</li>
 *   <li>{@code dhizuku}：手机装了 Dhizuku 并已激活设备所有者，且本 App 在 Dhizuku 里授过权，
 *       我们的服务跑在 Dhizuku 的进程里借用它的权限；</li>
 *   <li>{@code none}：没提权，只有普通应用能力（主屏幕应用、开机自启、叫号、监控都照常可用）。</li>
 * </ul>
 */
public final class Priv {

    private static final String TAG = "Priv";

    private static IBinder serviceBinder;
    private static String dhizukuError = "";

    private Priv() {
    }

    // ================================================================== 探测
    private static boolean dhizukuAvailable(Context ctx) {
        try {
            return com.rosan.dhizuku.api.Dhizuku.init(ctx);
        } catch (Throwable e) {
            dhizukuError = String.valueOf(e.getMessage());
            return false;
        }
    }

    private static boolean dhizukuGranted() {
        try {
            return com.rosan.dhizuku.api.Dhizuku.isPermissionGranted();
        } catch (Throwable e) {
            dhizukuError = String.valueOf(e.getMessage());
            return false;
        }
    }

    /** 只认 Dhizuku 一条提权路（本 App 自己不再申请设备所有者）。 */
    public static String kind(Context ctx) {
        if (dhizukuAvailable(ctx) && dhizukuGranted()) {
            return "dhizuku";
        }
        return "none";
    }

    /** 界面/网页用的状态：一次性把「为什么不能用」也带回去。 */
    public static JSONObject stateJson(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            boolean dzAvail = dhizukuAvailable(ctx);
            boolean dzGranted = dzAvail && dhizukuGranted();
            o.put("kind", dzGranted ? "dhizuku" : "none");
            o.put("dhizukuAvailable", dzAvail);
            o.put("dhizukuGranted", dzGranted);
            o.put("dhizukuError", dhizukuError);
            o.put("sdk", Build.VERSION.SDK_INT);
            o.put("kiosk", Cfg.get(ctx).bool("kiosk_enabled"));
            if (dzGranted) {
                String st = withService(ctx, new Call() {
                    @Override
                    public String run(CcUserService.Client c) {
                        return c.state();
                    }
                });
                o.put("protect", st == null ? new JSONObject() : new JSONObject(st));
            }
            o.put("help", dzGranted ? ""
                    : "提权方式：安装 Dhizuku 并把它激活为设备所有者，然后在本页点"
                    + "「Dhizuku 授权」允许本 App 使用它的权限。"
                    + "不提权也不影响叫号、消息、监控和局域网访问。");
        } catch (Throwable e) {
            try {
                o.put("kind", "none");
                o.put("error", String.valueOf(e.getMessage()));
            } catch (Exception ignored) {
            }
        }
        return o;
    }

    // ================================================================== 应用
    /** 应用保护项；options 见 {@link Protect#apply}。 */
    /** 把 Dhizuku 侧返回的失败项写进本进程日志（那边写不到我们的数据库）。 */
    private static void logFailures(Context ctx, JSONObject result) {
        try {
            if (result == null) {
                return;
            }
            // Protect 里 failed 是 JSONArray（每项是「项目：原因」），也可能被做成 JSONObject
            org.json.JSONArray arr = result.optJSONArray("failed");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i);
                    if (s.length() > 0) {
                        Store.get(ctx).log("priv.fail", s);
                    }
                }
                return;
            }
            JSONObject failed = result.optJSONObject("failed");
            if (failed == null) {
                return;
            }
            java.util.Iterator<String> it = failed.keys();
            while (it.hasNext()) {
                String k = it.next();
                Store.get(ctx).log("priv.fail", k + "：" + failed.optString(k));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 本 App 自己是不是设备所有者（用 adb set-device-owner 设过就是 true）。 */
    public static boolean isSelfDeviceOwner(Context ctx) {
        try {
            android.app.admin.DevicePolicyManager d =
                    (android.app.admin.DevicePolicyManager) ctx.getSystemService(
                            Context.DEVICE_POLICY_SERVICE);
            return d != null && d.isDeviceOwnerApp(ctx.getPackageName());
        } catch (Throwable e) {
            return false;
        }
    }

    public static JSONObject apply(Context ctx, JSONObject options) {
        // 统一兜底：所有走 Dhizuku 的 apply 都要知道「白名单里写谁的包名」
        try {
            if (options == null) {
                options = new JSONObject();
            }
            if (!options.has("self_pkg") || options.optString("self_pkg").length() == 0) {
                options.put("self_pkg", ctx.getPackageName());
            }
        } catch (Throwable ignored) {
        }
        // 自己就是设备所有者 → 直接在本进程干，不需要 Dhizuku 的用户服务
        if (isSelfDeviceOwner(ctx)) {
            try {
                String r = Protect.apply(ctx, options == null ? "{}" : options.toString());
                JSONObject out = new JSONObject(r);
                logFailures(ctx, out);
                return out;
            } catch (Throwable e) {
                Log.w(TAG, "本进程 apply 失败", e);
                return fallback(String.valueOf(e.getMessage()));
            }
        }
        final String opt = options == null ? "{}" : options.toString();
        try {
            if (dhizukuAvailable(ctx) && dhizukuGranted()) {
                // ① 优先走「直连」：binderWrapper 替换 mService。
                // 它只在自家进程做一次 Binder 调用，不 fork app_process，
                // 所以华为/荣耀这类 ROM 上不会触发 HwResources 崩溃。
                if (DhizukuDpm.ready(ctx)) {
                    try {
                        JSONObject out = new JSONObject(Protect.apply(DhizukuDpm.dpCtx(), opt));
                        logFailures(ctx, out);
                        return out;
                    } catch (Throwable e) {
                        Log.w(TAG, "Dhizuku 直连失败，降级到用户服务", e);
                        DhizukuDpm.reset();
                    }
                } else {
                    try {
                        Store.get(ctx).log("priv.direct", "直连不可用：" + DhizukuDpm.error());
                    } catch (Throwable ignored) {
                    }
                }
                // ② 直连不行再走原来的用户服务
                String r = withService(ctx, new Call() {
                    @Override
                    public String run(CcUserService.Client c) {
                        return c.apply(opt);
                    }
                });
                if (r == null) {
                    Store.get(ctx).log("priv.fail", "Dhizuku 服务没连上：" + dhizukuError);
                    return fallback("Dhizuku 服务没连上：" + dhizukuError);
                }
                JSONObject out = new JSONObject(r);
                logFailures(ctx, out);
                return out;
            }
            return fallback("没有设备所有者权限：请先在 Dhizuku 里给本 App 授权");
        } catch (Throwable e) {
            Log.w(TAG, "apply 失败", e);
            return fallback(String.valueOf(e.getMessage()));
        }
    }

    /** 设备所有者权限是否已就绪（Dhizuku 可用且已授权）。只读判断，不改任何策略。 */
    public static boolean deviceOwnerReady(Context ctx) {
        try {
            return dhizukuAvailable(ctx) && dhizukuGranted();
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * 静默安装 APK。没有设备所有者权限时返回 ok=false / error=need_manual，
     * 由调用方拉起系统安装界面让用户手动点。
     */
    public static JSONObject installApk(Context ctx, String path, final boolean restoreBlock) {
        final java.io.File apk = new java.io.File(path == null ? "" : path);
        if (isSelfDeviceOwner(ctx)) {
            android.os.ParcelFileDescriptor pfd = null;
            try {
                pfd = android.os.ParcelFileDescriptor.open(apk,
                        android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                return new JSONObject(Protect.installApk(ctx, pfd, restoreBlock));
            } catch (Throwable e) {
                Log.w(TAG, "本进程安装失败", e);
                return fallback(String.valueOf(e.getMessage()));
            } finally {
                try {
                    if (pfd != null) {
                        pfd.close();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        try {
            if (dhizukuAvailable(ctx) && dhizukuGranted()) {
                // ① 优先走 Dhizuku 用户服务：它跑在 Dhizuku 的设备所有者进程里（uid 是 DO），
                //    PackageInstaller 才会认；本进程"直连"包装 DPM 装不了——
                //    系统会报 SecurityException: Package com.rosan.dhizuku does not belong to <uid>。
                String r = withService(ctx, new Call() {
                    @Override
                    public String run(CcUserService.Client c) {
                        return c.installApk(apk, restoreBlock);
                    }
                });
                if (r != null) {
                    JSONObject j = new JSONObject(r);
                    if (j.optBoolean("ok")) {
                        return j;
                    }
                    Store.get(ctx).log("priv.fail",
                            "用户服务静默安装失败：" + j.optString("error"));
                } else {
                    Store.get(ctx).log("priv.fail", "Dhizuku 服务没连上（安装）：" + dhizukuError);
                }
                // ② 用户服务不行，再试直连（有些 ROM 上直连反而可用）
                if (DhizukuDpm.ready(ctx)) {
                    android.os.ParcelFileDescriptor pfd1 = null;
                    try {
                        pfd1 = android.os.ParcelFileDescriptor.open(apk,
                                android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                        JSONObject j2 = new JSONObject(Protect.installApk(
                                DhizukuDpm.dpCtx(), pfd1, restoreBlock));
                        if (j2.optBoolean("ok")) {
                            return j2;
                        }
                        Store.get(ctx).log("priv.fail",
                                "直连静默安装失败：" + j2.optString("error"));
                    } catch (Throwable e) {
                        Log.w(TAG, "直连安装失败", e);
                    } finally {
                        DhizukuDpm.reset();
                        try {
                            if (pfd1 != null) {
                                pfd1.close();
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
                return fallback("设备所有者静默安装失败：" + dhizukuError);
            }
            return fallback("没有设备所有者权限，无法静默安装");
        } catch (Throwable e) {
            Log.w(TAG, "installApk 失败", e);
            return fallback(String.valueOf(e.getMessage()));
        }
    }

    /** 重启设备（需要设备所有者权限，走 Dhizuku 用户服务）。 */
    public static JSONObject reboot(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            o.put("reboot", true);
        } catch (Exception ignored) {
        }
        return apply(ctx, o);
    }

    public static JSONObject clear(Context ctx) {
        try {
            // 自己就是设备所有者 → 直接在本进程解除
            if (isSelfDeviceOwner(ctx)) {
                return new JSONObject(Protect.clear(ctx));
            }
            if (dhizukuAvailable(ctx) && dhizukuGranted()) {
                // ① 直连通道（和 apply 同一条路），不走会崩的用户服务
                if (DhizukuDpm.ready(ctx)) {
                    try {
                        return new JSONObject(Protect.clear(DhizukuDpm.dpCtx()));
                    } catch (Throwable e) {
                        Log.w(TAG, "直连解除失败，降级到用户服务", e);
                        DhizukuDpm.reset();
                    }
                } else {
                    try {
                        Store.get(ctx).log("priv.direct", "解除时直连不可用：" + DhizukuDpm.error());
                    } catch (Throwable ignored) {
                    }
                }
                // ② 兜底：用户服务
                String r = withService(ctx, new Call() {
                    @Override
                    public String run(CcUserService.Client c) {
                        return c.clear();
                    }
                });
                return r == null ? fallback("Dhizuku 服务没有连上") : new JSONObject(r);
            }
            return fallback("没有设备所有者权限");
        } catch (Throwable e) {
            return fallback(String.valueOf(e.getMessage()));
        }
    }

    /** 把当前设置里勾选的保护项应用一遍（界面上的「立即生效」）。 */
    public static JSONObject applyFromCfg(Context ctx) {
        Cfg cfg = Cfg.get(ctx);
        JSONObject opt = new JSONObject();
        try {
            opt.put("restrictions", true);
            opt.put("statusBar", cfg.bool("kiosk_enabled"));
            opt.put("keyguard", cfg.bool("kiosk_enabled"));
            opt.put("kiosk", cfg.bool("kiosk_enabled"));
            opt.put("volumeLock", cfg.bool("volume_enabled"));
            opt.put("airplaneOff", false);
            // 必须带：Protect.apply 跑在 Dhizuku 进程/上下文里时，ctx.getPackageName() 是
            // com.rosan.dhizuku —— 不传 self_pkg，锁定任务白名单就会写成 Dhizuku 的包名，
            // isLockTaskPermitted(我们) 永远是 false → 信息亭静默失效。
            opt.put("self_pkg", ctx.getPackageName());
        } catch (Exception ignored) {
        }
        return apply(ctx, opt);
    }

    /** 请求 Dhizuku 授权（会弹 Dhizuku 的确认界面）。 */
    public static void requestDhizuku(final Context ctx, final Runnable done) {
        try {
            if (!dhizukuAvailable(ctx)) {
                // 连不上就把原因直接告诉用户（最常见的是包可见性/没装/没激活）
                android.widget.Toast.makeText(ctx,
                        "连不上 Dhizuku：" + (dhizukuError.length() > 0 ? dhizukuError : "未安装或未激活"),
                        android.widget.Toast.LENGTH_LONG).show();
                if (done != null) {
                    done.run();
                }
                return;
            }
            com.rosan.dhizuku.api.Dhizuku.requestPermission(
                    new com.rosan.dhizuku.api.DhizukuRequestPermissionListener() {
                        @Override
                        public void onRequestPermission(int grantResult) {
                            if (done != null) {
                                done.run();
                            }
                        }
                    });
        } catch (Throwable e) {
            dhizukuError = String.valueOf(e.getMessage());
            if (done != null) {
                done.run();
            }
        }
    }

    // ============================================================== Dhizuku 绑定
    private interface Call {
        String run(CcUserService.Client client);
    }

    private static String withService(Context ctx, final Call call) {
        IBinder b = serviceBinder;
        if (b != null && b.isBinderAlive()) {
            return call.run(new CcUserService.Client(b));
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<IBinder> got = new AtomicReference<IBinder>(null);
        ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                got.set(service);
                serviceBinder = service;
                latch.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                serviceBinder = null;
            }
        };
        try {
            ComponentName cn = new ComponentName(ctx.getPackageName(), CcUserService.class.getName());
            com.rosan.dhizuku.api.DhizukuUserServiceArgs args =
                    new com.rosan.dhizuku.api.DhizukuUserServiceArgs(cn);
            boolean sent = com.rosan.dhizuku.api.Dhizuku.bindUserService(args, conn, 10000L, null);
            if (!sent) {
                dhizukuError = "Dhizuku 拒绝启动用户服务";
                return null;
            }
            if (!latch.await(10, TimeUnit.SECONDS)) {
                // 典型场景：华为/荣耀 ROM 上 Dhizuku 的用户服务进程会崩
                // （HwResources 在裸进程里取不到主题资源），表现为永远等不到连接。
                // 这里直接给用户可执行的下一步，而不是一句技术黑话。
                dhizukuError = "Dhizuku 的用户服务在这台设备上连不上（常见于华为/荣耀 ROM）。"
                        + "解决办法：打开 Dhizuku →「激活（通过 Dhizuku）」→ 勾选「班级叫号器」→ 确认，"
                        + "把设备所有者转给叫号器自己，之后提权就能正常用了。";
                return null;
            }
            IBinder binder = got.get();
            if (binder == null) {
                return null;
            }
            return call.run(new CcUserService.Client(binder));
        } catch (Throwable e) {
            dhizukuError = String.valueOf(e.getMessage());
            Log.w(TAG, "Dhizuku 绑定失败", e);
            return null;
        }
    }

    private static JSONObject fallback(String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("error", msg == null ? "提权不可用" : msg);
        } catch (Exception ignored) {
        }
        return o;
    }
}
