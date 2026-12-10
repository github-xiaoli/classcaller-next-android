package com.xiaoli.xhzx.classcaller.priv;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 提权保护的**实际执行体**。
 *
 * <p>这个类有两个宿主：
 * <ul>
 *   <li>本 App 自己是设备所有者时，直接在本进程跑；</li>
 *   <li>走 Dhizuku 时，由 {@link CcUserService} 在 Dhizuku 的设备所有者进程里跑
 *       （所以这里只能用 {@link Context} + 系统 API，不能碰本 App 的资源与单例）。</li>
 * </ul>
 *
 * <h3>能禁什么、不能禁什么（实测结论，别被厂商宣传骗）</h3>
 * <table>
 *   <tr><th>能力</th><th>做法</th><th>最低版本</th></tr>
 *   <tr><td>锁音量（用户改不了）</td><td>{@code DISALLOW_ADJUST_VOLUME} + 自身设置媒体音量</td>
 *       <td>Android 6.0（限制项本身更早，但生效从 6.0 起稳）</td></tr>
 *   <tr><td>禁改 WiFi / 移动数据 / 飞行模式</td>
 *       <td>{@code DISALLOW_CONFIG_WIFI}、{@code DISALLOW_CONFIG_MOBILE_NETWORKS}、
 *           {@code DISALLOW_AIRPLANE_MODE}、{@code DISALLOW_CHANGE_WIFI_STATE}</td>
 *       <td>5.0 起（后两项为 12/13 起）</td></tr>
 *   <tr><td>禁装/卸应用、禁恢复出厂、禁安全模式、禁多用户</td><td>对应 {@code DISALLOW_*} 限制项</td>
 *       <td>5.0</td></tr>
 *   <tr><td>屏蔽状态栏下拉、锁屏</td><td>{@code setStatusBarDisabled}、{@code setKeyguardDisabled}</td>
 *       <td>6.0</td></tr>
 *   <tr><td>屏蔽 Home/最近任务/通知/**电源长按菜单**</td>
 *       <td>锁定任务模式（Kiosk）+ {@code LOCK_TASK_FEATURE_NONE}</td>
 *       <td>9.0（8.0 只能部分）</td></tr>
 * </table>
 *
 * <p><b>做不到的</b>：物理长按电源键 8~10 秒的硬件强制重启、拔电池、拔 SIM 卡、
 * 关掉路由器。这些不是软件权限能挡的，别对用户承诺。
 */
public final class Protect {

    private static final String TAG = "Protect";

    /** 需要禁掉的用户限制项（键=常量名，值=实际字符串）。 */
    private static final String[][] RESTRICTIONS = new String[][]{
            {"禁改WiFi", UserManager.DISALLOW_CONFIG_WIFI},
            {"禁开关WiFi", UserManager.DISALLOW_CHANGE_WIFI_STATE},
            {"禁改移动网络", UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS},
            {"禁飞行模式", UserManager.DISALLOW_AIRPLANE_MODE},
            {"禁重置网络", UserManager.DISALLOW_NETWORK_RESET},
            {"禁恢复出厂", UserManager.DISALLOW_FACTORY_RESET},
            {"禁安全模式", UserManager.DISALLOW_SAFE_BOOT},
            // 「禁装应用 / 禁卸载应用 / 禁应用管理」默认**不启用**：
            // 这三条会把设备主人自己也锁在外面 —— App 升级、系统更新、紧急修复全都做不了
            // （实测：一旦启用，连 adb install 和 adb uninstall 都会被系统拒绝）。
            // 需要「专用设备、只准看叫号」的场合再单独勾选。
            {"禁加用户", UserManager.DISALLOW_ADD_USER},
            {"禁删用户", UserManager.DISALLOW_REMOVE_USER},
            {"禁切换用户", UserManager.DISALLOW_USER_SWITCH},
            {"禁USB传文件", UserManager.DISALLOW_USB_FILE_TRANSFER},
            {"禁挂载U盘", UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA},
            {"禁热点", UserManager.DISALLOW_CONFIG_TETHERING},
            {"禁改时间", UserManager.DISALLOW_CONFIG_DATE_TIME},
            {"禁改息屏时间", UserManager.DISALLOW_CONFIG_SCREEN_TIMEOUT},
            {"禁改蓝牙", UserManager.DISALLOW_CONFIG_BLUETOOTH},
            {"禁蓝牙", UserManager.DISALLOW_BLUETOOTH},
            {"禁改定位", UserManager.DISALLOW_CONFIG_LOCATION},
            {"禁共享定位", UserManager.DISALLOW_SHARE_LOCATION},
            {"禁短信", UserManager.DISALLOW_SMS},
            {"禁拨号", UserManager.DISALLOW_OUTGOING_CALLS},
            {"禁弹窗", UserManager.DISALLOW_CREATE_WINDOWS},
            {"禁麦克风开关", UserManager.DISALLOW_MICROPHONE_TOGGLE},            {"禁摄像头开关", UserManager.DISALLOW_CAMERA_TOGGLE},
    };

