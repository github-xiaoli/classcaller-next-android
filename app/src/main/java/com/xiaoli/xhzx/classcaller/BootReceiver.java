package com.xiaoli.xhzx.classcaller;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

import com.xiaoli.xhzx.classcaller.core.Store;

/**
 * 开机自启：把 P2P 信令和局域网服务先拉起来，并**主动点亮屏幕、把叫号界面顶上来**。
 *
 * <p>教室设备的真实场景是「插着电、放讲台上、开机后没人碰它」，所以这里做三件事：
 * <ol>
 *   <li>{@link Core#start} 起服务（不依赖界面）；</li>
 *   <li>拿一次 {@code ACQUIRE_CAUSES_WAKEUP} 的屏幕唤醒锁，把灭着的屏点亮；</li>
 *   <li>把 {@code MainActivity} 拉起来（本 App 作为「主屏幕应用」时系统本来也会拉起，
 *       但那时屏幕通常是灭的、锁屏盖着；这里显式拉起并发一个「收锁屏」的请求）。</li>
 * </ol>
 *
 * <p>滑动解锁这种**非安全锁屏**：页面带 {@code FLAG_DISMISS_KEYGUARD} /
 * {@code setShowWhenLocked} + {@code requestDismissKeyguard}，显示时就会把它顶掉。
 * 设了 PIN / 图案的安全锁屏靠普通 App 顶不掉，要设备所有者
 * {@code setKeyguardDisabled(true)}（见 docs/提权与设备保护.md）。
 */
public class BootReceiver extends BroadcastReceiver {

    /** 看门狗广播：每分钟一次，发现主程序心跳超时就把它拉起来。 */
    public static final String WAKE_ACTION = "com.xiaoli.xhzx.classcaller.WAKE";

    /** 注册「崩溃自愈」的定时唤醒（AlarmManager，不精确重复，一分钟一次）。 */
    public static void scheduleWakeWatchdog(Context ctx) {
        try {
            android.app.AlarmManager am =
                    (android.app.AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            Intent i = new Intent(ctx, BootReceiver.class);
            i.setAction(WAKE_ACTION);
            int flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                flags |= android.app.PendingIntent.FLAG_IMMUTABLE;
            }
            android.app.PendingIntent pi =
                    android.app.PendingIntent.getBroadcast(ctx, 0xCC02, i, flags);
            am.setInexactRepeating(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    android.os.SystemClock.elapsedRealtime() + 60000L, 60000L, pi);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onReceive(final Context context, Intent intent) {
        try {
            String action = intent == null ? "" : intent.getAction();
            if (WAKE_ACTION.equals(action)) {
                // 崩溃自愈：心跳文件 2 分钟没更新 → 认为进程已经死了，把界面重新拉起来
                long last = 0;
                try {
                    java.io.File f = new java.io.File(context.getFilesDir(), "app_alive");
                    if (f.exists()) {
                        last = f.lastModified();
                    }
                } catch (Throwable ignored) {
                }
                long now = System.currentTimeMillis();
                if (last <= 0 || now - last < 120_000L) {
                    return;
                }
                try {
                    Store.get(context).log("wake",
                            "主程序心跳超时（" + ((now - last) / 1000) + " 秒没更新），自动拉起界面");
                } catch (Throwable ignored) {
                }
                Core.ensure(context);
                wakeScreen(context);
                showMainActivity(context);
                return;
            }
            if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                    && !"android.intent.action.QUICKBOOT_POWERON".equals(action)
                    && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                    && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
                return;
            }
            if (!Core.startAllowed(context)) {
                return;
            }
            Core.ensure(context);
            Core.start(context);
            final Context app = context.getApplicationContext();
            wakeScreen(app);
            // 开机瞬间系统还在往起拽桌面，等十来秒再拉界面最稳
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    showMainActivity(app);
                }
            }, 6000);
        } catch (Throwable ignored) {
        }
    }

    /** 点亮屏幕（屏幕本来就亮的话什么都不做）。 */
    @SuppressWarnings("deprecation")
    private void wakeScreen(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm == null || pm.isInteractive()) {
                return;
            }
            PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                            | PowerManager.ACQUIRE_CAUSES_WAKEUP
                            | PowerManager.ON_AFTER_RELEASE, "cc:boot-wake");
            wl.acquire(10000);           // 10 秒足够把界面点亮并交棒给 Activity
        } catch (Throwable ignored) {
        }
    }

    /** 拉起叫号主界面（解锁后能看见它自己）。 */
    private void showMainActivity(Context context) {
        try {
            Intent i = new Intent(context, com.xiaoli.xhzx.classcaller.ui.MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (Build.VERSION.SDK_INT < 34) {
                // 早期版本：直接带「收锁屏 / 亮屏」标志拉起
                i.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION);
            }
            context.startActivity(i);
            // 再请求一次收锁屏（8.0+ 才有这个接口）
            if (Build.VERSION.SDK_INT >= 26) {
                KeyguardManager km = (KeyguardManager) context.getSystemService(
                        Context.KEYGUARD_SERVICE);
                if (km != null && km.isKeyguardLocked()) {
                    Intent dismiss = new Intent(context, com.xiaoli.xhzx.classcaller.ui.MainActivity.class);
                    dismiss.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(dismiss);
                }
            }
            Store.get(context).log("boot.show", "开机自动打开叫号界面");
            // 系统刚起来时单次拉起常常失败，这里再安排一轮重试（普通 startActivity，非 Kiosk）
            com.xiaoli.xhzx.classcaller.core.BootLaunch.schedule(context);
        } catch (Throwable e) {
            Store.get(context).log("boot.show", "拉起界面失败（可能被系统限制）：" + e.getMessage());
        }
    }

}
