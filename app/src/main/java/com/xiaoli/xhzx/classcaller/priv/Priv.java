package com.xiaoli.xhzx.classcaller.priv;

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
    public static boolean isDeviceOwner(Context ctx) {
        try {
            android.app.admin.DevicePolicyManager dpm = Protect.dpm(ctx);
            return dpm != null && dpm.isDeviceOwnerApp(ctx.getPackageName());
        } catch (Throwable e) {
            return false;
        }
    }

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

    public static String kind(Context ctx) {
        if (isDeviceOwner(ctx)) {
            return "device_owner";
        }
        if (dhizukuAvailable(ctx) && dhizukuGranted()) {
            return "dhizuku";
        }
        return "none";
    }

    /** 界面/网页用的状态：一次性把「为什么不能用」也带回去。 */
    public static JSONObject stateJson(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            boolean doOwner = isDeviceOwner(ctx);
            boolean dzAvail = dhizukuAvailable(ctx);
            boolean dzGranted = dzAvail && dhizukuGranted();
            o.put("kind", doOwner ? "device_owner" : (dzGranted ? "dhizuku" : "none"));
            o.put("deviceOwner", doOwner);
            o.put("dhizukuAvailable", dzAvail);
            o.put("dhizukuGranted", dzGranted);
            o.put("dhizukuError", dhizukuError);
            o.put("sdk", Build.VERSION.SDK_INT);
            o.put("kiosk", Cfg.get(ctx).bool("kiosk_enabled"));
            if (doOwner) {
                JSONObject st = new JSONObject(Protect.stateJson(ctx));
                o.put("protect", st);
            } else if (dzGranted) {
                String st = withService(ctx, new Call() {
                    @Override
                    public String run(CcUserService.Client c) {
                        return c.state();
                    }
                });
                o.put("protect", st == null ? new JSONObject() : new JSONObject(st));
            }
            o.put("help", doOwner || dzGranted ? ""
                    : "提权方式：① 把本机设为设备所有者（adb shell dpm set-device-owner "
                    + "com.xiaoli.xhzx.classcaller/.priv.CcAdmin）；"
                    + "② 或装 Dhizuku 并在其中给本 App 授权。"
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
    public static JSONObject apply(Context ctx, JSONObject options) {
        final String opt = options == null ? "{}" : options.toString();
        JSONObject out = new JSONObject();
        try {
            if (isDeviceOwner(ctx)) {
                return new JSONObject(Protect.apply(ctx, opt));
            }
            if (dhizukuAvailable(ctx) && dhizukuGranted()) {
                String r = withService(ctx, new Call() {
                    @Override
                    public String run(CcUserService.Client c) {
                        return c.apply(opt);
                    }
                });
                return r == null ? fallback("Dhizuku 服务没有连上") : new JSONObject(r);
            }
            return fallback("没有设备所有者权限（既不是 device owner，也没通过 Dhizuku 授权）");
        } catch (Throwable e) {
            Log.w(TAG, "apply 失败", e);
            return fallback(String.valueOf(e.getMessage()));
        }
    }

    public static JSONObject clear(Context ctx) {
        try {
            if (isDeviceOwner(ctx)) {
                return new JSONObject(Protect.clear(ctx));
            }
            if (dhizukuAvailable(ctx) && dhizukuGranted()) {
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
                dhizukuError = "Dhizuku 用户服务连接超时";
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