    private Protect() {
    }

    // ================================================================== 状态
    public static String stateJson(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            DevicePolicyManager dpm = dpm(ctx);
            if (dpm == null) {
                out.put("ok", false);
                out.put("error", "系统没有 DevicePolicyManager");
                return out.toString();
            }
            String self = ctx.getPackageName();
            boolean isDo = dpm.isDeviceOwnerApp(self);
            ComponentName admin = findAdmin(dpm);
            out.put("ok", true);
            out.put("sdk", Build.VERSION.SDK_INT);
            out.put("deviceOwner", isDo);
            out.put("admin", admin == null ? "" : admin.flattenToShortString());
            out.put("ownerPackage", admin == null ? "" : admin.getPackageName());
            out.put("active", isDo || admin != null);
            JSONObject rs = new JSONObject();
            for (String[] r : RESTRICTIONS) {
                boolean has = false;
                try {
                    has = dpm.getUserRestrictions(admin).getBoolean(r[1], false);
                } catch (Throwable ignored) {
                }
                rs.put(r[0], has);
            }
            out.put("restrictions", rs);
            out.put("statusBarDisabled", Build.VERSION.SDK_INT >= 23 && safeStatusBar(dpm, admin));
            out.put("keyguardDisabled", Build.VERSION.SDK_INT >= 23 && safeKeyguard(dpm, admin));
            out.put("lockTaskPackages", join(dpm, admin));
            out.put("lockTaskFeatures", Build.VERSION.SDK_INT >= 28 ? safeFeatures(dpm, admin) : -1);
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", String.valueOf(e.getMessage()));
            } catch (Exception ignored) {
            }
        }
        return out.toString();
    }

    private static boolean safeStatusBar(DevicePolicyManager dpm, ComponentName admin) {
        try {
            Object o = DevicePolicyManager.class.getMethod("isStatusBarDisabled")
                    .invoke(dpm);
            return Boolean.TRUE.equals(o);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean safeKeyguard(DevicePolicyManager dpm, ComponentName admin) {
        try {
            String info = dpm.getDeviceOwnerLockScreenInfo() == null ? "" : "x";
            return info.length() > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int safeFeatures(DevicePolicyManager dpm, ComponentName admin) {
        try {
            return dpm.getLockTaskFeatures(admin);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static String join(DevicePolicyManager dpm, ComponentName admin) {
        try {
            String[] pkgs = dpm.getLockTaskPackages(admin);
            if (pkgs == null) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            for (String p : pkgs) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(p);
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    // ================================================================== 启用
    /**
     * 应用保护项。
     *
     * @param optionsJson 形如
     *                    {@code {"restrictions":true,"statusBar":true,"keyguard":true,
     *                    "kiosk":true,"volumeLock":true,"airplaneOff":false}}
     * @return 结果 JSON（含每一项的成功/失败原因）
     */
    /**
     * 静默安装 APK（在 Dhizuku 的设备所有者进程里执行）。
     *
     * <p>关键点：
     * <ul>
     *   <li>设备所有者创建的安装会话可以 {@code USER_ACTION_NOT_REQUIRED}，
     *       也就是**不弹系统安装界面**直接装；</li>
     *   <li>如果开了「禁装应用」（DISALLOW_INSTALL_APPS），这里会**临时解除**，
     *       装完再按 {@code restoreBlock} 恢复 —— 这样策略生效时也能更新自己；</li>
     *   <li>设备所有者身份不够（只是普通应用）时会返回 need_manual，
     *       由调用方引导用户去系统里手动点安装。</li>
     * </ul>
     */
    public static String installApk(Context ctx, android.os.ParcelFileDescriptor pfd, boolean restoreBlock) {
        JSONObject out = new JSONObject();
        try {
            if (pfd == null) {
                out.put("ok", false);
                out.put("error", "没有拿到更新包");
                return out.toString();
            }
            long fileSize;
            try {
                fileSize = pfd.getStatSize();
            } catch (Throwable e) {
                fileSize = -1;
            }
            if (fileSize >= 0 && fileSize < 4096) {
                out.put("ok", false);
                out.put("error", "更新包太小，可能下载不完整");
                return out.toString();
            }
            final DevicePolicyManager dpm = dpm(ctx);
            final ComponentName admin = dpm == null ? null : findAdmin(dpm);
            if (dpm == null || admin == null) {
                out.put("ok", false);
                out.put("error", "need_manual");
                out.put("detail", "没有设备所有者权限，无法静默安装，请到系统里手动安装");
                return out.toString();
            }
            // 先记住「禁装应用 / 来源未知」现在的**真实状态**，装完按原样恢复。
            // 注意：不能拿配置项猜（用户可能是在「设备保护」里手动开的），
            // 否则一次更新就会把这条策略永久抹掉。
            boolean hadInstallBlock = false;
            boolean hadUnknownSourcesBlock = false;
            try {
                android.os.Bundle ur = dpm.getUserRestrictions(admin);
                if (ur != null) {
                    hadInstallBlock = ur.getBoolean(UserManager.DISALLOW_INSTALL_APPS, false);
                    hadUnknownSourcesBlock =
                            ur.getBoolean(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, false);
                }
            } catch (Throwable ignored) {
            }
            // 临时解除，否则会话提交会被拦
            try {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_APPS);
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES);
            } catch (Throwable ignored) {
            }

            android.content.pm.PackageInstaller installer =
                    ctx.getPackageManager().getPackageInstaller();
            android.content.pm.PackageInstaller.SessionParams params =
                    new android.content.pm.PackageInstaller.SessionParams(
                            android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            try {
                // 设备所有者专属：不要求用户操作
                params.setRequireUserAction(
                        android.content.pm.PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            } catch (Throwable ignored) {
            }
            int sessionId = installer.createSession(params);
            android.content.pm.PackageInstaller.Session session = installer.openSession(sessionId);
            java.io.FileInputStream in = null;
            java.io.OutputStream os = null;
            try {
                in = new java.io.FileInputStream(pfd.getFileDescriptor());
                os = session.openWrite("base.apk", 0, Math.max(0, fileSize));
                byte[] buf = new byte[64 * 1024];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    total += n;
                }
                session.fsync(os);
            } finally {
                try {
                    if (os != null) {
                        os.close();
                    }
                } catch (Throwable ignored) {
                }
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (Throwable ignored) {
                }
            }
            // 提交：结果回调发给我们 App 里的接收器（显式包名）
            android.content.Intent res = new android.content.Intent(
                    "com.xiaoli.xhzx.classcaller.UPDATE_RESULT");
            res.setPackage("com.xiaoli.xhzx.classcaller");
            // Android 12(API31)+ 要求 commit() 的状态回调必须是 **mutable** 的
            // PendingIntent，否则抛 IllegalArgumentException。
            int flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) {
                flags |= android.app.PendingIntent.FLAG_MUTABLE;
            }
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, sessionId, res, flags);
            session.commit(pi.getIntentSender());

            // 过一会儿把「禁装应用」恢复回去（装完才恢复，否则会被拦）
            final boolean restoreInstall = hadInstallBlock;
            final boolean restoreUnknown = hadUnknownSourcesBlock;
            if (restoreInstall || restoreUnknown) {
                try {
                    final DevicePolicyManager d2 = dpm;
                    final ComponentName a2 = admin;
                    new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                            new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        if (restoreInstall) {
                                            d2.addUserRestriction(a2,
                                                    UserManager.DISALLOW_INSTALL_APPS);
                                        }
                                        if (restoreUnknown) {
                                            d2.addUserRestriction(a2,
                                                    UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES);
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }, 25000);
                } catch (Throwable ignored) {
                }
            }
            out.put("ok", true);
            out.put("done", "已提交安装");
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", e.getClass().getSimpleName() + "：" + e.getMessage());
            } catch (Exception ignored) {
            }
        }
        return out.toString();
    }

    /**
     * 清掉「禁装 / 禁卸 / 禁应用管理」三条限制（保住可维护性）。
     *
     * <p>这三条会把设备主人自己也锁在外面：生效后连 {@code adb install} 都会被系统拒绝，
     * 只能进 App 手动撤销。设备有 root 时的应急办法是停掉唯一能写策略的进程：
     * {@code adb shell su -c 'am force-stop com.rosan.dhizuku'}。
     */
    public static String clearInstallLock(Context ctx) {
        JSONObject out = new JSONObject();
        JSONObject done = new JSONObject();
        try {
            DevicePolicyManager dpm = dpm(ctx);
            ComponentName admin = dpm == null ? null : findAdmin(dpm);
            if (dpm == null || admin == null) {
                out.put("ok", false);
                out.put("error", "没有设备所有者权限");
                return out.toString();
            }
            String[] keys = {
                    UserManager.DISALLOW_INSTALL_APPS,
                    UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
                    UserManager.DISALLOW_UNINSTALL_APPS,
                    UserManager.DISALLOW_APPS_CONTROL,
            };
            String[] names = {"禁装应用", "禁装未知来源", "禁卸载应用", "禁应用管理"};
            for (int i = 0; i < keys.length; i++) {
                try {
                    dpm.clearUserRestriction(admin, keys[i]);
                    done.put(names[i], "已解除");
                } catch (Throwable e) {
                    done.put(names[i], "失败：" + e.getMessage());
                }
            }
            out.put("ok", true);
            out.put("done", done);
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", String.valueOf(e.getMessage()));
            } catch (Exception ignored) {
            }
        }
        return out.toString();
    }

    /**
     * 重启设备（需要设备所有者权限，Android 7.0+ 才有 {@code dpm.reboot}）。
     */
    public static String reboot(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            DevicePolicyManager dpm = dpm(ctx);
            ComponentName admin = dpm == null ? null : findAdmin(dpm);
            if (dpm == null || admin == null) {
                out.put("ok", false);
                out.put("error", "没有设备所有者权限，无法重启设备（请用 Dhizuku 授权）");
                return out.toString();
            }
            if (Build.VERSION.SDK_INT < 24) {
                out.put("ok", false);
                out.put("error", "系统版本太低（Android 7.0 以下）不支持软件重启设备");
                return out.toString();
            }
            dpm.reboot(admin);
            out.put("ok", true);
            out.put("done", "正在重启设备");
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", "重启失败：" + e.getMessage());
            } catch (Exception ignored) {
            }
        }
        return out.toString();
    }

    public static String apply(Context ctx, String optionsJson) {
        JSONObject opt = new JSONObject();
        try {
            opt = new JSONObject(optionsJson == null ? "{}" : optionsJson);
        } catch (Exception ignored) {
        }
        boolean doRestrictions = opt.optBoolean("restrictions", true);
        // 「重启设备」是一个**独立动作**：不能顺手把全部限制再套一遍，
        // 所以要在解析完参数后立刻分出去。
        // 无副作用的探针：只用来确认「Dhizuku 用户服务能不能绑上」，不改任何策略
        if (opt.optBoolean("ping", false)) {
            JSONObject o = new JSONObject();
            try {
                o.put("ok", true);
                o.put("pong", true);
                o.put("sdk", android.os.Build.VERSION.SDK_INT);
            } catch (Exception ignored) {
            }
            return o.toString();
        }

        // 把本 App 设成系统默认桌面。
        // EMUI 会拦住 adb 的 set-home-activity（"not allowed to be home"），
        // 但设备所有者的 addPersistentPreferredActivity 不受这个限制。
        if (opt.optBoolean("setHome", false)) {
            JSONObject o = new JSONObject();
            try {
                DevicePolicyManager d = dpm(ctx);
                ComponentName a = d == null ? null : findAdmin(d);
                if (d == null || a == null) {
                    o.put("ok", false);
                    o.put("error", "没有设备所有者权限");
                } else {
                    android.content.IntentFilter f =
                            new android.content.IntentFilter(android.content.Intent.ACTION_MAIN);
                    f.addCategory(android.content.Intent.CATEGORY_HOME);
                    f.addCategory(android.content.Intent.CATEGORY_DEFAULT);
                    // ctx 是 Dhizuku 的进程，包名必须写死成我们自己的
                    ComponentName home = new ComponentName("com.xiaoli.xhzx.classcaller",
                            "com.xiaoli.xhzx.classcaller.ui.MainActivity");
                    d.addPersistentPreferredActivity(a, f, home);
                    o.put("ok", true);
                    o.put("home", home.flattenToString());
                }
            } catch (Throwable e) {
                try {
                    o.put("ok", false);
                    o.put("error", e.getClass().getSimpleName() + "：" + e.getMessage());
                } catch (Exception ignored) {
                }
            }
            return o.toString();
        }
        if (opt.optBoolean("reboot", false)) {
            return reboot(ctx);
        }
        // 「确保可维护」：把「禁装/禁卸/禁应用管理」三条清掉。
        // 这三条一旦生效，连 App 自己都更新不了（adb install 都会被系统拒），
        // 只有设备主人手动来撤销才能救 —— 所以启动时兜一次，避免把自己锁死。
        if (opt.optBoolean("clearInstallLock", false)) {
            return clearInstallLock(ctx);
        }
        // 「禁 USB 调试」默认关闭：一开 adb 就断，连自己都没法排障。
        // 专用设备部署时再手动打开（打开后要恢复，必须在本 App 里点「撤销全部限制」）。
        boolean debugLock = opt.optBoolean("debugLock", false);
        boolean doStatusBar = opt.optBoolean("statusBar", true);
        boolean doKeyguard = opt.optBoolean("keyguard", true);
        boolean doKiosk = opt.optBoolean("kiosk", true);
        boolean volumeLock = opt.optBoolean("volumeLock", true);
        boolean airplaneOff = opt.optBoolean("airplaneOff", false);
        // 「封通知栏下拉」：默认**不封**（setStatusBarDisabled 的效果是
        // 通知栏图标还在、但拉不下来，很容易被当成故障）。
        boolean statusBarBlock = opt.optBoolean("statusBarBlock", false);
        // 禁止修改 Wi-Fi（no_config_wifi）：默认不生效，只有显式勾选才加。
        // 这是 API 28 上唯一能挡住"改 Wi-Fi 配置"的官方限制项。
        boolean restrictWifi = opt.optBoolean("restrictWifi", false);

        JSONObject out = new JSONObject();
        JSONObject done = new JSONObject();
        JSONArray failed = new JSONArray();
        try {
            DevicePolicyManager dpm = dpm(ctx);
            ComponentName admin = dpm == null ? null : findAdmin(dpm);
            if (dpm == null || admin == null) {
                out.put("ok", false);
                out.put("error", "没有设备所有者权限（既不是 device owner，也没有通过 Dhizuku 授权）");
                return out.toString();
            }

            if (doRestrictions) {
                for (String[] r : RESTRICTIONS) {
                    if (UserManager.DISALLOW_CONFIG_WIFI.equals(r[1]) && !restrictWifi) {
                        continue;                  // 没勾就跳过，避免锁住老师换网络
                    }
                    try {
                        dpm.addUserRestriction(admin, r[1]);
                        done.put(r[0], true);
                    } catch (Throwable e) {
                        failed.put(r[0] + "：" + e.getMessage());
                    }
                }
                // 「专用设备模式」：把「不能装/卸/管应用」这三条单独收进来。
                // 默认**不开** —— 开了以后连本 App 自己都更新不了（实测 adb install 会被拒）。
                if (opt.optBoolean("kioskDevice", false)) {
                    String[][] hard = {
                            {"禁装应用", UserManager.DISALLOW_INSTALL_APPS},
                            {"禁装未知来源", UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES},
                            {"禁卸载应用", UserManager.DISALLOW_UNINSTALL_APPS},
                            {"禁应用管理", UserManager.DISALLOW_APPS_CONTROL},
                    };
                    for (String[] r : hard) {
                        try {
                            dpm.addUserRestriction(admin, r[1]);
                            done.put(r[0], true);
                        } catch (Throwable e) {
                            failed.put(r[0] + "：" + e.getMessage());
                        }
                    }
                }
            }

            if (debugLock) {
                try {
                    dpm.addUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES);
                    done.put("禁USB调试", true);
                } catch (Throwable e) {
                    failed.put("禁USB调试：" + e.getMessage());
                }
            }

            // —— 屏幕与锁屏：教室屏必须一直亮着 ——
            if (opt.optBoolean("screenOn", true)) {
                try {
                    // 0 = 不限时长，系统永远不自动锁屏/息屏
                    dpm.setMaximumTimeToLock(admin, 0);
                    done.put("永不自动锁屏", true);
                } catch (Throwable e) {
                    failed.put("永不自动锁屏：" + e.getMessage());
                }
                if (Build.VERSION.SDK_INT >= 23) {
                    try {
                        // 直接禁用锁屏（推电源键也不会回到锁屏界面）
                        dpm.setKeyguardDisabled(admin, true);
                        done.put("禁用锁屏", true);
                    } catch (Throwable e) {
                        failed.put("禁用锁屏：" + e.getMessage());
                    }
                }
            }

            // —— 屏幕方向：教室平板几乎都是横着挂/摆，锁成横向 ——
            // 注意：不能用 setSystemSetting(USER_ROTATION)，Android 14+ 会拒绝
            // （"device owners cannot update user_rotation"）。
            // 新系统有 DevicePolicyManager.setUserRotation / setUserRotationSuggestion，
            // 但那是 API 35+ 才有的，而我们 compileSdk 34，所以用反射调用（没有就跳过）。
            if (opt.optBoolean("forceLandscape", true)) {
                if (lockLandscapeByDpm(dpm, admin)) {
                    done.put("锁定横屏", true);
                } else if (Build.VERSION.SDK_INT >= 28) {
                    try {
                        dpm.setSystemSetting(admin,
                                android.provider.Settings.System.ACCELEROMETER_ROTATION, "0");
                        dpm.setSystemSetting(admin,
                                android.provider.Settings.System.USER_ROTATION, "1");
                        done.put("锁定横屏", true);
                    } catch (Throwable e) {
                        failed.put("锁定横屏：" + e.getMessage());
                    }
                }
            }

            // —— 组织名称：就是系统锁屏上「此设备由 XXX 管理」的那个名字 ——
            String orgName = opt.optString("org_name", "").trim();
            if (orgName.length() > 0) {
                try {
                    dpm.setOrganizationName(admin, orgName);
                    done.put("组织名称", true);
                } catch (Throwable e) {
                    failed.put("组织名称：" + e.getMessage());
                }
            }

            if (volumeLock) {
                try {
                    dpm.setMasterVolumeMuted(admin, false);
                    done.put("取消静音", true);
                } catch (Throwable e) {
                    failed.put("取消静音：" + e.getMessage());
                }
            }

            if (statusBarBlock && Build.VERSION.SDK_INT >= 23) {
                try {
                    dpm.setStatusBarDisabled(admin, true);
                    done.put("禁用状态栏", true);
                } catch (Throwable e) {
                    failed.put("禁用状态栏：" + e.getMessage());
                }
            }
            if (doKeyguard && Build.VERSION.SDK_INT >= 23) {
                try {
                    dpm.setKeyguardDisabled(admin, true);
                    done.put("禁用锁屏", true);
                } catch (Throwable e) {
                    failed.put("禁用锁屏：" + e.getMessage());
                }
            }
            if (doKiosk) {
                try {
                    // 注意：这段代码跑在 Dhizuku 的进程里，ctx.getPackageName() 是 Dhizuku，
            // 所以必须由调用方把「本 App 的包名」传进来，白名单才不会写错人。
            String appPkg = opt.optString("self_pkg", ctx.getPackageName());
            if (appPkg.length() == 0) {
                appPkg = ctx.getPackageName();
            }
            dpm.setLockTaskPackages(admin, new String[]{appPkg});
                    done.put("锁定任务白名单", true);
                } catch (Throwable e) {
                    failed.put("锁定任务白名单：" + e.getMessage());
                }
                if (Build.VERSION.SDK_INT >= 28) {
                    try {
                        // NONE = 连 Home/最近任务/通知/长按电源的全局菜单一起屏蔽
                        dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE);
                        done.put("屏蔽Home与电源菜单", true);
                    } catch (Throwable e) {
                        failed.put("屏蔽Home与电源菜单：" + e.getMessage());
                    }
                }
            }
            if (airplaneOff) {
                try {
                    dpm.setGlobalSetting(admin, Settings.Global.AIRPLANE_MODE_ON, "0");
                    done.put("关闭飞行模式", true);
                } catch (Throwable e) {
                    failed.put("关闭飞行模式：" + e.getMessage());
                }
            }
            // 探针：设备所有者到底能不能改无障碍开关？（把当前值原样写回，不改变状态）
            try {
                String cur = Settings.Secure.getString(ctx.getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                dpm.setSecureSetting(admin, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        cur == null ? "" : cur);
                done.put("探针_无障碍", "可以写（DO 能开无障碍）");
                com.xiaoli.xhzx.classcaller.core.Store.get(ctx).log("priv.probe", "无障碍探针：DO **可以** 写 enabled_accessibility_services");
            } catch (Throwable e) {
                failed.put("探针_无障碍：" + e.getClass().getSimpleName() + ": " + e.getMessage());
                com.xiaoli.xhzx.classcaller.core.Store.get(ctx).log("priv.probe", "无障碍探针：DO **不能** 写 —— "
                        + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            out.put("ok", true);
            out.put("done", done);
            out.put("failed", failed);
            out.put("sdk", Build.VERSION.SDK_INT);
            out.put("admin", admin.flattenToShortString());
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", String.valueOf(e.getMessage()));
            } catch (Exception ignored) {
            }
        }
        return out.toString();
    }

    // ================================================================== 撤销
    /**
     * 用 DevicePolicyManager 的新接口锁横屏（反射调用）。
     *
     * <p>{@code setUserRotation(admin, ROTATION_90, USER_ROTATION_LOCKED)} 是 API 35+ 才有的，
     * 我们 compileSdk 34 编译不出来，所以反射调用；系统不支持就返回 false，
     * 由调用方退回 {@code setSystemSetting}。
     *
     * @return true 表示已经锁成横屏
     */
    private static boolean lockLandscapeByDpm(DevicePolicyManager dpm, ComponentName admin) {
        try {
            if (dpm == null || admin == null) {
                return false;
            }
            Class<?> c = DevicePolicyManager.class;
            java.lang.reflect.Method m = c.getMethod("setUserRotation",
                    ComponentName.class, int.class, int.class);
            // USER_ROTATION_LOCKED = 1，USER_ROTATION_SUGGESTION_LOCKED = 1
            m.invoke(dpm, admin, android.view.Surface.ROTATION_90, 1);
            try {
                java.lang.reflect.Method ms = c.getMethod("setUserRotationSuggestion",
                        ComponentName.class, int.class, int.class);
                ms.invoke(dpm, admin, android.view.Surface.ROTATION_90, 1);
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "setUserRotation 不可用：" + e.getMessage());
            return false;
        }
    }

    public static String clear(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            DevicePolicyManager dpm = dpm(ctx);
            ComponentName admin = dpm == null ? null : findAdmin(dpm);
            if (dpm == null || admin == null) {
                out.put("ok", false);
                out.put("error", "没有设备所有者权限");
                return out.toString();
            }
            List<String> errs = new ArrayList<String>();
            // 全部要清的（含「专用设备模式」那几条，默认清单之外的也要清干净）
            List<String> all = new ArrayList<String>();
            for (String[] r : RESTRICTIONS) {
                all.add(r[1]);
            }
            all.add(UserManager.DISALLOW_INSTALL_APPS);
            all.add(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES);
            all.add(UserManager.DISALLOW_UNINSTALL_APPS);
            all.add(UserManager.DISALLOW_APPS_CONTROL);
            for (String key : all) {
                try {
                    dpm.clearUserRestriction(admin, key);
                } catch (Throwable e) {
                    errs.add(key + "：" + e.getMessage());
                }
            }
            try {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES);
            } catch (Throwable ignored) {
            }
            try {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_ADJUST_VOLUME);
            } catch (Throwable e) {
                errs.add("锁音量键：" + e.getMessage());
            }
            try {
                dpm.setOrganizationName(admin, "");       // 清掉组织名称
            } catch (Throwable ignored) {
            }
            try {
                dpm.setMaximumTimeToLock(admin, 0);        // 恢复系统默认（不限制）
            } catch (Throwable ignored) {
            }
            if (Build.VERSION.SDK_INT >= 23) {
                try {
                    dpm.setKeyguardDisabled(admin, false);  // 恢复锁屏
                } catch (Throwable ignored) {
                }
            }
            if (Build.VERSION.SDK_INT >= 23) {
                try {
                    dpm.setStatusBarDisabled(admin, false);
                } catch (Throwable e) {
                    errs.add("恢复状态栏：" + e.getMessage());
                }
                try {
                    dpm.setKeyguardDisabled(admin, false);
                } catch (Throwable e) {
                    errs.add("恢复锁屏：" + e.getMessage());
                }
            }
            try {
                dpm.setLockTaskPackages(admin, new String[]{});
            } catch (Throwable ignored) {
            }
            out.put("ok", true);
            out.put("failed", new JSONArray(errs));
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", String.valueOf(e.getMessage()));
            } catch (Exception ignored) {
            }
        }
        return out.toString();
    }

    // ================================================================== 工具
    static DevicePolicyManager dpm(Context ctx) {
        try {
            return (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
        } catch (Throwable e) {
            return null;
        }
    }

    /** 找「设备所有者」的那个 admin 组件（本 App 或是 Dhizuku 的），DO 接口都要它当参数。 */
    static ComponentName findAdmin(DevicePolicyManager dpm) {
        try {
            List<ComponentName> admins = dpm.getActiveAdmins();
            if (admins == null) {
                return null;
            }
            for (ComponentName c : admins) {
                if (dpm.isDeviceOwnerApp(c.getPackageName())) {
                    return c;
                }
            }
            for (ComponentName c : admins) {
                if (dpm.isProfileOwnerApp(c.getPackageName())) {
                    return c;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
